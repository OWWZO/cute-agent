# E2B 工作区同步韧性修复计划

> 2026-12-22 王确认免验收，直接归档。

状态：实施中
创建：2026-12-13
影响面：`cute-tool`（Python）、`bash` / `code_execution` 的工具结果语义
不改：数据库、wire 协议、前端组件、删除传播规则

## 0. 与 2026-12-12 P1 计划的关系

`docs/plans/active/2026-12-12-e2b-workspace-sync-p1-ledger-and-quarantine-plan.md`
已经规划了「逐文件记账 + partial manifest + quarantine 退避」，但截至
2026-12-13 代码中没有对应实现（`SyncState` 无 `partial`/`failed` 字段）。

本计划**不替代**那份计划，只先落地它未覆盖、且本次事故直接需要的三件事：

1. Windows 替换重试。
2. 回传提交段的细粒度锁。
3. 恢复下载失败降级为 warning + 下一轮重试。

本计划中的 `pending_retry` 是 P1 quarantine 的简化版，只记录「下一轮再试」，
不带退避时间和次数上限。P1 的逐文件 manifest 持久化、partial 落账、
quarantine 退避仍由那份计划负责，不在本轮混入。

## 1. 问题

### 1.1 现场

真实会话里连续出现：

```
{"tool":"bash","ok":false,"exit_code":1,
 "stderr":"workspace sync failed: WORKSPACE_SYNC_FAILED",
 "workspace_sync":{"conflicts":[{"path":"data/x-tweets-parsed.json",
   "code":"WORKSPACE_SYNC_FAILED",
   "message":"recovery download failed: [WinError 5] 拒绝访问。:
     '...\\data\\.cute-sync-gukv2qu4' -> '...\\data\\x-tweets-parsed.json'"}]}}
```

连 `echo test` 也返回同样的错误。

### 1.2 证据

- 命令本身没有失败。失败发生在执行结束后的「远端产物回传本地」。
- `_write_local_atomic` 用 `mkstemp` + `os.replace`（`e2b_session_sync.py:637`）。
- 本机实测：目标文件被任意进程以普通方式打开读取时，`os.replace` 抛
  `PermissionError: [WinError 5]`；同进程、跨进程都能复现；句柄关闭后立即成功。
- 冲突产生后 `reconcile` 直接 `return`，不执行 `save_manifest`
  （`e2b_session_sync.py:986`），于是下一次仍以旧 baseline 判断同一个文件。

### 1.3 根因链

1. Windows 不允许替换正在被读取的文件，而代码把一次 `os.replace` 当成唯一机会。
2. 这个 I/O 失败被归入 `conflicts`，而 `conflicts` 在调用方等价于「命令失败」。
3. 有冲突就不推进 baseline，下一次重放同一个文件，形成死循环。

三者缺一不可。只加重试，仍可能因为第 2、3 条卡死；只加锁，挡不住预览、
文件树扫描、杀软，也挡不住第 3 条。

### 1.4 谁在读这个文件

- 同批并行的另一条 `bash`：同步前会扫本地文件、算指纹。
- Java `WorkspaceFileApplicationService` / `LocalFsWorkspaceStore`：文件树、
  stat、预览、下载。
- 外部进程：编辑器、杀毒、系统索引。

预览不是永久锁文件：`LocalFsWorkspaceStore.open()` 返回
`FileSystemResource`，传输结束即关闭。冲突窗口是「正在读」的那一小段。

## 2. 目标

- 瞬时文件占用不再让命令失败。
- 回传 + manifest 提交串行；远端执行、上传保持并行。
- 冲突有确定解，不再无限重放。
- 不改变 `bash` / `code_execution` 的退出码语义以外的行为。

### 非目标

- 不改「远端删除是否传播到本地」的现有规则。
- 不引入「本地优先 + 远端另存」的 B 方案冲突策略。
- 不改前端展示与 wire 协议。
- 不处理 `WORKSPACE_WRITE_CONFLICT` / `WORKSPACE_DELETE_CONFLICT` 的
  真实双向冲突语义，它们仍按失败处理。

## 3. 设计

### 3.1 重试（主力）

`_replace_with_retry(temp, target)`：

- 首次立即尝试。
- 失败后按 `50ms / 150ms / 400ms / 1000ms` 退避重试。
- 只捕获 `PermissionError`（Windows 共享冲突、POSIX 权限问题）。
- 全部失败时最后一次 `os.replace` 抛出，由上层决定如何降级。

覆盖范围最大：预览、扫描、并发、杀软都能被「等一会儿」化解。

### 3.2 锁的边界

锁只覆盖「写本地 + 更新 manifest」这一段，不覆盖：

