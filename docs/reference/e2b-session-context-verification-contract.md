---
title: E2B 会话上下文隔离验证契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: real E2B verification scripts for session context isolation
source_zread:
supersedes:
superseded_by:
---

# E2B 会话上下文隔离验证契约

## 它解决什么问题

E2B 用户沙箱生命周期文档覆盖了 manager、context gate 与 workspace mirror，但没有登记真实沙箱验证脚本。本文记录两个可重复执行的验收入口：底层 code context 隔离，以及走完整 Executor + Manager 的端到端会话隔离。

## 适用范围

- `verify_e2b_session_context.py`：直接创建临时 E2B 沙箱验证 context 行为。
- `verify_e2b_session_context_e2e.py`：通过 `UserSandboxManager` 与 `E2BPythonSandboxExecutor` 验证主流程隔离。
- `test_e2b_session_sync_security.py`：工作区同步路径安全测试。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `cute-tool/scripts/verify_e2b_session_context.py`
  - `cute-tool/scripts/verify_e2b_session_context_e2e.py`
  - `cute-tool/tests/test_e2b_session_sync_security.py`
- 保护测试：
  - `cute-tool/tests/test_e2b_session_sync_security.py`

## 底层 context 验证

脚本从 `cute-tool/.env` 读取环境，要求 E2B API key；创建临时沙箱，结束时 kill。

验证项：

1. 两个 `create_code_context(cwd=...)` 的 context id 不同。
2. 每个 context 的 `os.getcwd()` 固定到自己的会话目录。
3. 两个目录各有同名 `probe_mod.py`，分别写入 `VALUE='A'` 与 `VALUE='B'`，各自 import 得到 A / B，证明同名模块互不污染。
4. `pause(keep_memory=True)` 后 reconnect，context 变量 `marker` 仍可用。
5. 超时后 `restart_code_context` 可恢复执行，但变量丢失。
6. 超时后 `remove_code_context` + 新建 context 也能恢复。
7. `list_code_contexts` 能看到当前 context；`remove_code_context` 后不再出现。

任一项失败时脚本返回非零退出码，并打印完整 PASS / FAIL 汇总。

## 端到端验证

`verify_e2b_session_context_e2e.py` 使用同一个 owner、两个 session（`e2e-a` / `e2e-b`），每个 session 有独立 workspace：

- 各自写同名 `probe_mod.py` 并 reload，A 输出 `VALUE=A`，B 输出 `VALUE=B`。
- 再次执行 A 仍输出 `VALUE=A`，证明不是偶然缓存。
- `oldest_session_contexts(owner, 10)` 返回两条 session → context 映射，证明主流程为两个会话维护独立 context。

脚本结束时释放 lease、关闭 manager 并 kill 沙箱。

## 工作区同步安全测试

`test_e2b_session_sync_security.py` 锁定三类路径逃逸：`../` 相对路径、绝对路径、反斜杠路径都不能把远端文件下载到 workspace 之外；恶意 `session_id`（如 `../escape`）在远端 mkdir 之前被拒绝。

## 关键不变量

- 会话 context 必须按 session 隔离，而不是按 owner 共用一个 Python 命名空间。
- 同名模块在两个会话中必须得到各自目录里的版本。
- 恢复手段只有两类：保留内存的 reconnect，或会丢变量的 restart / recreate。
- 工作区同步不能通过任何路径写法逃出本地 workspace。

## 修改检查清单

- 是否改变 context 创建 cwd 或缓存模块的方式？
- 是否改变 pause / reconnect / restart / remove 的预期？
- 是否改变 manager 的 owner → session → context 映射？
- 是否改变工作区同步的路径校验？
- 是否同步两个验证脚本和测试？

## 相关文档

- `docs/reference/e2b-user-sandbox-lifecycle-contract.md`
- `docs/reference/e2b-skill-sync-contract.md`
- `docs/reference/skill-script-runtime-contract.md`
