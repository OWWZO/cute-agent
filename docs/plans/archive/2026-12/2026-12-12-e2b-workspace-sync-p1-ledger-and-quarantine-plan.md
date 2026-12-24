---
title: E2B Workspace Sync P1：逐文件记账、Partial 账本与失败隔离
type: plan
status: active
owner: wwz
created: 2026-12-12
last_reviewed: 2026-12-12
scope: cute-tool E2B workspace mirror、sync manifest、bash/code_execution 结果语义
supersedes:
superseded_by:
---

# E2B Workspace Sync P1：逐文件记账、Partial 账本与失败隔离

> 2026-12-22 quarantine 坏文件退避已实现并合并 master（d9cdda22c）；逐文件记账持久化经王确认砍掉。归档。

> 2026-12-13 补充：本计划仍未实现。本次 Windows `os.replace` 冲突事故的
> 止血部分（替换重试、提交段细粒度锁、失败降级为 warning + 下一轮重试）
> 已拆到 `2026-12-13-e2b-workspace-sync-resilience-plan.md` 先行落地；
> 本计划的逐文件 manifest 持久化与 quarantine 退避保持独立，待止血验证后再做。

## 1. 结论

本轮只做 P1，不把 P0 的流式下载和代理配置混进来。

P1 要解决的不是“14MB 文件为什么慢”，而是它暴露出的三个一致性问题：

1. **文件已经落盘，但账本没记**：`_write_local_atomic()` 先写文件，
   `save_manifest()` 在整轮最后才写；中间任何冲突、异常或外层超时都会让文件
   留在磁盘上、账本却没有它。
2. **一个文件失败，整轮同步回滚**：`apply_remote_changes()` 在
   `e2b_session_sync.py:986` 遇到 conflict 直接 return，已成功下载的文件也不会
   进入 baseline。
3. **失败路径反复重试**：下一次 reconcile 看到“磁盘有、账本没有”的同一路径，
   又会重新下载/哈希校验；在 14MB zip 的场景里每次卡 120 秒，最终把后续
   bash 的 120 秒 wall budget 也拖爆。

P1 完成后，即使大文件第一次仍然超时，也不会再出现“文件在、账本没记、每次工具
调用都重试 120 秒”的会话级污染。真正让大文件稳定下载成功，仍需要独立的 P0
（流式下载 + idle timeout + 代理边界）。

## 2. 现场与证据

现场会话：`session-1797087492584-8049`。

- `apply_remote_changes` 耗时 `121688ms`，随后在
  `编译原理及实践教程_第8章_实验模板.zip` 上报 `WORKSPACE_SYNC_FAILED`。
- 下一次 `reconcile` 耗时 `120937ms`，报
  `workspace recovery found conflicting local and remote changes`。
- 再下一次 bash `reconcile` 耗时 `121406ms`，同样卡在 zip；后续 bash 直接
  撞到 120 秒 wall budget 返回 504。
- 本机已有完整 zip：
  `cute-tool/skilloutput/session-1797087492584-8049/编译原理及实践教程_第8章_实验模板.zip`，
  大小 `13.9MB`，29 个条目，`zipfile.testzip()` 通过。
- `.cute/e2b-sync.json` 的 `local` 和 `remote` 都没有这个 zip。

结论：命令执行成功，文件也完整；失败的是“同步事务收口 + 记账”，不是 zip 内容。

## 3. 根因

### 3.1 文件写盘与 manifest 提交不是原子的

- `_write_local_atomic()` 在 `e2b_session_sync.py:637` 完成文件落盘。
- `save_manifest()` 在 `e2b_session_sync.py:1006` 才统一提交账本。
- `apply_remote_changes()` 在 `:986` 只要看到 `result.conflicts` 就 return，
  不会执行后面的 `save_manifest()`。
- `_recover_remote_changes()` 在 `:1124` 遇到冲突直接抛
  `WorkspaceSyncError`，也不会执行 `state.remote = dict(remote)` 和保存。

因此“文件已经下载成功”与“账本已经记录”可以分离：文件在，账本不在。

### 3.2 下一次 reconcile 把同一文件当成新变更

账本没有该路径时：

1. `remote_before` 里仍有 zip；
2. `state.remote` 里没有 zip；
3. `_recover_remote_changes()` 把它当成远端新增文件；
4. 为了判断本地文件是否与远端一致，又调用 `_read_remote_file()` 重新下载；
5. 再次超时，再次产生 conflict。

这就是“每次工具调用都卡 120 秒”的循环。

### 3.3 结果语义过粗

当前 `WorkspaceSyncError` 会被 bash/code_execution 当成整次执行失败：

