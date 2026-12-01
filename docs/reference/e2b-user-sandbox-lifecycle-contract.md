---
title: E2B 用户级沙箱生命周期与会话隔离契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: user sandbox acquire/release/pause/reaper + session workspace sync
source_zread:
supersedes:
superseded_by:
---

# E2B 用户级沙箱生命周期与会话隔离契约

## 它解决什么问题

说明 cute-tool 怎样按 owner 复用 E2B 沙箱、何时 pause/resume、怎样防止同会话并发抢跑，以及本地 workspace 与远端 sessions 目录怎样双向同步。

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
- 保护测试：
  - `cute-tool/tests/test_workspace_mirror.py`
  - `cute-tool/tests/test_bash_sandbox.py`

## 字段 / 契约来源

沙箱状态包括 `MISSING`、`CREATING`、`RUNNING`、`FULL_PAUSING`、`FULL_PAUSED`、`COMPACTING`、`FS_ONLY_PAUSED`。同 ownerKey 复用沙箱；空闲时优先 pause，不直接 kill。

`acquire` 会取消 pending debounce、连接可恢复的 paused/running sandbox；连接失败且沙箱已消失时删除 session contexts、递增 generation。`release` 递减 in-flight，只有归零后才根据 hold/debounce 决定 full pause。

`context_gate` 按 `(owner, sessionId)` 串行化同一会话的 code_execution；`enter_session` / `leave_session` 维护 in-flight 计数，收尾期间的新调用等待。`SessionBusyError` 的错误码是 `SANDBOX_SESSION_BUSY`。

`e2b_session_context` 以 `(owner_key, session_id)` 为主键绑定 sandbox 与 context。reaper 周期扫描 idle，startup scan 延迟执行进程重启恢复。

同步状态存到 workspace 内的 e2b-sync sidecar，版本 2。本地 workspace 是用户可见真相源，远端 sessions 目录是执行镜像。普通文件和 output 目录双向同步，input 目录只上传，skills 目录由 bash 专用流程处理。指纹使用 size + mtime，必要时可用 hash 复核；状态缺失或损坏时不推导删除。

上传完成后必须重新快照远端，确认本次上传的普通业务文件确实可见；如果上传接口成功但快照仍为空，同步必须以 `WORKSPACE_SYNC_FAILED` 失败关闭，不能保存“本地有 baseline、远端为空”的完整状态。远端快照从多个受管理文件突然整体变空时，视为挂载或沙箱故障信号，不得据此回删整个本地 baseline；单文件的正常远端删除仍按原语义执行。verifier 侧只接受 workspace 内 e2b-sync.json 清单登记过的文件作为删除证明，清单缺失、损坏或未覆盖的文件必须保留 baseline，并记录到 `baseline-deletion-guard.txt`。

## 默认值与不变量

- 同 owner 只复用一个沙箱；不同 session 通过 context 绑定隔离。
- 同会话同一时刻只允许一个命令执行。
- 沙箱暂停/压缩期间恢复必须重新连接并校验 generation。
- workspace 删除同步默认开启，可用 `E2B_WORKSPACE_DELETE_SYNC_ENABLED` 关闭。
- hash 复核默认关闭，可用 `E2B_SYNC_HASH_ON_MISMATCH` 开启。
- 同步状态损坏时只报 warning，不做删除推断。
- 上传后的 baseline 必须在远端快照可见；不可见时同步失败关闭，不写入不完整 baseline。
- 无同步清单证明的缺失文件不能被解释为 agent 删除。
- 冲突码包括 `WORKSPACE_DELETE_CONFLICT`、`WORKSPACE_WRITE_CONFLICT` 与 `WORKSPACE_SYNC_FAILED`。

## 修改检查清单

- 是否改变状态机或暂停策略？
- 是否改变 `(owner, sessionId)` 锁粒度？
- 是否让不同 session 共用 context 绑定？
- 是否改变同步状态版本或删除推断规则？
- 是否同步 workspace mirror 与 bash sandbox 测试？