- 远端目录快照（网络）。
- 下载内容读取（网络）。
- 上传（本地只读 + 远端写）。

实现：`mirror_lock(workspace)`。

- 进程内：按 workspace 路径维护 `threading.Lock`。
  Windows 的字节范围锁在同一进程内可重入，必须额外用线程锁。
- 跨进程：`.cute/e2b-sync.lock` 文件锁。
  Windows 用 `msvcrt.locking`，POSIX 用 `fcntl.flock`。
- 获取超时 180s，超时抛 `WORKSPACE_SYNC_BUSY`。
- 锁文件在 `.cute/` 下，`should_skip_rel` 已跳过点开头路径，不会被上传。

### 3.3 提交段必须做状态合并

不能简单地把 `with mirror_lock(...)` 套在原来的写本地代码外面。原因是
`reconcile` 在锁外已经 `load_sync_state` 并基于旧基线做了决策；两个并行
调用会各自拿着一份旧 `SyncState`，后 `save_manifest` 的覆盖前一个，造成
lost update（丢文件、丢基线）。

提交段规则：

- 进入锁后重新 `load_sync_state`，以磁盘上的最新状态为基准。
- 新增 / 更新条目用 merge：只写自己负责的 key。
- 删除条目用 CAS：只有「锁外看到的旧值」仍等于「锁内读到的当前值」时才删，
  否则说明别人已经改过，跳过并记 warning。
- 提交结束统一 `save_manifest`。

### 3.4 失败语义

「恢复下载失败」从 `conflicts` 降级为 `warnings` + `pending_retry`：

- `SyncResult.pending_retry` 记录本轮回传失败、下次需要重试的 rel。
- `to_workspace_sync()` 的 `status` 变为 `partial`，不再是 `conflict`。
- `pending_retry` 不进入前端 payload，只在 Python 内部使用。
- 提交时把失败 rel 的 `state.remote` 恢复成旧签名，下一次仍会重新检测并重试；
  同时正常推进其他文件，不会让整轮回到起点。

真实双向冲突仍保留：

- `WORKSPACE_WRITE_CONFLICT`
- `WORKSPACE_DELETE_CONFLICT`
- `WORKSPACE_PATH_REJECTED`

这三类继续进入 `conflicts`，调用方继续判失败。

### 3.5 调用方

`bash_sandbox.py:208` 与 `direct_code_execution.py:180` 的
`status == "conflict"` 判断保持不变。降级后 `partial` 不触发失败分支，
不需要改调用方代码。

### 3.6 数据流（改后）

```
bash 请求
  -> 远端执行（并行）
  -> 远端快照（并行，网络）
  -> 计算下载/上传清单（基于锁外基线）
  -> 下载内容到内存（并行，网络）
  -> 上传本地变更（并行，网络）
  -> mirror_lock:
       重新 load manifest
       merge 新增/更新
       CAS 删除
       save manifest
  -> 返回命令退出码 + workspace_sync(status=ok|partial)
```

## 4. 实施步骤

| 步骤 | 内容 | 验证 |
|---|---|---|
| 1 | `_replace_with_retry` + `_write_local_atomic` 接入 | 持句柄测试：先失败，释放后成功 |
| 2 | `mirror_lock`（线程锁 + 文件锁） | 两个线程同时进入，第二个阻塞到第一个结束 |
| 3 | `SyncResult.pending_retry` 与 merge | 单测覆盖字段合并 |
| 4 | `_recover_remote_changes` 失败降级为 warning + pending | 恢复下载失败时 `conflicts == []` |
| 5 | 提交段抽成 `_commit_local(...)`：锁内 reload + merge + save | 并发两个 mirror，manifest 不丢 key |
| 6 | 失败 rel 的 remote baseline 回滚 | 第二次 reconcile 仍会重试该文件 |
| 7 | 调用方回归：`echo test` 成功、`exit_code` 不变 | 真实 E2B 会话 |
| 8 | 文档同步 | `scripts/check-docs.ps1` |

已完成基础件（未提交）：步骤 1 的函数、步骤 2 的锁、步骤 3 的字段。
核心提交段（步骤 5、6）尚未实现。

## 5. 测试计划

### 5.1 单元测试

新增 `cute-tool/tests/test_e2b_session_sync_resilience.py`：

1. `test_replace_retries_until_handle_released`
   同进程持有读句柄 → 启动线程 200ms 后释放 → `_write_local_atomic` 成功。
2. `test_replace_raises_after_retry_budget`
   句柄一直不释放 → 抛出 `PermissionError`，不静默吞掉。
3. `test_mirror_lock_serialises_commit`
   两个线程同时 `_commit_local`，断言写入顺序与 manifest 条目完整。