- 命令已经 `exit_code=0`；
- 产物已经生成；
- 只是后置同步失败；
- 最终却返回 `ok=false`，用户看不到“命令成功、同步待处理”的区别。

## 4. P1 范围

### 4.1 本轮要做

- 每个文件下载成功后立即更新内存 state，并提交 manifest。
- 冲突时保存 partial manifest，不再回滚已成功文件。
- partial 轮次禁用删除推断，避免把“未同步”误判成“用户删除”。
- 下载失败路径进入 quarantine，带退避时间，避免每次工具调用重试。
- 区分“执行前 reconcile 失败”和“执行后 apply 失败”的结果语义。
- 补单元测试、集成测试和文档。

### 4.2 本轮不做

- 不把 `files.read(format="bytes")` 改成流式读取；这是 P0。
- 不调整 E2B 客户端代理/`NO_PROXY`；这是 P0。
- 不把大产物迁移到独立 artifact 通道；这是 P2。
- 不重写删除同步算法，只在 partial 轮次关闭删除推断。

## 5. 设计

### 5.1 Manifest schema

`SyncState` 增加两个向后兼容字段：

```python
partial: bool = False
failed: Dict[str, FailedSyncEntry] = field(default_factory=dict)
```

`FailedSyncEntry` 字段：

```python
attempts: int
next_retry_at_ms: int
code: str
message: str
remote_size: int
remote_mtime_ns: int
```

`.cute/e2b-sync.json` 新增：

```json
{
  "partial": true,
  "failed": {
    "path/to/file.zip": {
      "attempts": 1,
      "nextRetryAtMs": 1797087600000,
      "code": "WORKSPACE_SYNC_FAILED",
      "message": "request timed out",
      "remoteSize": 14529342,
      "remoteMtimeNs": 1797087492000000000
    }
  }
}
```

版本仍保持 `SYNC_STATE_VERSION=2`。`load_sync_state()` 对缺失字段使用默认值；
旧 manifest 可以直接加载，旧读者会忽略新字段。

### 5.2 逐文件提交

新增内部 helper：

```python
def _commit_download(
    self,
    state: SyncState,
    rel: str,
    local_path: Path,
    remote_signature: Tuple[int, int],
    result: SyncResult,
) -> None:
    fingerprint = _file_fingerprint(local_path, include_hash=True)
    state.local[rel] = fingerprint
    state.remote[rel] = remote_signature
    state.failed.pop(rel, None)
    result.downloaded.append(rel)
    save_manifest(self.workspace, state)
```

调用点：

- `_recover_remote_changes()` 的新增文件下载；
- `_recover_remote_changes()` 的恢复下载；
- `apply_remote_changes()` 的执行后新增/修改文件下载；
- `_remote_matches_local()` 如果确认远端与本地一致，也要把该路径记入 baseline，
  避免下一次继续重新下载。

注意：`reconcile()` 当前在 `_recover_remote_changes()` 之后才设置
`state.version/workspaceScopeId/ownerKey/sandboxId/generation`。实现时要先把这些
元数据 stamp 到 state，再允许逐文件提交，否则中途保存的 manifest 会缺少归属信息。

### 5.3 Partial 账本

`reconcile()`：

1. `_recover_remote_changes()` 不再因冲突直接抛异常，而是把冲突写入 `result`。
2. 如果 `result.conflicts`：
   - `state.partial = True`；
   - `result.deletion_sync_enabled = False`；
   - 保存 manifest；
   - 返回 result；调用方看到冲突后拒绝启动命令。
3. 如果无冲突：`state.partial = False`，正常保存。

`apply_remote_changes()`：

1. 成功下载的文件已经通过 `_commit_download()` 入账。
2. 如果 `result.conflicts`：
   - `state.partial = True`；
   - 关闭本轮删除推断；
   - 保存 manifest 后再返回 result。
3. 不再在 `:986` 直接 return 而不保存。

Partial 轮次的硬约束：

- 不做 `deleted_local` 推断；
- 不做 `deleted_remote` 推断；
- 不把“缺失路径”当成用户删除；
- `workspace_sync.status` 必须是 `partial` 或 `conflict`，不能是 `ok`。

### 5.4 失败隔离 / quarantine

下载失败时：

1. `attempts += 1`；
2. `next_retry_at_ms = now + backoff(attempts)`；
3. 记录 `code/message/remoteSize/remoteMtimeNs`；
4. 写入 `state.failed[rel]`；
5. 保存 manifest；
6. `result.warnings` 增加一条可见提示，不把整轮直接判成不可恢复。

