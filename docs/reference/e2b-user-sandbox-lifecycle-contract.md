---
title: E2B 用户级沙箱生命周期与会话隔离契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-29
verified_commit: 86e17304
scope: user sandbox acquire/release/pause/reaper + home/session workspace sync
source_zread:
supersedes:
superseded_by:
---

# E2B 用户级沙箱生命周期与会话隔离契约

## 它解决什么问题

说明 cute-tool 怎样按 owner 复用 E2B 沙箱、何时 pause/resume、怎样防止同会话并发抢跑，以及本地共享 Home（登录用户）/会话 workspace（visitor 回退）与远端怎样双向同步。

## 适用范围

- `UserSandboxManager`
- `e2b_session_sync.py`
- `e2b_session_context` / `e2b_user_sandbox` 状态表
- cute-tool workspace mirror 相关测试

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `cute-tool/cute_tool/tool/user_sandbox_manager.py`
  - `cute-tool/cute_tool/tool/e2b_session_sync.py`
  - `cute-tool/cute_tool/tool/e2b_home_sync.py`
  - `cute-tool/cute_tool/tool/e2b_home_watcher.py`
- 保护测试：
  - `cute-tool/tests/test_bash_sandbox.py`
  - `cute-tool/tests/test_user_sandbox_manager.py`
  - `cute-tool/tests/test_e2b_sandbox_backend.py`
  - `cute-tool/tests/test_e2b_home_callers.py`
  - `cute-tool/tests/test_e2b_home_reconcile.py`
  - `cute-tool/tests/test_e2b_home_sync_push.py`
  - `cute-tool/tests/test_e2b_home_sync_pull.py`
  - `cute-tool/tests/test_e2b_home_watcher.py`

## 字段 / 契约来源

沙箱状态包括 `MISSING`、`CREATING`、`RUNNING`、`FULL_PAUSING`、`FULL_PAUSED`、`COMPACTING`、`FS_ONLY_PAUSED`、`LOST`。同 ownerKey 复用沙箱；空闲时优先 pause，不直接 kill。

绑定是粘性的：只有 owner 完全没有绑定记录、且处于首次 `CREATING` 时，`acquire` 才允许创建第一个沙箱。只要数据库里已有 `sandbox_id`，`acquire` 只能 connect/resume，任何失败都不得进入 `create()`。

**`paused` 不等于 `LOST`。** E2B 的 `on_timeout: pause` 会把沙箱保留为 paused；`SandboxNotRunningException` 的文案可能同时包含 “not found / killed / timeout”，不能按字符串判定。疑似 gone 时必须先用 `Sandbox.get_info(sandbox_id)` 读取权威状态：

- `state=paused|running`：沙箱仍存在，清掉进程内 stale handle，允许下一次 connect/resume；
- 明确 `SandboxNotFoundException` 或 HTTP 404：才标记 `LOST`，保留原 `sandbox_id`，删除该沙箱的 session contexts，递增 generation，并抛 `SandboxBindingLostError`（410）；
- 网络错误、超时、鉴权失败或探测本身失败：抛 `SandboxBindingUnavailableError`（503），绑定原样保留；
- 执行过程中沙箱被暂停：返回可重试的 503，不标记 `LOST`，下一次 `acquire` 恢复同一 ID。

readiness（desktop Chromium / Jupyter）第一次因暂停失败时，只允许对同一个 `sandbox_id` 重新 connect 并重试一次；第二次仍失败时返回 410 或 503，仍然不得创建替代沙箱。显式恢复必须走独立的人工/运维流程，见 `docs/guides/runbooks/e2b-sandbox-binding-recovery.md`。

每次 `acquire` 都会在 connect/create 之前计算并传入有效 TTL：

```text
effective_timeout = max(300, exec_timeout + 120, timeout_floor, E2B_TIMEOUT_SEC)
```

续租必须在 desktop/Jupyter readiness 之前执行。短命令不能缩短已提升的 timeout floor；续期失败按上面的 missing/unavailable 分类处理，不能把 TTL 到期留给下一次请求才发现。`release` 递减 in-flight，只有归零后才根据 hold/debounce 决定 full pause。

`/tmp` 是 tmpfs，不是持久契约。filesystem-only pause、resume 或换沙箱后都可能丢失；需要跨调用、跨暂停保留的中间文件必须写入 `/home/user/workspace` 下的会话目录。代码和错误提示不得把 `/tmp` 描述成可恢复位置。

`context_gate` 按 `(owner, sessionId)` 串行化同一会话的 code_execution；`enter_session` / `leave_session` 维护 in-flight 计数，收尾期间的新调用等待。`SessionBusyError` 的错误码是 `SANDBOX_SESSION_BUSY`。另有 owner 级 inflight（会话调用 + shell 活动）：同 owner 多会话共享 Home，删除同步只允许最后一家 settle 真删，`on_owner_last` 回调在 owner settle 锁内执行，新活动在收尾期间等待。

`e2b_session_context` 以 `(owner_key, session_id)` 为主键绑定 sandbox 与 context。reaper 周期扫描 idle，startup scan 延迟执行进程重启恢复。

登录用户走共享 Home 增量同步（阶段 4）：本地 Home 是真相源，远端根固定 `<E2B_WORKDIR>/home`，watcher 状态在同步根外 `<E2B_WORKDIR>/.cute-home-sync/`；执行前按 `home_change` 水位线 push、执行后按 watcher journal pull，overflow/journal 缺失转 stat-first 对账，基线重建禁删一轮。visitor/无 Home 身份过渡回退旧会话镜像：同步状态存 workspace 内 e2b-sync sidecar 版本 2，远端 sessions 目录是执行镜像，普通文件和 output 双向同步、input 只上传、skills 专用流程；状态缺失或损坏时不推导删除。旧链路阶段 6 删除。