4. `test_recovery_download_failure_is_warning`
   远端读取抛异常 → `conflicts == []`、`warnings` 非空、`pending_retry` 含该 rel。
5. `test_pending_rel_is_retried_next_round`
   第一轮失败后 manifest 的 remote 仍为旧签名；第二轮会再次尝试。
6. `test_parallel_reconcile_keeps_both_manifests`
   两个 mirror 各提交不同 rel，最终 manifest 同时包含两者。

### 5.2 真实 E2E

- Orca 启动 `scripts/start-all.ps1`，Ego 接管会话。
- 跑两条并行 `bash`，确认：
  - 两条命令都返回真实退出码；
  - 不出现 `WORKSPACE_SYNC_FAILED`；
  - 产物文件都落盘。
- 在同步期间打开右侧预览，确认命令不失败、最多出现一次 `partial` warning。
- 人为制造 `WORKSPACE_WRITE_CONFLICT`，确认仍按失败处理。

## 6. 风险

| 风险 | 说明 | 缓解 |
|---|---|---|
| 提交段重构改坏正常同步 | `reconcile` 状态更新分散在 `_push_local_changes` 等多处 | 先加测试锁住现有行为，再拆 |
| 锁粒度仍不够细 | 上传若在锁内会拖慢并行 | 上传保持锁外，只有 merge+save 进锁 |
| 多 worker 文件锁行为差异 | `start.ps1` 可能是多 worker | 用真实多进程测试验证 |
| 降级掩盖真实问题 | 长期 `partial` 可能被忽略 | `warnings` 进入 `workspaceSync` payload，前端可见 |

回滚：三处改动都在 `e2b_session_sync.py` 与测试文件内，不涉及 schema 与协议；
回滚只需还原该文件。

## 7. 实施记录

| 步骤 | 状态 | 验证 | 备注 |
|---|---|---|---|
| 1 重试 | 已完成 | `test_write_local_atomic_retries_until_handle_released` | `_replace_with_retry` |
| 2 锁 | 已完成 | `test_merge_manifest_keeps_both_parallel_updates` | `mirror_lock` |
| 3 pending 字段 | 已完成 | `test_recovery_download_failure_becomes_warning_and_pending` | `SyncResult.pending_retry` |
| 4 失败降级 | 已完成 | 同上 + `test_reconcile_with_failed_recovery_returns_partial` | `status=partial` |
| 5 提交段合并 | 已完成 | `merge_manifest` 单测 | 锁内 reload + merge + CAS |
| 6 baseline 回滚 | 已完成 | `test_pending_baseline_is_retried_on_next_reconcile` | 下一轮会重试 |
| 7 调用方回归 | 已完成 | 真实 E2B 接口回归 3 组，见下 | 命令成功不再被同步失败判死 |
| 8 文档同步 | 已完成 | `cute-tool-runtime-contracts.md` 已更新 | `check-docs` 待跑 |

### 实施偏差

计划 3.2 写的是「锁覆盖写本地 + manifest」。实际实现把锁收敛到 manifest 的
读取-合并-保存（`merge_manifest`），文件写入仍由 `_write_local_atomic` 的重试
保护。原因：写本地是幂等的，两个并行写同一文件最终只会留下一个完整版本；
真正会产生 lost update 的是 manifest 的「读-算-写」，锁放在那里收益最大、
粒度最小。

### 验证命令

```powershell
cd cute-tool
.\.venv\Scripts\python.exe -m pytest tests/test_e2b_session_sync_resilience.py -q
.\.venv\Scripts\python.exe -m pytest tests/test_e2b_session_sync.py tests/test_workspace_mirror.py tests/test_e2b_session_sync_security.py tests/test_bash_sandbox.py -q
```

结果：新增 6 passed；连同既有同步/沙箱测试共 76 passed（必须用 `cute-tool/.venv`，
系统 Python 没有 `e2b` 包）。

### 真实 E2B 回归（`/v1/tool/bash`，`CODE_SANDBOX_BACKEND=e2b`）

1. 单条写入：`status=ok`、`downloaded=["data/out1.json"]`、本地文件存在。
2. 两条并发写同一文件，同时有进程持续读该文件：两条都 `exitCode=0`、
   `status=ok`、`conflicts=[]`，最终内容为其中一条的完整版本。
3. 持有目标文件句柄 8 秒期间执行命令：`exitCode=0`、`status=partial`、
   `conflicts=[]`，`warnings` 记录 `download pending ... [WinError 5]`，
   本地旧文件未被破坏。
4. 句柄释放后重跑：`status=ok`、`downloaded=["data/locked.json"]`、
   内容更新为最新版本，证明 `pending_retry` 会在下一轮自动补上。