退避建议：

```text
attempt 1 -> 60s
attempt 2 -> 300s
attempt 3 -> 900s
attempt 4+ -> 3600s
```

下一次 reconcile：

- `now < nextRetryAtMs`：跳过该路径，写 warning；
- `now >= nextRetryAtMs`：移除 quarantine 并重试；
- 远端 `size/mtime` 发生变化：视为新内容，立即重试并重置 attempts；
- 下载成功：从 `failed` 移除。

提供一次性强制重试开关：

```text
E2B_SYNC_FORCE_RETRY=1
```

用于用户明确要求“现在就再同步一次”时绕过 cooldown。

### 5.5 结果语义

分两种失败位置：

| 阶段 | 命令是否执行 | 结果 |
|---|---|---|
| 执行前 reconcile 冲突 | 否 | `ok=false`，`WORKSPACE_SYNC_FAILED`，命令不启动 |
| 执行后 apply 冲突 | 是 | 命令结果保留，`workspace_sync.status=partial`，`ok=true` 或显式 `partial` |
| quarantine 跳过 | 是 | 命令正常执行，`workspace_sync.status=partial`，提示稍后重试 |

`workspace_sync` payload 增加：

```json
{
  "status": "partial",
  "partial": true,
  "quarantined": ["path/to/file.zip"],
  "retryAfterMs": 60000,
  "errorCode": "WORKSPACE_SYNC_FAILED",
  "conflicts": []
}
```

执行后 apply 失败时，必须保留：

- `stdout` / `stderr`；
- `exit_code`；
- 已落盘产物；
- 原始命令耗时。

前端工具卡展示“命令成功，但有文件待同步”的 warning，而不是整张卡失败。

## 6. 代码改动清单

| 文件 | 改动 |
|---|---|
| `cute-tool/cute_tool/tool/e2b_session_sync.py` | `SyncState` 增加 `partial/failed`；加载/保存兼容；新增 `_commit_download()`；`reconcile`/`apply_remote_changes` 冲突时保存 partial；quarantine 退避；`to_workspace_sync()` 增加 partial/quarantined/retryAfterMs |
| `cute-tool/cute_tool/tool/bash_sandbox.py` | 执行前 reconcile 失败仍 `ok=false`；执行后 apply 失败改为 partial，保留 stdout/stderr/产物 |
| `cute-tool/cute_tool/tool/e2b_sandbox_backend.py` | `code_execution` 同上；`PythonSandboxExecutionResult.workspace_sync` 携带 partial |
| `cute-tool/cute_tool/tool/user_sandbox_manager.py` | settle 阶段 partial 只记 warning，不升级为整会话失败 |
| `cute-tool/tests/test_workspace_mirror.py` | 逐文件提交、partial、quarantine、删除推断测试 |
| `cute-tool/tests/test_bash_sandbox.py` | 执行后同步失败返回 partial 的测试 |
| `cute-tool/tests/test_e2b_sandbox_backend.py`（如存在） | code_execution partial 结果测试 |

## 7. 测试计划

### 7.1 单元测试

1. `test_successful_download_is_committed_before_later_conflict`
   - 两个远端新文件，第一个下载成功，第二个失败；
   - 断言第一个已进入 `local/remote`，第二次 reconcile 不会再次下载它。
2. `test_partial_manifest_disables_deletion_sync`
   - 本轮有 conflict；
   - 断言 `partial=true`、`deletion_sync_enabled=false`、没有 `deleted_local/deleted_remote`。
3. `test_failed_download_is_quarantined`
   - 下载失败；
   - 断言 `failed[rel].nextRetryAtMs` 已写入；
   - 下一次 reconcile 在 cooldown 内直接跳过，不调用 `files.read`。
4. `test_quarantine_expires_and_retries`
   - 把 `nextRetryAtMs` 调到过去；
   - 断言会重新尝试。
5. `test_remote_signature_change_resets_quarantine`
   - 远端 size/mtime 变化后立即重试。
6. `test_partial_manifest_is_backward_compatible`
   - 读取旧 manifest（无 `partial/failed`）不报错。

### 7.2 集成测试

1. `test_bash_command_success_with_post_sync_conflict_returns_partial`
   - mock 命令 `exit_code=0`；
   - `apply_remote_changes` 抛 conflict；
   - 断言返回 `ok=true`/partial，stdout 保留，`workspace_sync.status=partial`。
2. `test_reconcile_conflict_does_not_start_execution`
   - 执行前 reconcile 冲突；
   - 断言命令没有被调用，返回 `ok=false`。
