---
title: E2B Shell 会话收尾与文件流式传输开发计划
type: plan
status: completed
owner: wwz
created: 2026-12-19
last_reviewed: 2026-12-19
scope: cute-tool + domain + docs
---

# E2B Shell 会话收尾与文件流式传输开发计划

> 2026-12-22 计划审计确认已完成，归档。

> 状态：已完成（2026-12-19）  
> 日期：2026-12-19  
> 关联计划：`docs/plans/active/2026-12-18-e2b-pty-exec-session-plan.md`  
> 目标：在同一次开发批次里完成两件事：
> 1. 把 E2B 文件上传/下载从“整文件内存搬运”改为“流式 + 分片 + 校验 + 原子替换”；
> 2. 补齐 Codex 式 Shell 会话的观察窗口、结果语义、跨进程恢复、孤儿进程和进程树清理。

## 0. 目标与边界

本计划解决的不是“有没有 shell 工具”，而是两个正确性问题：

- **文件传输**：大文件不再整块进内存，不再用单个巨大请求硬扛，下载失败不污染本地文件。
- **Shell 会话**：`exec_command` 返回不等于命令结束；运行中不能误判成功；Python 重启、进程泄漏和子进程残留要有明确处理。

本计划继续遵守以下边界：

- 本地 workspace 是用户可见的真相源，E2B 是执行镜像。
- Java 只做控制面，不持有 E2B 进程句柄和输出缓冲。
- 不保留新旧两套并存链路：旧整文件下载、`BytesIO` 汇总、错误的 `ok` 语义在验证通过后删除。
- 不把 Jupyter 内核改成 shell 会话，不合并 `code_execution` 和 `exec_command`。
- 不做远端临时 part + `cat` 拼接式的分片上传；E2B SDK 没有公开 append 接口，本轮“单文件分片”落在本地流式 chunk 读取，远端仍是一次完整覆盖写。

## 1. 当前基线

### 1.1 文件传输现状

- 上传入口在 `cute-tool/cute_tool/tool/e2b_file_upload.py:51`，当前按文件聚合批次，`_split_upload_batches` 不拆单文件，见 `cute-tool/cute_tool/tool/e2b_file_upload.py:145`。
- 会话同步推送在 `cute-tool/cute_tool/tool/e2b_session_sync.py:1357`，原来直接从本地读整文件再交给 `write_files`。
- 会话同步下载在 `cute-tool/cute_tool/tool/e2b_session_sync.py:761`，原来用 `format="bytes"` 或 `BytesIO` 汇总后落盘。
- 远端变化回传、恢复下载和旧兼容入口分别在 `cute-tool/cute_tool/tool/e2b_session_sync.py:1119`、`:1236`、`:1487`。
- skill 下载仍在 `cute-tool/cute_tool/tool/bash_sandbox.py:1007` 使用整文件 `format="bytes"`。
- 当前工作树中已有上一轮未完成的 `FileChunkStream`、`format="stream"` 和测试改动；Phase 0 先收口这些改动。

### 1.2 Shell 会话现状

