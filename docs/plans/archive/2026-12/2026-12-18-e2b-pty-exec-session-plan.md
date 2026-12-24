---
title: E2B PTY Exec Session 与 Codex 式 exec_command 改造计划
type: plan
status: implemented-pending-integration-validation
owner: wwz
created: 2026-12-18
last_reviewed: 2026-12-18
scope: cute-tool + domain + case + app + docs
---

# E2B PTY Exec Session 与 Codex 式 exec_command 改造计划

> 2026-12-22 王确认免验收，直接归档。

> 实现状态（2026-12-18）：Phase 0–3 与 Phase 5 已落地；Phase 4 已完成 completion outbox、
> Java 轮询唤醒、owner 活跃会话上限与终态 TTL GC，进程重启后的 E2B 会话自动重连仍待真实
> E2B 集成环境验证（当前重启后 Java 会把会话标记为 LOST，不假装仍在运行）。

给实现 Agent 使用。目标是把当前一次性 `bash` 调用改造成 Codex `unified exec` 风格的会话模型：

```text
Exec → Session → Write/Poll → Exit
```

Java 只做控制面，cute-tool 持有 E2B 活句柄；模型通过 `session_id` 轮询、写入、终止。

## 一、目标

1. `exec_command` 启动后最多观察 `yield_time_ms`：
   - 进程在窗口内退出，直接返回最终输出和 `exit_code`。
   - 窗口结束时仍运行，返回 `session_id` 和当前输出。
2. `write_stdin` 支持两种语义：
   - `chars=""`：只轮询增量输出。
   - `chars!=""`：写入 stdin，再观察一小段输出。
3. `TaskStop` 能停止 shell 会话和子 Agent，不新增 `exec_stop` 工具。
4. 会话按 `ownerKey + scopeId` 隔离，所有后续请求都校验归属。
5. 长时间运行期间持有 E2B 沙箱租约；非 PTY 在启动/退出同步，PTY 在启动、每条逻辑命令结束（sentinel）和 shell 退出时同步。
6. 支持后台完成通知：Agent 本轮结束后，shell 退出可以唤醒新回合。
7. 不保留 `bash` 和 `exec_command` 双工具并存。
8. 使用双层 ID：`session_id` 指 PTY/pipe 终端，`command_id` 指一次逻辑命令。
9. 同一会话只有在 `syncing` 时排队；`running_command` 时非空输入是当前前台进程的 stdin，不排队。

## 二、已确认事实与约束

### 2.1 E2B SDK

- `sandbox.commands.run(cmd, background=True, stdin=True)` 可以运行任意命令，立即返回 `CommandHandle(pid)`，支持 `send_stdin`、`kill`、`connect`、`commands.list()`。
- `commands.run` 不是 PTY，程序中的 `isatty()` 为 false。
- `sandbox.pty.create()` 固定启动 `/bin/bash -i -l`，不能直接指定任意命令。
- `sandbox.pty.send_stdin(pid, data)` 用于 PTY 输入；`pty.create()` 返回的 `CommandHandle` 没有挂 `send_stdin`，必须走 `sandbox.pty.send_stdin`。
- `sandbox.pty.connect(pid)` 可以重连还活着的 PTY；`commands.list()` 可以列出运行中的命令和 PTY。
- PTY 会话的“单条命令退出码”不是现成字段，需要在 shell 内注入 sentinel 才能拿到。
- 沙箱暂停、重建或超过最大生命周期后，PTY 会失效，只能标记 `LOST`，不能假装还在跑。

### 2.2 当前 Cute-agent 实现

- Java `BashTool` 直接 POST `/v1/tool/bash`，一次调用等命令结束，读超时 660 秒。
- cute-tool `sandbox_routes.post_bash` 调用 `bash_sandbox.run_bash_sandbox`。
- `bash_sandbox._exec_e2b` 内部使用 `commands.run`，并在开始/结束做 `SessionWorkspaceMirror` 同步和 skills 推送/回写。
- `UserSandboxManager.acquire/release` 管理 owner 沙箱租约、timeout、pause、hold 和 in-flight 计数。
- `RuntimeBackgroundTask.TYPE_LOCAL_SHELL` 已存在；`BackgroundTaskAutoContinuationApplicationService` 和 `SubagentDirectoryApplicationService` 已能识别 `local_shell`。
- `TaskStopTool` 当前只支持 `agent_id`，停止子 Agent。
- `code_execution` 是 Jupyter 路径，与 shell/PTY 是两套能力，本计划不合并。

### 2.3 设计约束