3. `test_code_execution_partial_sync_keeps_result`
   - code_execution 执行成功但后置同步冲突；
   - 断言结果和 `workspace_sync` 同时返回。

### 7.3 回归命令

```powershell
cd cute-tool
.\.venv\Scripts\python.exe -m pytest tests/test_workspace_mirror.py tests/test_bash_sandbox.py -q
```

如果 `test_e2b_sandbox_backend.py` 存在，一并加入。

## 8. 验收标准

1. 一个文件下载成功、另一个文件冲突时，成功文件必须在 manifest 中，下一次
   reconcile 不再重新下载它。
2. partial 轮次不能产生任何本地/远端删除推断。
3. 失败路径在 cooldown 内只提示、不重试；cooldown 到期后自动重试。
4. 命令 `exit_code=0` 但后置同步冲突时，返回 partial 而不是整条命令失败；
   stdout/stderr/产物保留。
5. 执行前 reconcile 冲突仍然拒绝启动命令。
6. 旧 manifest 可直接读取，不需要迁移。
7. 现有 workspace mirror / bash sandbox 测试全部通过。

## 9. 实施顺序

1. `SyncState` schema + `load_sync_state`/`save_manifest` 兼容字段。
2. `_commit_download()` + reconcile 元数据提前 stamp。
3. `reconcile()` / `apply_remote_changes()` partial 保存与删除推断关闭。
4. quarantine 退避、跳过、过期重试、强制重试开关。
5. bash/code_execution 结果语义改为 partial。
6. 单元/集成测试。
7. 文档同步。
8. 用当前 `session-1797087492584-8049` 做一次真实回归。

## 10. 当前会话的临时恢复

本机 zip 已完整可用，不需要重跑任务。

P1 上线后：

1. 下一次 reconcile 可能仍会尝试一次 zip；失败后进入 quarantine；
2. 后续工具调用不会再每次卡 120 秒；
3. 工具结果会显示“命令成功，zip 待同步”，本机文件仍可用；
4. 等 P0 流式下载上线后，下一次重试会把 zip 正常入账。

如果希望立刻把当前 zip 入账，可另写一次性修复脚本：

- 读取本地 zip 指纹；
- 连接当前 sandbox 读取远端 `size/mtime`；
- 写入 `.cute/e2b-sync.json` 的 `local/remote`；
- 清理 `failed` 中对应路径。

该脚本只用于修复现场，不作为长期兼容路径。

## 11. 风险与回滚

| 风险 | 缓解 |
|---|---|
| partial manifest 让缺失文件看起来像已同步 | `partial=true` + warning；partial 轮次禁用删除推断；前端展示待同步状态 |
| quarantine 让用户以为文件丢了 | 明确显示 `quarantined` 和 `retryAfterMs`；提供 `E2B_SYNC_FORCE_RETRY=1` |
| 后置同步失败返回 partial 被误解为完全成功 | `workspace_sync.status=partial` 必须出现在工具结果和前端告警里 |
| 每文件保存 manifest 造成写放大 | 先按“每个成功下载保存一次”实现；如果大 workspace 出现明显开销，再按 1MB 阈值批量 |
| 旧 manifest 不兼容 | 新字段全部可选；加载缺失字段使用默认值；保持 version=2 |

回滚方式：

- 保留旧 manifest 读取路径；
- 若 partial 逻辑出现回归，可通过 `E2B_SYNC_PARTIAL_ENABLED=false` 临时关闭
  partial 保存和 quarantine，恢复旧行为；
- 不修改数据库，不涉及 Java 后端。

## 12. 文档同步

- `docs/reference/cute-tool-runtime-contracts.md`：补充 workspace 同步事务、
  partial、quarantine 和结果语义。
- `docs/reference/cute-tool-sandbox-error-taxonomy.md`：补充
  `WORKSPACE_SYNC_FAILED` 与 `workspace_sync.status=partial` 的区别。
- `docs/guides/runbooks/e2b-sandbox-binding-recovery.md`：补充“文件已落盘但未入账”
  的排查与恢复步骤。
- `docs/reference/test-suite-map.md`：登记新增测试。
- `docs/README.md`：登记本计划。

## 13. 与 P0 / P2 的边界

- **P0（另立计划）**：流式下载、idle timeout、`request_timeout`、E2B 客户端代理
  边界。P0 决定 14MB 文件能否一次下载成功。
- **P1（本计划）**：即使下载失败，也不能污染账本、不能反复卡 120 秒、不能把
  已成功文件回滚、不能把命令成功误报成失败。
- **P2（另立计划）**：大产物走独立 artifact 通道，不再经过 workspace 全量镜像。
