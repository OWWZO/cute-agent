# Shell Session 契约（exec_command / write_stdin / TaskStop）

> 最后更新：2026-12-21

## 模型面工具

| 工具 | 参数 | 行为 |
|---|---|---|
| `exec_command` | `command`、`cwd?`、`tty?`、`yield_time_ms?`、`max_output_tokens?`、`timeout_sec?` | 总是创建新会话；窗口内结束后直接返回 `status=exited` 与 `exit_code`，否则返回 `session_id` |
| `write_stdin` | `session_id`、`command_id?`、`chars?`、`yield_time_ms?`、`max_output_tokens?`、`cursor?` | `chars=""` 只轮询；非空时写入 stdin；PTY 在 `idle` 时非空输入作为新命令 |
| `TaskStop` | `agent_id` 或 `session_id`（二选一） | 停止子 Agent 或 shell 会话 |

`bash` 工具与 `/v1/tool/bash` 已删除，不保留新旧双链路。

## 状态机

```text
starting → idle ⇄ running_command → syncing → idle
                ↘ exiting → exited
                ↘ terminated
                ↘ lost
```

- `queued` 是命令级状态，不是会话级状态；`syncing` 期间到达的新 PTY 命令进入 FIFO 队列，不返回 `SESSION_BUSY`。
- `running_command` 时非空 `chars` 是当前前台进程的 stdin，不会变成新命令。
- 并行命令必须新开 `exec_command` 会话。
- `yield_time_ms` 只表示观察窗口：窗口内进程/逻辑命令进入终态才提前返回；只要还在运行，即使已经产生输出也会继续观察到窗口到期，再返回 `session_id` 与 `status=running_command`。不能把“有输出”当成“已完成”。
- 普通 pipe 的终态以 `CommandHandle` 迭代结束和 `exit_code` 为准；PTY 的终态以随机 nonce sentinel、注入的退出码和 `idle + command_status=done` 为准，shell prompt 或首行输出不能触发完成。
- 输出被 `max_output_tokens` 截断时，`cursor` 只推进实际返回给调用方的字节，未展示内容保留在会话缓冲中等待后续读取。

## 后端

- `tty=false` → `e2b-pipe`：`commands.run(background=True, stdin=True)`，支持 stdin、增量输出、kill。
- `tty=true` → `e2b-pty`：持久 `/bin/bash -i -l`；每条逻辑命令用随机 nonce sentinel 取退出码。

## 职责边界

- Java 只保存 `session_id`、任务状态和唤醒元数据；不保存 E2B pid、PTY 句柄或输出缓冲。
- cute-tool 持有 E2B 活句柄、reader 线程、输出缓冲、沙箱租约和工作区同步。
- Java 与 cute-tool 仅通过 HTTP 控制面交互：`/v1/shell/sessions`、`/input`、`/terminate`、`GET`、`/completions/pending`、`/completions/{seq}/ack`、`/completions/{seq}/requeue`、`/completions/stats`；completion 完成回传另走 Python → Java 的 `POST /internal/events/ingest` 回调。
- `sessions/*` 保持 owner/scope 数据面语义；`completions/*` 是内部服务面，必须携带 `X-Cute-Timestamp`、`X-Cute-Nonce`、`X-Cute-Signature`，签名口径为 `HMAC-SHA256(secret, METHOD\nPATH_WITH_QUERY\nTIMESTAMP\nNONCE\nSHA256(body))`，与 `POST /internal/events/ingest` 的旧签名不同，不能跨端点搬运。未配置密钥返回 `503 INTERNAL_AUTH_NOT_CONFIGURED`，验签失败返回 `401 INTERNAL_AUTH_FAILED`。
- 批量导出端点 `GET /v1/shell/completions?since=` 已删除；按 seq 导出全部租户输出不再提供 HTTP 入口，测试/诊断只读 `ShellSessionRegistry.completions()`。
- `session_id` 只允许 `^[A-Za-z0-9_-]{1,64}$` 的单个路径段；Java 在发请求前校验，Python 路由与 service 双重校验，不匹配返回 `400 SHELL_SESSION_ID_INVALID`。禁止把模型可控字符串直接拼进 URL 路径。

## HTTP 超时预算

- shell 控制面继承旧 `bash` 的冷启动预算：Java `RemoteHttpShellSessionBackend` 的 `start` 请求使用 660 秒 read/call timeout，不能只按 `yieldTimeMs + 30s` 设置。
- `cute-tool` API 角色的 shell 反代 read timeout 为 660 秒；否则 E2B 首次创建或 workspace 首次同步超过 60 秒时，Java 只会收到 `502 shell proxy failed`。
- `:1602` sandbox 进程为单 worker；shell 路由把所有阻塞式 session 调用放进线程池执行，避免堵住 event loop 导致 `/health` 和 `/completions` 一起超时。
- `yieldTimeMs` 只表示命令启动后的观察窗口，不包含沙箱创建、恢复和 workspace 首次同步时间。

## 生命周期