- Java 到 cute-tool 只能通过 HTTP；HTTP 请求不能一直持有 E2B 流。
- 真正持有 E2B `CommandHandle`、reader thread、输出缓冲的必须是 cute-tool。
- Java 只保存 `session_id` 的索引和任务状态，不保存 E2B `pid`、PTY 句柄或输出缓冲。
- 不能每个 poll 都做工作区同步；非 PTY 在启动/退出同步，PTY 在启动、每条逻辑命令结束（sentinel）和 shell 退出时同步。
- PTY 命令结束后的同步期间，新命令进入队列等待，不返回 `SESSION_BUSY`。
- 不能为每个会话新建沙箱；复用 owner 沙箱，并持有租约。

## 三、非目标

1. 不实现“任意命令直接绑真 PTY”。E2B 原生不支持；`tty=true` 第一版只提供持久交互 bash。
2. 不把 Jupyter 内核改造成 shell 会话，也不把 `code_execution` 合并进 `exec_command`。
3. 不实现 Java 本机 PTY 后端；只保留接口，后续可加。
4. 不增加 `TaskOutput` 与 `write_stdin` 两套 shell 输出协议；shell 只走 `write_stdin`。
5. 不做新旧链路并存的兼容层；新路径验证通过后删除旧 `bash` 路径。

## 四、总体架构

```text
Agent
  │ exec_command / write_stdin / TaskStop
  ▼
Java ExecCommandTool / WriteStdinTool
  │
  ▼
ShellSessionService
  │ ShellSessionBackend（接口）
  ├── RemoteHttpShellSessionBackend
  └── LocalShellSessionBackend（未来）
  │
  ▼ HTTP 控制面
cute-tool ShellSessionService
  │ ShellBackend（接口）
  ├── E2BPipeCommandBackend
  ├── E2BPtyShellBackend
  └── LocalPtyBackend（未来）
  │
  ▼
ShellSessionRegistry（SQLite + 内存句柄）
  ├── 每会话一个 reader thread
  ├── pending / transcript 输出缓冲
  ├── 沙箱 lease / hold / 续期
  └── completion outbox
```

职责边界：

- **Java**：工具参数、owner/scope 校验、任务登记、HTTP 调用、把结果转成模型可读输出。
- **cute-tool**：会话表、E2B 句柄、reader、输出缓冲、租约、工作区同步、恢复和 `LOST` 判定。
- **E2B**：真正的进程/PTY 和文件系统。

## 五、HTTP 协议

统一前缀 `/v1/shell/sessions`。

### 5.1 启动会话

```http
POST /v1/shell/sessions
```

请求：

```json
{
  "clientRequestId": "uuid",
  "ownerKey": "visitor:...",
  "scopeId": "session-file-scope",
  "command": "npm run build",
  "cwd": "/workspace/xxx",
  "tty": false,
  "yieldTimeMs": 10000,
  "maxOutputTokens": 10000,
  "timeoutSec": 600
}
```

字段说明：

- `clientRequestId`：启动幂等键。HTTP 断开后可按它找回已启动的会话。
- `yieldTimeMs`：本次调用最多观察多久；服务端 clamp 到 250–30000ms。
- `timeoutSec`：会话级最长运行时间；到点由服务端终止并标记 `TERMINATED` 或 `FAILED`。
- `tty=false`：走 `E2BPipeCommandBackend`。
- `tty=true`：走 `E2BPtyShellBackend`，启动持久 bash。

响应：

```json
{
  "sessionId": "sh_01H...",
  "commandId": "cmd_01H...",
  "status": "running",
  "output": "已产生的输出...",
  "cursor": 12,
  "exitCode": null,
  "commandExitCode": null,
  "truncated": false,
  "timedOut": false,
  "backend": "e2b-pipe",
  "pty": false
}
```

行为：

- 进程在 `yieldTimeMs` 内退出：`status="exited"`，返回 `exitCode` 和最终输出，不返回可继续使用的 `sessionId`。
- 进程仍在运行：`status="running"`，返回 `sessionId`，进程继续由 cute-tool 持有。
- PTY 模式下，`sessionId` 指 bash 终端；`commandId` 指本次逻辑命令。命令 sentinel 出现后返回 `commandExitCode`，shell 继续存活并回到 `idle`。
- 启动失败：返回结构化错误码，不创建会话。

### 5.2 写入或轮询

```http
POST /v1/shell/sessions/{sessionId}/input
```

请求：

```json
{
  "ownerKey": "visitor:...",
  "scopeId": "session-file-scope",
  "commandId": "cmd_01H...",
  "chars": "",
  "yieldTimeMs": 30000,
  "maxOutputTokens": 10000,
  "cursor": 12
}
```

行为：