文件传输必须流式化，不能把整文件读入内存：

- **上传分类**：大小不超过 `E2B_FILE_UPLOAD_MAX_BYTES`（默认 512 KiB，最小 64 KiB）的文件继续按体积聚合成批走 `files.write_files`；超过阈值的文件单独成批，使用可重复迭代的 `FileChunkStream` 按 `E2B_FILE_UPLOAD_CHUNK_BYTES`（默认 64 KiB，范围 16 KiB–4 MiB）分块交给 E2B SDK 的 octet-stream 流式上传。重试时重新打开本地文件，不能复用已耗尽的生成器。
- **下载落盘**：统一使用 `files.read(remote_path, format="stream", request_timeout=...)` 逐块读取，在目标目录创建临时文件边写边统计字节数和增量 SHA-256；没有流式 API 时明确失败，不退回 `format="bytes"` 或 `BytesIO` 汇总。
- **校验与原子替换**：有 `expected_size` 时必须校验实际字节数，有 `expected_hash` 时必须校验 SHA-256；校验通过后 `os.replace` 原子替换目标文件，失败或中途异常删除临时文件且保留旧文件。Windows 目标被占用时按既有退避重试。
- **统一调用点**：`apply_remote_changes`、`_recover_remote_changes`、Home pull 下载、skill 下载和 manifest 缺失时的远端/本地比较都走流式下载或流式摘要，不再整文件读取；skill 下载同时校验远端 `size` 与 `sha256`。

上传完成后必须重新快照远端，确认本次上传的普通业务文件确实可见；如果上传接口成功但快照仍为空，同步必须以 `WORKSPACE_SYNC_FAILED` 失败关闭，不能保存“本地有 baseline、远端为空”的完整状态。远端快照从多个受管理文件突然整体变空时，无法区分合法删光与挂载/沙箱故障：第一次只降级为 `partial` + `pendingRetry`（本地保留、baseline 不动、pending 落盘，提示再跑一条命令确认），连续第二次空快照（下一次命令的 reconcile 或再次 apply）才确认删光并回删本地，中途远端恢复非空则取消待确认删除；不得再以 `WORKSPACE_SYNC_FAILED` 失败关闭整树空快照，否则合法删光无逃生通道。单文件的正常远端删除仍按原语义执行。verifier 侧只接受 workspace 内 e2b-sync.json 清单登记过的文件作为删除证明，清单缺失、损坏或未覆盖的文件必须保留 baseline，并记录到 `baseline-deletion-guard.txt`。

`workspaceSync.uploaded` 必须汇总同一次调用中 reconcile 与 apply 两个阶段的上传结果，并按路径去重。首次 baseline 上传即使 apply 阶段没有新增文件，也不能显示 `uploaded=[]`。

## 默认值与不变量

- 同 owner 只复用一个沙箱；不同 session 通过 context 绑定隔离。
- 已绑定沙箱只允许 connect/resume，不允许静默创建替代沙箱。
- paused 是 E2B 的正常生命周期状态，不等于 LOST。
- 只有明确 404 / `SandboxNotFoundException` 才能进入 LOST。
- 首次绑定创建与失联恢复必须是两个不同操作；普通 `acquire` 不得承担“恢复”职责。
- `LOST` 行保留原 `sandbox_id`，便于定位 E2B 侧回收原因；只有显式重置才能清空绑定。
- 每次 acquire 都要在 readiness 之前续期 TTL，且只能延长不能缩短；生命周期下限 300 秒。
- readiness 失败只允许同一 `sandbox_id` 重连一次，禁止 create。
- `/tmp` 不保证跨 pause/resume；持久中间文件必须写 `/home/user/workspace`。
- 同会话同一时刻只允许一个命令执行。
- 沙箱暂停/压缩期间恢复必须重新连接并校验 generation。
- workspace 删除同步默认开启，可用 `E2B_WORKSPACE_DELETE_SYNC_ENABLED` 关闭。
- hash 复核默认关闭，可用 `E2B_SYNC_HASH_ON_MISMATCH` 开启。
- 单文件同步大小上限由 `E2B_SYNC_MAX_FILE_BYTES` 控制，默认 400 MiB；超过上限的本地文件拒绝上传，远端文件只记录 warning 并跳过下载。
- 大文件上传不与其他文件混批，重试必须能重新打开流；上传完成后仍以远端快照确认文件真实存在。
- 下载校验失败或流中途异常时，目标文件保持旧内容，临时文件必须清理。
- 同步状态损坏时只报 warning，不做删除推断。
- 上传后的 baseline 必须在远端快照可见；不可见时同步失败关闭，不写入不完整 baseline。
- `workspaceSync.uploaded` 必须覆盖 reconcile 与 apply 两阶段，不能只显示后一次增量。
- 无同步清单证明的缺失文件不能被解释为 agent 删除。
- 冲突码包括 `WORKSPACE_DELETE_CONFLICT`、`WORKSPACE_WRITE_CONFLICT` 与 `WORKSPACE_SYNC_FAILED`。

## 修改检查清单

- 是否改变状态机或暂停策略？
- 是否把 paused/网络错误误判成 LOST？
- 是否在已有绑定时引入新的 create 路径？
- 是否在 readiness 之前续租 timeout？
- 是否把 `/tmp` 当作持久文件契约？
- 是否改变 `(owner, sessionId)` 锁粒度？
- 是否让不同 session 共用 context 绑定？
- 是否改变同步状态版本或删除推断规则？
- 是否同步 workspace mirror 与 shell session 测试？