- 命令执行与 `syncing` 期间持有沙箱租约；PTY 回到 `idle` 后释放。
- 每条 PTY 逻辑命令结束后做一次工作区同步；shell 退出/终止再补一次最终同步。
- 同步失败保留命令退出码，返回 `sync_warning`，不把成功命令改成失败。
- completion 有两种 `completionKind`：TTY 后台命令在 sentinel 命中并回到 `idle` 时发 `command`（`exitCode` 取 `command_exit_code`，输出按 `command_transcript_offset` 切本命令片段）；会话进入 `exited/terminated/lost` 时发 `session`（`exitCode` 取 `session.exit_code`）。同一会话生命周期内仍由 `completion_written` 保证只发一次；该标记已持久化到账本，重启后不会重复补发。
- shell 命令/会话完成先写 SQLite completion Outbox（`event_id / idempotency_key / completion_kind / delivery_state=pending / attempts / next_retry_at`），随后立即回调 Java `POST /internal/events/ingest`（HMAC）。Java 事务内写 `ai_agent_external_event`、Session Inbox（`BACKGROUND_NOTIFICATION`）并更新 `RuntimeBackgroundTask`，提交后再唤醒父 Agent。
- Python 收到 2xx 标 `delivered`；408/425/429/5xx、401/403（凭据未配置或错误）、409（任务尚未注册）均可恢复重试，其中 401/403/409 不计入 `CUTE_COMPLETION_MAX_ATTEMPTS`；只有 payload 本身非法（如 `INVALID_EVENT`、400/413/422）才进入 `dead`。退避仍为 `2s/5s/15s/60s/300s`。
- 升级前已存在的历史 completion 行在 SQLite 迁移时默认 `delivered`，不会在升级后被批量回灌。
- `ShellCompletionWatcher` 仅保留 30 秒低频补投兜底：带内部签名拉 `GET /v1/shell/completions/pending`，调用同一个 `EventIngestApplicationService`，成功后带签名 `POST /ack`；密钥为空时整段跳过，不再依赖内存 `ShellSessionWatchRegistry`。
- Java 返回的 `ok` 只表示命令终态成功：`exited` 且退出码为 0，或 PTY `idle + command_status=done` 且 `command_exit_code=0`。`starting`、`running_command`、`syncing`、`exiting`、`terminated`、`lost` 和非零退出码均为 `ok=false`。
- `completionKind=command` 由 Java 显式结算：`exitCode=0` → `COMPLETED`，非零 → `FAILED`，缺失退出码 → `FAILED`；不再依赖“`idle` 恰好不是 `terminated`”的隐式判断。
- `write_stdin` 轮询到 `idle + command_status=done` 时就地结算后台任务，作为回调丢失时的兜底；`exec_command` 仍只在命令未结束时登记后台任务。
- `GET /v1/shell/completions/stats` 返回 `pending / delivering / delivered / dead / oldestPendingAgeSeconds`，用于发现长期堆积或死信。

## 跨进程恢复

- cute-tool 用 SQLite 账本表 `e2b_shell_session` 持久化薄元数据：`session_id / owner / scope / sandbox_id / generation / remote_pid / tty / cwd / remote_root / workspace_root / 状态 / command_id / cursor / sentinel_nonce` 等；输出缓冲、reader 线程和 E2B 活句柄只留在进程内存。
- 进程重启后，`write_stdin`、`describe`、`terminate` 按需从账本恢复：PTY 使用 `pty.connect(remote_pid, timeout=0)`，pipe 使用 `commands.connect(remote_pid, timeout=0, retain_output=False)`，并重新启动 reader。
- 恢复前必须校验 `owner_key`、`scope_id`、`sandbox_id` 和 `generation`；不匹配或重连失败时把会话标记为 `lost`，返回 `SHELL_SESSION_LOST`，不能跨会话接管。
- 重启前的内存输出不回放，响应通过 `sync_warning` 明确提示历史输出不完整。
- PTY `idle` 会话恢复时只恢复元数据，下一次输入再重新 `pty.connect` 并执行新命令；`syncing` 中断后恢复为 `idle`。

## 孤儿进程与进程树清理

- `exec_command` 启动的 pipe/PTY 会话注入 `CUTE_SHELL_SESSION_ID`、`CUTE_OWNER_KEY`、`CUTE_SCOPE_ID`、`CUTE_SHELL_STARTED_AT` 环境标记，子进程默认继承。
- `commands.list()` 只用于发现候选 PID，不能单独作为终止依据；`/proc` 采集 `pid / ppid / pgid / sid / starttime / cmd / cwd / env` 建立进程树。
- 只有同时满足会话标记一致、owner/scope 一致、cwd 位于会话远端工作区、PID 是账本根 PID 或其后代时，才认定为可清理进程。
- 缺标记（如 `env -i`）、标记冲突、owner/scope 不匹配、cwd 越界、PID 复用或不在会话进程树中的进程一律标记为 `orphan_unconfirmed`，只记录证据，不自动 kill。
- 清理顺序固定为：确认归属 → 最深后代优先 → `SIGTERM` → 有限等待 → 复查 `starttime` 与环境标记 → 仍存活才 `SIGKILL`；清理前重新校验，避免 PID 复用误杀。
- 终止会话和超时会先清理确认归属的进程树，再兜底调用 `handle.kill()` / `pty.kill()`；不按 cwd 或命令文本做宽匹配。