- `chars=""`：只轮询；等待新输出、退出或 `yieldTimeMs` 到点。
- `chars!=""`：先写 stdin，再按同样规则观察。
- `commandId` 可选；不传表示操作当前最新命令。PTY 会话在 `idle` 时收到非空 `chars`，按一条新逻辑命令处理；在 `running_command` 时按写给当前前台进程的原始输入处理。
- `cursor` 可选；不传表示取走当前 `pending` 缓冲。
- 非 TTY pipe 后端支持 stdin；PTY 后端通过 `sandbox.pty.send_stdin` 写入。
- 同一会话的 input 串行执行；`running_command` 时非空 `chars` 是当前前台进程的 stdin，不进入队列；只有 `syncing` 时到达的新命令进入 FIFO 队列，不返回 `SESSION_BUSY`。
- 请求最多等待 `yieldTimeMs` 争取执行；如果轮到时仍未开始，返回 `status="queued"` 和 `commandId`，后续用 `write_stdin` 轮询。
- 不同会话可并行。

响应与启动响应同构，`status` 可能为 `queued`、`idle`、`running_command`、`syncing`、`exiting`、`exited`、`terminated`、`lost`。

### 5.3 终止

```http
POST /v1/shell/sessions/{sessionId}/terminate
```

请求：

```json
{
  "ownerKey": "visitor:...",
  "scopeId": "session-file-scope",
  "reason": "task_stop"
}
```

行为：

- 幂等：已终止或已退出也返回成功。
- 调用 `commands.kill(pid)` 或 `pty.kill(pid)`。
- 停止 reader，释放租约，做一次最终工作区同步。
- 最终状态为 `terminated`。

### 5.4 查询和列表

```http
GET /v1/shell/sessions/{sessionId}?ownerKey=...&scopeId=...
GET /v1/shell/sessions?ownerKey=...&scopeId=...&clientRequestId=...
```

用于 Java 重启后认领、UI 展示、孤儿清理和 `clientRequestId` 幂等恢复。

### 5.5 错误码

| 错误码 | 含义 |
| --- | --- |
| `SHELL_SESSION_NOT_FOUND` | 会话不存在或已 GC |
| `SHELL_SESSION_NOT_OWNED` | owner/scope 不匹配 |
| `SHELL_SESSION_NOT_RUNNING` | 会话已退出/终止 |
| `SHELL_STDIN_CLOSED` | 后端不支持输入或 stdin 已关闭 |
| `SHELL_BACKEND_UNAVAILABLE` | E2B 暂时不可连接 |
| `SHELL_SESSION_LOST` | 沙箱暂停/重建，会话不可恢复 |
| `SHELL_SESSION_LIMIT` | owner 活跃会话数超限 |

同一会话只有在 `syncing` 时，新命令才进入 FIFO 队列，不返回 `SESSION_BUSY`；排队超时返回 `status="queued"` 和 `commandId`。`running_command` 时非空 `chars` 是当前前台进程的 stdin，不是新命令。

## 六、会话模型

### 6.1 Python 侧

```python
@dataclass
class ShellSession:
    session_id: str
    active_command_id: str | None
    client_request_id: str
    owner_key: str
    scope_id: str
    backend: str                 # e2b-pipe / e2b-pty
    sandbox_id: str
    generation: int
    remote_pid: int
    tty: bool
    command: str
    cwd: str
    status: str                  # starting/idle/running_command/syncing/exiting/exited/terminated/lost
    exit_code: int | None
    command_exit_code: int | None
    command_status: str          # queued/running/syncing/done
    created_at: float
    last_used_at: float
    cursor: int
    pending: bytearray
    transcript: bytearray
    handle: Any
    reader: Thread
    lease: SandboxLease
    completion_written: bool
```

状态机：

```text
starting → idle ⇄ running_command → syncing → idle
                ↘ exiting → exited
                ↘ terminated
                ↘ lost
```

- `idle`：PTY shell 在提示符，等待新命令；`session_id` 可复用。
- `running_command`：当前逻辑命令未结束，sentinel 还没出现。
- `syncing`：逻辑命令已结束，正在做命令级工作区同步；新命令排队等待。
- `exiting`：shell 已退出或正在终止，正在做最终工作区同步；此时不要返回 `exited` 给模型，避免文件结果未就绪。
- `lost`：E2B 连接丢失、沙箱 generation 变化或 cute-tool 重启后无法重连。

`queued` 是命令级状态，不是会话级状态：会话仍在 `idle/running_command/syncing`，只是某条新命令还在 FIFO 队列里。

### 6.2 Java 侧

Java 只保存索引：

```text
sessionId
commandId
ownerKey
scopeId
taskId
toolCallId
parentSessionId
parentRequestId
status
command
createdAt
lastUsedAt
```