- `ShellSessionRegistry` 当前是内存表，见 `cute-tool/cute_tool/tool/shell_session.py:294`。
- `_wait_for_start` 以 `session.buffer` 有内容作为提前结束条件，见 `cute-tool/cute_tool/tool/shell_session.py:502`、`:506`；普通 pipe 和 PTY 都会走这里。
- `write_stdin` 的等待循环也有“有增量输出就返回”的同类语义。
- Python 返回的 `status`、`command_status` 和 `session_id` 已能表达运行中；但 Java 的 `ok` 字段当前会把 `running_command` 判为 `true`，见 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/shell/session/ShellToolSupport.java:92`。
- 终止会话当前只清理记录的 `handle` 或 `remote_pid`，见 `cute-tool/cute_tool/tool/shell_session.py:906`；没有使用 `commands.list()` 做孤儿对账，也没有进程树清理。
- `exec_command`、`write_stdin`、`TaskStop`、后台任务注册和 completion 唤醒已经有基础实现，本计划只补正确性和收尾，不重写主协议。

## 2. 实施顺序

1. **Phase 0**：收口当前工作树，确认基线，不碰本次无关改动。
2. **Phase 1**：文件上传流式化与大文件隔离。
3. **Phase 2**：文件下载流式落盘、校验和原子替换。
4. **Phase 3**：Shell 观察窗口与结果语义修正。
5. **Phase 4**：Shell 跨进程恢复、孤儿进程和进程树清理。
6. **Phase 5**：定向测试、真实 E2B smoke、文档同步和检查。

先做文件传输，是因为边界清晰、收益直接；Shell 恢复和清理会改控制面，放在文件传输稳定之后。

## 3. Phase 0：收口当前工作树

### 任务

- 用 `git diff -- cute-tool/tests/test_e2b_session_sync_resilience.py` 等定向 diff 检查上一轮改动，不扫描或修改无关文件。
- 保留正确的流式方向：可重复打开的 `FileChunkStream`、`files.read(format="stream")`、对应测试。
- 删除不完整的 `BytesIO` 汇总路径、`format="bytes"` 回退和临时测试桩。
- 确认 `e2b_session_sync.py`、`e2b_file_upload.py`、`bash_sandbox.py`、`e2b_skill_sync.py` 只包含本次需要的改动。
- 确认不碰 `ShellCompletionWatcher`、现有后台任务、其他未提交业务改动。

### 验收

- 工作树 diff 只包含本计划相关文件。
- 不存在的旧内存整文件路径不再被生产代码调用。
- 基线测试可运行，测试桩不再错误地要求 `bytes`。

## 4. Phase 1：文件上传流式化与大文件隔离

### 4.1 上传分类

在 `cute-tool/cute_tool/tool/e2b_file_upload.py:51` 区分两类文件：

- **小文件**：按 `E2B_FILE_UPLOAD_MAX_BYTES` 聚合成批，继续使用 `write_files`。
- **大文件**：单文件单独成批，使用本地文件对象或 `FileChunkStream`，让 E2B SDK 走 `octet-stream` 流式上传。

判定规则：

- 文件大小超过批次阈值（先沿用 `E2B_FILE_UPLOAD_MAX_BYTES`，必要时增加独立阈值的环境变量）时，不进入小文件批次。
- 大文件不与其他文件混批，避免一个慢文件拖住整批重试。
- 移除“`FileChunkStream` 被估算为 64KB，因而混进小文件批次”的错误。
- `FileChunkStream` 必须可重复迭代：每次重试重新打开本地文件，不能重用一个已耗尽的生成器。

### 4.2 统一上传调用点

- `cute-tool/cute_tool/tool/e2b_session_sync.py:1357` 的 `_push_local_changes` 使用统一的“小文件批量 / 大文件流式”逻辑。
- `cute-tool/cute_tool/tool/bash_sandbox.py` 的 `_e2b_upload_tree` 不再直接 `path.read_bytes()`。
- `cute-tool/cute_tool/tool/e2b_skill_sync.py` 的 skill 推送复用同一套上传入口。
- 所有路径继续保留路径安全校验和有限重试。

### 4.3 上传验收

- 小文件仍只发批量 `write_files` 请求。
- 大文件以文件流/iterator 形式交给 SDK，不再整文件 `bytes` 入内存。
- 单文件失败重试时能重新生成 chunk stream。
- 大文件不会被塞进小文件批次。
- 上传完成后仍以远端 snapshot 确认真实存在，不保存不完整 baseline。

## 5. Phase 2：文件下载流式落盘、校验和原子替换

### 5.1 流式读取

在 `cute-tool/cute_tool/tool/e2b_session_sync.py` 提供统一远端读取原语：

- 使用 `files.read(remote_path, format="stream", request_timeout=...)`，逐块产出 bytes。
- 删除 `BytesIO` 汇总和 `format="bytes"` 回退；SDK 不支持流式时明确失败，不偷偷退回整文件内存路径。
- 正确关闭流对象，读完或异常都释放连接。

### 5.2 流式下载到本地

新增统一的“远端流 → 本地临时文件”函数：

- 在每个目标目录创建临时文件，边读边写。
- 写入过程中同步统计：
  - 实际字节数；
  - 增量的 SHA-256。
- 有 `expected_size` 时必须校验大小。
- 有 `expected_hash` 时必须校验 SHA-256；普通 workspace mirror 的远端快照目前没有 hash，至少校验 size 并在诊断信息中保留算出的本地 hash。
- 校验通过后调用现有原子替换；失败删除临时文件，不覆盖原目标。
- 不把整文件内容放进 `bytes`、`bytearray` 或 `BytesIO`。

### 5.3 调用点收口

以下路径全部改走新下载函数：

- `cute-tool/cute_tool/tool/e2b_session_sync.py:1119`：`apply_remote_changes`。
- `cute-tool/cute_tool/tool/e2b_session_sync.py:1236`：`_recover_remote_changes`。
- `cute-tool/cute_tool/tool/e2b_session_sync.py:1487`：`download_changed_files`。
- `_remote_matches_local`：改为流式计算远端 size + SHA-256，不再整文件读取。
- `_push_local_changes` 中“manifest 没有 baseline 时比较本地和远端”的分支：改为双方流式计算 hash，不能用 `path.read_bytes()` 对比。
- `cute-tool/cute_tool/tool/bash_sandbox.py:1007` 的 skill 下载：使用同一流式下载函数，并传入远端已有的 `size` 和 `sha256` 做校验；旧的整块 `_incremental_write_skill_file` 下载路径删除或改为只接受已校验的流式结果。

### 5.4 下载验收

- 下载过程中内存峰值与 chunk 大小相关，不与文件大小成正比。
- 大小不符、hash 不符都会失败，且目标文件保持旧内容。
- 临时文件无论成功失败都被清理。
- 远端变化、恢复下载、兼容下载入口和 skill 下载都不再使用 `format="bytes"` 整文件读取。

## 6. Phase 3：Shell 观察窗口与结果语义

### 6.1 观察窗口

改动 `cute-tool/cute_tool/tool/shell_session.py:502` 的启动等待和 `write_stdin` 的等待循环：

- 普通 pipe 和 PTY 使用同一语义。
- 不再“只要 `session.buffer` 有内容就提前返回”。
- 进程在窗口内结束：立即返回最终输出和退出码。
- 窗口到期仍运行：返回 `session_id`、当前输出、`status=running_command`，明确提示继续 `write_stdin`。
- 返回结果不杀进程，不关闭终端，不把“有输出”当成“执行完成”。

“进程真的结束”必须按后端判断，不能靠“没有输出”或“输出过一行”：

- **普通 pipe**
  - 以 `CommandHandle` 迭代结束、`CommandResult.exit_code` 可用或 session 进入 `exited/terminated/lost` 为准。
  - 当前 `_read_pipe` 在读完后设置 `exiting/exited`，见 `cute-tool/cute_tool/tool/shell_session.py:740`；等待逻辑改为监听这些终态。
  - 管道命令自身退出后不能在该 session 里追加新命令，但仍必须先把最终输出和退出码取完。

- **PTY**
  - bash 常驻，`CommandHandle` 结束不代表单条命令结束，不能用它判断命令完成。
  - 以 sentinel 命令结束标记和注入的退出码为准，见 `cute-tool/cute_tool/tool/shell_session.py:672`；等待 `command_status=done`，或 shell 退出，或窗口到期。
  - shell prompt、命令回显、首行输出都不能单独触发完成。

- **通用原则**
  - 有输出但进程仍在运行：继续在窗口内收集；窗口到期返回 `session_id` + `running_command`。
  - 没有输出但进程仍在运行：同样继续等待到窗口到期，不能因为暂时安静就提前判完成。
  - 只有“进程/命令终态”或“窗口到期”两个条件决定是否返回。

### 6.2 避免 Agent 误判

- Python 响应继续包含 `status`、`command_status`、`session_id`、`command_id`、`cursor`。
- Java `ShellToolSupport.resultData` 的 `ok` 改为只表示“命令终态成功”；`running_command` 不能被判成 `ok=true`。
- 运行中、已退出成功、已退出失败、终止、丢失要能被模型直接区分。
- 检查 `max_output_tokens` 截断时的 cursor 推进：不能把未展示的中间数据静默标成已消费，至少要明确 `truncated` 并让 cursor 与已消费内容一致。
- PTY 的 shell prompt/回显不能单独触发“完成”判断。

### 6.3 验收

- pipe 命令先输出一行、再继续运行：在窗口内不会提前返回；窗口到期返回 `session_id` + `running_command`。
- PTY 启动命令后出现 prompt/首行输出：不会误判为命令结束。
- 进程在窗口内快速退出：立即返回终态和退出码。
- Java 返回中运行中的 `ok` 不再为 `true`，模型必须继续 `write_stdin`。

## 7. Phase 4：Shell 跨进程恢复、孤儿进程和进程树

### 7.1 会话持久化与跨进程恢复

- 持久化 Shell 会话薄元数据：`session_id`、`owner_key`、`scope_id`、`sandbox_id`、`generation`、`remote_pid`、`tty`、`cwd`、状态、创建/最近使用时间、当前 `command_id`。
- 内存表继续持有 live handle、reader thread、buffer、lease；持久化表只用于重启后定位。
- cute-tool 重启后按需恢复：
  - PTY：调用 `pty.connect(remote_pid, timeout=0)` 重连，重新启动 reader。
  - Pipe：在 SDK 支持且进程仍存活时调用 `commands.connect(remote_pid)` 重连。
  - 校验 owner、scope、sandbox、generation，禁止跨会话接管。
  - 恢复成功后继续 `write_stdin`；恢复失败则标记 `lost`，返回明确错误码，提示重新创建会话。
- 重启期间无法恢复的内存输出不假装回放；只在响应中明确“历史输出可能不完整”或标记丢失。

### 7.2 孤儿进程对账

- 启动时注入唯一环境标记：
  - `CUTE_SHELL_SESSION_ID=<session_id>`
  - `CUTE_OWNER_KEY=<owner_key>`
  - `CUTE_SCOPE_ID=<scope_id>`
  - 可选 `CUTE_SHELL_STARTED_AT=<timestamp>`
  - 通过 `commands.run(..., envs=...)` 和 `pty.create(..., envs=...)` 注入，子进程默认继承。
- 持久化会话账本，记录 `session_id / owner / scope / sandbox_id / generation / remote_pid / tty / cwd / 启动时间`；重启后先查账本，不靠猜。
- `commands.list()` 只作为候选发现，不直接作为杀进程依据。它返回 `pid / cmd / args / cwd / envs / tag`，但没有完整父子进程树。
- 只有同时满足以下条件才认定为“自己的孤儿”：
  - `envs.CUTE_SHELL_SESSION_ID` 与账本中的 `session_id` 完全一致；
  - owner、scope 匹配；
  - cwd 位于对应会话工作区下；
  - pid 在账本中，或者是账本中 pid 的后代。
- 在启动恢复、会话 GC、终止会话时调用 `commands.list()` 做对账；对已经结束的会话，清理其远端残留进程并更新任务状态。
- 没有唯一环境标记、标记冲突、pid 复用、父进程关系变化时，一律不自动杀；标记为 `orphan_unconfirmed`，记录证据并交给上层人工确认。
- 不按 `cwd` 或命令文本批量杀进程，不使用 `pkill -f "node"` 这类宽匹配；避免误杀同沙箱其他 owner 或其他 shell 会话。
- 提供手动清理入口时必须先返回预览清单和证据，确认后才执行，不能静默自动清理。

### 7.3 进程树清理

- 先验证 E2B `handle.kill()` / `pty.kill()` 是否只杀主进程。
- 如果 SDK 不提供进程组语义，使用远端 `ps -eo pid,ppid,pgid,sid,args` 建立进程树，先杀最深后代，再杀父进程；或者使用受控的 `pkill -TERM -P` / 进程组清理。
- 清理顺序固定为：确认归属 → `TERM` → 有限等待 → 复查 → 仍在则 `KILL`。
- 覆盖 `bash` 启动 `node`、`npm`、测试子进程等场景。
- 只在能够确认进程树归属时递归清理，避免误杀同沙箱其他会话。
- 清理前记录 `pid / ppid / pgid / sid / cmd / cwd / env marker`，清理后再次 `commands.list()` 复查。

### 7.4 验收

- 重启后能恢复的 PTY/pipe 会话继续可用；不能恢复的明确返回 lost。
- `TaskStop` 和 `terminate` 后不会留下当前会话启动的子进程。
- 重启后通过 `commands.list()` 能发现并保守清理属于旧会话的孤儿进程。
- 不误杀同一沙箱里其他 owner 或其他 shell 会话的进程。

## 8. 测试计划

### 8.1 Python 文件传输

- 小文件批量：多文件按体积聚合，仍调用 `write_files`。
- 大文件上传：单文件独立成批，传入可迭代流而非 `bytes`；重试重新生成完整流。
- 大文件阈值：超过阈值的文件不混入小文件批次。
- 流式下载：使用 `format="stream"` 逐块写入，目标文件原子替换。
- 下载校验：size 不符、hash 不符、流中途异常都不覆盖旧文件，并清理临时文件。
- 远端 hash 比较：`_remote_matches_local` 和 manifest 缺失比较不整文件读取。
- skill 下载：使用远端 size + sha256 校验。
- 回归：`cute-tool/tests/test_e2b_session_sync*.py`、`test_e2b_skill_sync.py`、`test_e2b_remote_seam.py`、`test_e2b_sandbox_backend.py`。

### 8.2 Shell 会话

- `yield_time_ms`：pipe 和 PTY 都覆盖“有输出但未结束”和“窗口内结束”两种情况。
- 结果语义：运行中 `ok` 不为成功；终态成功、终态失败、lost、terminated 可区分。
- 跨进程恢复：单测模拟持久化表、PTY `connect` 成功/失败、pipe `connect` 成功/失败、owner 不匹配。
- 孤儿对账：模拟 `commands.list()`，只清理匹配当前会话的进程；不匹配时不杀。
- 进程树清理：模拟主进程 + 子进程，验证先 TERM 后 KILL 和兜底路径。
- 清理安全性：覆盖标记匹配、owner 不匹配、pid 复用、子进程继承标记、无标记、进程已消失、`env -i` 丢失标记等场景；不能确认时断言不执行 kill。
- 回归：`cute-tool/tests/test_shell_session.py`，Java `ExecCommandToolTest`、`WriteStdinTool` 相关测试、`ShellAndWebSearchToolTest`。

### 8.3 真实验证

- 真实 E2B 文件 smoke：上传一个几 MB 文件，下载并校验 SHA-256。
- 真实 E2B shell smoke：长命令在 `yield_time_ms` 内先输出再结束；窗口到期返回 `session_id` 后可继续轮询。
- 真实 E2B 进程树 smoke：启动会派生子进程的命令，`TaskStop`/`terminate` 后确认子进程不存在。
- 如环境允许，模拟 cute-tool 重启并验证 PTY/pipe 恢复或明确 lost。

## 9. 文档影响面

实现完成后同步更新：

- `docs/reference/shell-session-contract.md`：观察窗口、结果语义、恢复、孤儿清理、进程树清理。
- `docs/reference/e2b-user-sandbox-lifecycle-contract.md`：文件流式、大文件阈值、重试与生命周期。
- `docs/reference/cute-tool-runtime-contracts.md`：工作区同步与 Shell 控制面变化。
- `docs/reference/configuration-catalog.md`：新增或调整的流式/chunk/阈值配置。
- `docs/reference/test-suite-map.md`：新增保护测试。
- `docs/README.md`：加入本计划索引。

最后运行：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

## 10. 完成标准

- 文件上传不再对大文件调用整文件 `read_bytes()`；大文件独立走 SDK 流式上传，重试可重新打开流。
- 文件下载不再使用 `BytesIO` 汇总或 `format="bytes"` 整文件读取；边读边写、校验、原子替换、失败清理全部有测试。
- Shell 启动和 `write_stdin` 不再因“有输出”误判完成；运行中不会被 Java 判成 `ok=true`。
- Python 重启后可恢复的会话能重连，不能恢复的明确返回 lost，不静默吞掉。
- 孤儿进程和子进程能被保守识别、清理和验证。
- 无法确认归属、标记缺失或冲突的进程不自动清理，必须转为人工确认。
- 定向测试、相关回归、真实 E2B smoke 和 `scripts/check-docs.ps1` 全部有结果记录。
- 不保留旧的整文件上传/下载链路和错误的完成语义。

## 11. 实施结果（2026-12-19）

- 文件上传：小文件继续批量 `write_files`；大文件独立成批走可重复迭代的 `FileChunkStream`，重试重新打开本地文件；`E2B_FILE_UPLOAD_CHUNK_BYTES` 控制分块大小。
- 文件下载：全部改为 `files.read(format="stream")` 逐块写临时文件，统计 size + SHA-256，校验后原子替换；失败清理临时文件并保留旧文件；`format="bytes"` / `BytesIO` 汇总路径已删除。
- Shell 观察窗口：pipe 与 PTY 都不再因“有输出”提前返回，只在后端终态或 `yield_time_ms` 到期时返回；PTY sentinel 支持跨 chunk 拆分；截断时 cursor 只推进已返回字节。
- 结果语义：Java `ok` 只在命令终态成功时为 true；`ShellCompletionWatcher` 对非零退出码收口为 failed。
- 跨进程恢复：新增 SQLite 账本 `e2b_shell_session` / `e2b_shell_completion`；PTY 走 `pty.connect`、pipe 走 `commands.connect`，校验 owner/scope/sandbox/generation，失败返回 `SHELL_SESSION_LOST`。
- 进程清理：注入会话环境标记；`commands.list()` 仅作候选发现；按标记、owner、scope、cwd、进程树五条件确认；无法确认只记录 `orphan_unconfirmed`；确认后按最深后代优先执行 TERM → 等待 → 复查 → KILL。
- 验证结果：Python 定向回归 197 passed；Java `ExecCommandToolTest` / `ExecCommandToolIntentTest` / `RemoteHttpShellSessionBackendTimeoutTest` / `ShellAndWebSearchToolTest` 共 19 passed，domain 定向测试通过；真实 E2B 冒烟通过（大文件流式上传下载、长 pipe 观察窗口、PTY 连续命令、进程树终止）；`scripts/check-docs.ps1` 为 0 failures、0 broken links、0 broken code anchors。
- 已知无关失败：`ToolContractCoverageTest.schemaSerializationMatchesBaseline` 报 `deep_search` schema hash 与 HEAD 基线不一致，属于本次改动前既有问题，未修改无关基线。