优先复用 `RuntimeBackgroundTaskRegistry` 或现有任务持久化；如果它不能持久化，新增 `shell_session_ref` 表。Java 不保存 E2B `pid`、PTY 句柄、输出缓冲。

## 七、数据流

### 7.1 启动

```text
Agent
  → Java exec_command
  → ShellSessionService.start
  → POST /v1/shell/sessions
  → cute-tool 校验 owner/scope
  → manager.acquire(owner, timeout_sec=...)
  → prepare_workspace(reconcile + skills)
  → backend.start
  → registry.put
  → reader thread 启动
  → 最多观察 yieldTimeMs
  → 返回 exited 或 running/sessionId
```

### 7.2 轮询/写入

```text
Agent
  → Java write_stdin
  → POST /v1/shell/sessions/{id}/input
  → registry lookup + owner 校验
  → per-session lock
  → status=syncing：入队等待，不返回 SESSION_BUSY
  → status=idle 且 chars 非空：作为新逻辑命令
  → status=running_command 且 chars 非空：作为前台进程原始输入
  → 等待新输出/退出/yield 到点
  → 从 pending 取增量
  → 返回 status/output/cursor/exitCode
```

### 7.2.1 命令结束与命令级同步

```text
PTY reader 看到 sentinel
  → 记录 command_exit_code
  → status=syncing
  → settle_workspace（snapshot + apply + skills）
  → status=idle
  → 取出队列中的下一条命令；若请求已超时，则该项为 queued，后续 poll 再执行
```

- 命令级同步按 `command_id` 记录日志和产物归属。
- 同步期间到达的新命令进入 FIFO 队列，不拒绝；排队超过请求等待窗口则返回 `status="queued"`。
- 非 PTY 没有命令级同步；进程退出后直接做最终同步。

### 7.3 终止

```text
Agent / TaskStop
  → POST /v1/shell/sessions/{id}/terminate
  → kill
  → reader 结束
  → settle_workspace + skills 回写
  → release lease
  → status=terminated
```

### 7.4 后台完成

```text
PTY shell 退出 / pipe 命令退出 / 显式终止
  → status=exiting
  → settle_workspace
  → status=exited
  → 写 completion outbox
  → Java watcher 更新 RuntimeBackgroundTask
  → Agent 本轮已结束则注入 <exec-notification> 唤醒新回合
```

PTY 下单条命令的 sentinel 只代表“这条逻辑命令结束”，不代表 shell 会话完成，不能触发后台唤醒；只有 shell 退出或终止才写 completion。

### 7.5 恢复

```text
cute-tool 启动
  → 扫描 RUNNING/EXITING 会话
  → commands.connect(pid) / pty.connect(pid)
  → 成功：恢复 reader
  → 失败：status=lost
```

恢复期间产生的输出可能丢失；不能承诺完整 transcript。HTTP 层应返回 `LOST`，让模型决定是否重跑。

## 八、后端实现

### 8.1 Python `ShellBackend` 接口

```python
class ShellBackend(Protocol):
    def start(self, spec: ShellStartSpec) -> ShellHandle: ...
    def write(self, handle: ShellHandle, data: bytes) -> None: ...
    def read(self, handle: ShellHandle, cursor: int, wait_ms: int) -> ShellRead: ...
    def terminate(self, handle: ShellHandle) -> None: ...
    def resize(self, handle: ShellHandle, rows: int, cols: int) -> None: ...
```

`ShellHandle` 包住后端私有句柄；对 Java 只暴露 `session_id`。

### 8.2 `E2BPipeCommandBackend`

- `commands.run(cmd, background=True, stdin=True, cwd=..., envs=..., timeout=...)`
- `retain_output=False`，输出只进我们的 `pending/transcript`，避免 SDK 再存一份。
- `write` 用 `handle.send_stdin` 或 `commands.send_stdin(pid, data)`。
- `read` 从内存缓冲取增量；进程退出时从 `CommandHandle` 的 end 事件拿 `exit_code`。
- `terminate` 用 `handle.kill()` 或 `commands.kill(pid)`。
- 适合大多数构建、测试、脚本和需要 stdin 的非交互命令。

### 8.3 `E2BPtyShellBackend`

- `sandbox.pty.create(size, cwd=..., envs=...)` 启动 `/bin/bash -i -l`。
- `write` 用 `sandbox.pty.send_stdin(pid, data)`。
- `terminate` 用 `sandbox.pty.kill(pid)`。
- `resize` 用 `sandbox.pty.resize(pid, size)`。
- 会话状态机为 `idle ⇄ running_command → syncing → idle`；`session_id` 指 bash 终端，`command_id` 指当前逻辑命令。
- 命令执行用 sentinel：

```bash
{ <command>; }; printf '\x1e__CUTE_CMD_DONE__%d\x1e\n' "$?"
```

reader 从输出中剥离 sentinel，记录单条命令的退出码；shell 本身继续存活。

PTY 行为约束：

- 一个 shell 同一时间只能有一个前台命令。`running_command` 状态下写入的字符是当前前台进程的 stdin，不会变成新的 shell 命令。
- `syncing` 状态下到达的新命令进入队列；同步完成后按 FIFO 执行，不返回 `SESSION_BUSY`。
- 想并行执行多条命令，必须开多个 PTY 会话，或使用非 PTY 的独立 pipe 会话。
- `cmd &` 启动的后台作业不受逻辑命令模型管理：bash 会立即回到提示符，sentinel 也会立即出现，但后台进程仍在运行，退出码和后续输出都不在本次 `command_id` 里。需要后台作业时，用单独 pipe 会话，或显式写日志/PID 管理。

sentinel 实现要求：

- 不能依赖 `set -e`；无论命令成功失败都要打印标记。
- 输出中可能包含用户内容，sentinel 必须带随机 nonce，避免误匹配。
- 命令本身是交互程序（`vim`、`top`）时，sentinel 只会在程序退出后出现，这是预期行为。
- 不把 sentinel 暴露给模型。

### 8.4 后端选择

| 参数 | 后端 | 能力 |
| --- | --- | --- |
| `tty=false` | `e2b-pipe` | 任意命令、stdin、增量输出、终止 |
| `tty=true` | `e2b-pty` | 持久 bash、终端语义、连续命令、sentinel 退出码 |

第一版不实现“任意命令 + 真 PTY”。如果后续必须支持，在 E2B 模板里加 PTY helper，而不是在业务层猜。

## 九、输出缓冲与背压

- `pending`：模型 poll 取走的新输出；poll 后清空。
- `transcript`：有界完整记录（建议 1 MiB head/tail），用于最终结果和 UI。
- 每个 chunk 带 `seq`；响应带 `cursor`，可选支持 `sinceCursor` 重试。
- PTY 输出按字节流处理，用增量 UTF-8 解码，不能截断多字节字符。
- PTY 原始 transcript 完整保留；给模型的输出经 `_TerminalOutputFilter` 剥掉 ANSI/OSC/控制字符、
  shell 提示符、内部 wrapper 回显和 stdin echo，只保留命令结果。包装命令启动时执行
  `stty -echo`，避免 `write_stdin` 输入回显污染结果。
- 超过上限时丢中间、保留头尾，标记 `truncated`。
- pipe 后端保留 `stdout`/`stderr` 流类型；对模型默认返回合并文本，必要时附 `streams`。
- poll 等待用条件变量/Event，不要忙轮询。

## 十、沙箱租约与工作区同步

### 10.1 租约

- 启动时 `manager.acquire(owner, timeout_sec=session_timeout + grace, ensure_desktop=False)`。
- 命令执行和 `syncing` 期间持有 lease，并定期续期 `set_timeout`；不要让沙箱在命令中途暂停。
- 命令级同步完成、回到 `idle` 后 `release`，沿用当前生命周期：3 秒 debounce 后 `pause(keep_memory=True)`。
- `idle` 后 `session_id` 仍保留；下次输入先重新 `acquire`/resume 沙箱，再 `pty.connect(pid)` 重连终端。
- 如果 `pty.connect` 失败，标记 `LOST`；不能假装 shell 还在。
- 如果触发 fs-only compact（`keep_memory=False`），PTY 可能失效，同样标记 `LOST`。
- 退出、终止、LOST 时只释放一次。
- 不允许静默新建沙箱替代丢失的会话。
- owner 活跃会话数设上限；是否空闲终止作为配置，默认沿用 full pause 生命周期。

### 10.2 工作区同步

- 启动前：`prepare_workspace`，复用 `bash_sandbox` 的 reconcile、skills 推送逻辑。
- 非 PTY 运行中：不同步；命令退出后做最终 `settle_workspace`。
- PTY 运行中：每条逻辑命令 sentinel 出现后进入 `syncing`，做一次 `settle_workspace`；完成后回到 `idle`，再执行队列中的下一条命令。
- shell 退出/终止后：再做一次最终 `settle_workspace`，覆盖最后一条命令和 shell 级别的变化。
- `status=syncing` 在命令级同步完成前保持不变；同步期间新命令排队，不返回 `SESSION_BUSY`。
- `status=exiting` 在最终同步完成前保持不变；同步完成才变 `exited`。
- 同步冲突沿用现有决策：保留命令退出码，冲突记 warning，不把成功命令改成失败。
- 同一 scope 第一版只允许一个写会话；不同 scope 可并行。避免 `SessionWorkspaceMirror` 并发竞争。

## 十一、Java 接入

### 11.1 工具

新增 `ExecCommandTool`：

```text
command
cwd?
tty?             默认 false
yield_time_ms?   默认 10000
max_output_tokens?
timeout_sec?     会话级超时
```

新增 `WriteStdinTool`：

```text
session_id
command_id?      不传表示当前最新逻辑命令
chars?           默认空，空表示轮询
yield_time_ms?
max_output_tokens?
```

替换 `BashTool`，不保留两个同定位 shell 工具。

工具边界：

- `exec_command` 永远创建新 session；不在已有 session 上执行新命令。
- 复用已有 PTY 终端时，统一用 `write_stdin {session_id, chars:"新命令\n"}`，并且只在 `idle` 时生效。
- `running_command` 时 `write_stdin` 的非空 `chars` 是当前前台进程的 stdin，不会变成新命令。
- 想并行跑另一条命令，开新 session，不要往正在运行的 shell 里塞。

### 11.2 ShellSessionBackend

```java
public interface ShellSessionBackend {
    ShellStartResult start(ShellStartRequest request, AgentContext context);
    ShellInputResult input(ShellInputRequest request, AgentContext context);
    ShellTerminateResult terminate(String sessionId, AgentContext context);
    Optional<ShellSessionInfo> describe(String sessionId, AgentContext context);
}
```

- `RemoteHttpShellSessionBackend` 使用 `RemoteHttpPort` 和 `SandboxRemoteEndpoint`。
- 工具层不直接拼 HTTP。
- 启动超时 = `yieldTimeMs + 10s`；input 超时同理；terminate 30s。
- 启动请求带 `clientRequestId`；超时后可按它查询认领，避免孤儿会话。
- 非空 `write_stdin` 不做自动重试；空轮询可以重试。

### 11.3 TaskStop

扩展 `TaskStopTool`：

- `agent_id`：保持现有子 Agent 停止逻辑。
- `session_id`：停止 shell 会话，调用 `ShellSessionBackend.terminate`。
- 两者必须二选一；都为空或都传时报参数错误。
- 工具描述、`ToolDisplayProjector`、`ToolObservationFormatter` 同步更新。

### 11.4 RuntimeBackgroundTask

- 启动 shell 会话时登记 `RuntimeBackgroundTask`：

```text
id = sessionId
type = TYPE_LOCAL_SHELL
status = running
command = ...
parentSessionId / parentRequestId / parentToolUseId
```

- 退出/终止/丢失时更新任务状态。
- 后台完成通知沿用 `BackgroundTaskAutoContinuationApplicationService` 的 `SOURCE_BASH`。
- 通知去重：
  - completion 写出时 claim 一次。
  - 模型已经 poll 到 `exited` 并消费结果时，标记已读，避免重复唤醒。

### 11.5 Java 重启

- Java 重启后按 `clientRequestId` 或 `sessionId` 查询 cute-tool，重建 `RuntimeBackgroundTask`。
- 查询不到则标记 `LOST`。
- 不信任模型传入的任意 `session_id`；必须校验 owner/scope。

## 十二、分阶段任务

首版范围：Phase 1–3 全部交付，PTY 不是可选后置；Phase 4–5 是上线前的恢复、通知和旧链路清理。

### Phase 0：协议与骨架

- 新增 Python DTO：`ShellStartRequest/Response`、`ShellInputRequest/Response`、`ShellTerminateRequest/Response`。
- 新增 Java DTO 和 `ShellSessionBackend` 接口。
- 新增错误码枚举和状态枚举。
- 补协议单测，不接真实 E2B。

验收：Java/Python 都能编译；DTO 字段一致；错误码快照测试通过。

### Phase 1：Pipe 后端 MVP

- 新增 `ShellSessionRegistry`、`ShellSessionService`、`E2BPipeCommandBackend`。
- 实现 `/v1/shell/sessions`、`/input`、`/terminate`、`GET`。
- 启动时 `commands.run(background=True, stdin=True)`，reader 持续读事件。
- 输出 `pending/transcript`、per-session lock、租约持有。
- 复用 `bash_sandbox` 的 workspace prepare/settle 逻辑。

验收：真实 E2B 上完成：

1. 快命令直接返回，无 `sessionId`。
2. 长命令返回 `sessionId`，空 poll 拿增量输出。
3. `chars` 写入 stdin 后命令继续执行。
4. terminate 后状态为 `terminated`，租约释放。

### Phase 2：Java 工具与任务

- 新增 `ExecCommandTool`、`WriteStdinTool`、`RemoteHttpShellSessionBackend`。
- 注册工具；更新白名单、工具描述、display/observation。
- 启动时登记 `RuntimeBackgroundTask`。
- 扩展 `TaskStopTool` 支持 `session_id`。
- 删除模型侧 `bash` 工具入口。

验收：

1. Agent 能完成快命令、长命令、stdin 写入、TaskStop。
2. UI 能看到 `local_shell` 后台任务。
3. 非 owner 的 `session_id` 被拒绝。
4. 旧 `bash` 不再出现在工具清单和提示词中。

### Phase 3：PTY Shell 后端（首版必须）

- 新增 `E2BPtyShellBackend`。
- `pty.create` + `pty.send_stdin` + `pty.kill` + `pty.resize`。
- sentinel 包装、剥离、单条命令退出码。
- `tty=true` 启动持久 bash；`cd`、环境变量、连续命令保留。
- `idle ⇄ running_command → syncing → idle` 状态机；同步期间命令入队。
- `session_id` 指终端，`command_id` 指逻辑命令。
- 前台命令串行；`cmd &` 后台作业不纳入逻辑命令管理。
- 测试交互式确认、失败命令、`set -e`、含 sentinel 文本的输出。

验收：

1. `exec_command {command:"bash", tty:true}` 返回 `sessionId`。
2. 连续 `write_stdin` 能在同一个 shell 里执行多条命令。
3. `cd` 后下一条命令仍在目标目录。
4. 单条命令失败时返回对应退出码，shell 不退出。
5. `exit` 或 TaskStop 后状态正确。

### Phase 4：恢复、完成通知、GC

- SQLite 持久化会话元数据。
- 启动时 `commands.connect` / `pty.connect` 恢复；失败标记 `LOST`。
- completion outbox + Java watcher + 唤醒去重。
- 退出会话保留 TTL（建议 10 分钟），之后 GC。
- owner 活跃会话上限和空闲回收。

验收：

1. cute-tool 重启后，活会话能恢复或明确 `LOST`。
2. Java 重启后能按 `clientRequestId` 认领。
3. 沙箱 pause/resume 后旧会话不再假装运行。
4. 后台完成后只唤醒一次。

### Phase 5：删除旧链路与文档

- 删除 `/v1/tool/bash`、`BashTool`、`run_bash_sandbox` 中只服务一次性调用的代码。
- 更新 `application-prod.yml` / `application-dev.yml` 工具白名单。
- 更新 Agent 提示词中所有 `bash` 工具说明。
- 更新 `docs/reference/tool-catalog.md`、`docs/reference/api-catalog.md`、`docs/reference/test-suite-map.md`。
- 如新增配置，更新 `docs/reference/configuration-catalog.md`。
- 更新 `docs/product/feature-matrix.md` 中 shell 能力描述。

验收：

- 全仓搜索不到模型可见的旧 `bash` 工具入口。
- 不存在 `bash` 与 `exec_command` 双路径。
- `scripts/check-docs.ps1` 通过。

## 十三、测试计划

### Python

- `tests/test_shell_session_registry.py`
- `tests/test_shell_session_service.py`
- `tests/test_shell_session_api.py`
- `tests/test_e2b_pipe_backend.py`
- `tests/test_e2b_pty_backend.py`
- `tests/test_shell_session_workspace.py`

覆盖：

- 快命令/长命令/无输出命令。
- 空 poll、增量 poll、cursor。
- stdin 写入、非 TTY 不支持输入。
- PTY `cd` 持久、sentinel、失败命令、`set -e`。
- owner/scope 不匹配。
- 同会话串行、不同会话并行。
- 输出截断、UTF-8 多字节。
- 租约持有/释放、pause/resume、LOST。
- 启动幂等、HTTP 断开后认领。
- 非 PTY 在开始/结束同步；PTY 在命令 sentinel 后同步 + shell 退出最终同步。
- `running_command` 时非空 `chars` 作为 stdin，不排队、不生成新命令。
- `syncing` 期间新命令排队，不返回 `SESSION_BUSY`。
- 排队超时返回 `status="queued"` 和 `command_id`，后续 poll 继续。
- `command_id` 隔离：命令 A 的迟到 poll 不会读到命令 B 的输出。

### Java

- `ExecCommandToolTest`
- `WriteStdinToolTest`
- `TaskStopToolTest`
- `RemoteHttpShellSessionBackendTest`

覆盖：

- 参数校验和状态映射。
- `sessionId` 索引写入/查询。
- `TaskStop` 分派 `agent_id` / `session_id`。
- 后台任务完成通知去重。
- HTTP 超时、4xx/5xx、`LOST` 错误映射。

### E2B Smoke

扩展 `cute-tool/scripts/e2b_template/smoke_test.py`：

1. pipe 后端：快命令、长命令、stdin、kill。
2. PTY 后端：`pty.create`、`send_stdin`、`connect`、`kill`。
3. 沙箱 pause/resume 后旧会话 `LOST`。
4. 工作区同步：开始前上传、退出后回传、skills 回写。

## 十四、风险与决策

| 风险 | 决策 |
| --- | --- |
| E2B PTY 只能开 bash | `tty=true` 定义为持久 shell；任意命令用 `tty=false` |
| PTY 单命令退出码缺失 | sentinel + nonce；测试覆盖失败命令和 `set -e` |
| 工作区并发冲突 | 同 scope 第一版只允许一个写会话 |
| 命令同步期间又来新命令 | 入队 FIFO，不返回 `SESSION_BUSY` |
| PTY 一个 shell 只能跑一个前台命令 | 并行命令用多个 session |
| `running_command` 时误发新命令 | 非空 `chars` 当 stdin；新命令等 `idle` 或开新 session |
| `cmd &` 后台作业提前触发 sentinel | 逻辑命令只管理前台命令；后台作业用单独 session 或日志/PID |
| `session_id` 与 `command_id` 混用 | `session_id` 指终端，`command_id` 指逻辑命令 |
| HTTP 断开产生孤儿 | `clientRequestId`、列表查询、TTL 清理 |
| 沙箱暂停/重建 | 持有租约 + 续期；失效后 `LOST`，不重建冒充 |
| 后台通知重复 | completion claim + poll 消费标记 |
| 输出过大 | head/tail 缓冲 + `truncated`；不无限堆内存 |
| 旧 `bash` 残留 | Phase 5 显式删除，全仓搜索确认 |

## 十五、Agent 交互样例

### 样例 1：快命令

```text
Agent: exec_command { command: "ls -la", yield_time_ms: 10000 }
→ status=exited, exit_code=0, output=...
```

### 样例 2：长构建

```text
Agent: exec_command { command: "npm run build", yield_time_ms: 10000 }
→ status=running, session_id=sh_123, output="vite building..."
Agent: write_stdin { session_id: "sh_123", chars: "", yield_time_ms: 30000 }
→ status=running/exited, output=新增日志
```

### 样例 3：stdin

```text
Agent: exec_command { command: "python setup.py", tty: false }
→ status=running, session_id=sh_456, output="Proceed? [y/N]"
Agent: write_stdin { session_id: "sh_456", chars: "y\n" }
→ status=exited, exit_code=0
```

### 样例 4：PTY 持久 shell

```text
Agent: exec_command { command: "pytest -q", tty: true }
→ status=idle, session_id=sh_shell, command_id=cmd_1, command_exit_code=0
  （sentinel 已出现，命令级同步完成；shell 继续存活）
Agent: write_stdin { session_id: "sh_shell", chars: "cd /workspace\n", yield_time_ms: 10000 }
→ status=idle, command_id=cmd_2
Agent: write_stdin { session_id: "sh_shell", chars: "pytest -q\n", yield_time_ms: 30000 }
→ status=idle, command_id=cmd_3, command_exit_code=0
Agent: TaskStop { session_id: "sh_shell" }
```

### 样例 5：并行

```text
Agent: exec_command { command: "npm run dev", yield_time_ms: 5000 }
→ session_id=sh_dev
Agent: exec_command { command: "curl -s localhost:3000", yield_time_ms: 10000 }
→ 直接返回请求结果
Agent: write_stdin { session_id: "sh_dev", chars: "" }
→ dev server 日志
Agent: TaskStop { session_id: "sh_dev" }
```

## 十六、完成标准

- `exec_command` 的快命令/长命令行为与 Codex 一致。
- `write_stdin` 的空轮询/写入行为与 Codex 一致；pipe 后端额外支持 stdin。
- `exec_command` 只创建新会话；`write_stdin` 复用已有会话，`running_command` 时非空输入只作为 stdin。
- `TaskStop` 能停止 shell 会话和子 Agent。
- PTY 会话支持连续命令、`cd` 持久、单命令退出码。
- `session_id` 与 `command_id` 职责清晰：前者复用终端，后者隔离单条命令输出。
- 命令级同步期间新命令排队，不返回 `SESSION_BUSY`。
- 沙箱租约、工作区同步、skills 回写正确。
- cute-tool/Java 重启后可恢复或明确 `LOST`。
- 后台完成只唤醒一次。
- 旧 `bash` 路径彻底删除。
- Python/Java 测试通过；真实 E2B smoke 通过；`scripts/check-docs.ps1` 通过。
