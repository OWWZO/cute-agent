# E2B 会话级 Python 上下文隔离计划

> 2026-12-22 计划审计确认已完成，归档。

给实现 Agent 使用。目标是把"所有会话共用一个 Jupyter 内核"改成"每个会话一个独立 context"，从根上消除跨会话的模块、变量和 `sys.path` 污染。原"孤儿沙箱启动恢复"并入本计划的第三步，与 context 隔离同期交付。

## 背景：一次真实的跨会话污染

2026-11-25 当天出现过一个可复现的故障：

- 13:47 的会话 `session-1795585304363-5897` 在沙箱里写了 `backtest.py`，模块不含 `grid_search`，且 `load_prices()` 强制要求 `adj_close` 列。
- 18:51 的会话 `session-1795603751309-7712` 重写了同名 `backtest.py`，含 `grid_search`，且不要求 `adj_close`。
- 晚上在代码单元里执行时，报 `cannot import name 'grid_search'`，traceback 指向 **5897** 的 `backtest.py`；改用另一段代码后，又报 `missing columns: ['adj_close']`。
- 两处报错都来自旧模块，但当前工作目录是 7712 的目录（否则 `input/sp500_10y.csv` 会直接找不到）。

结论：工作目录换了，Python 内核没换，`sys.modules["backtest"]` 仍指向 13:47 加载的那份模块。

## 根因

四个因素叠加：

1. **沙箱按 owner 复用，不是按会话隔离。**
   `cute_tool/tool/user_sandbox_manager.py` 的模块注释写明"同 ownerKey 复用，pause 而非 kill"。当天 5 个会话的 `.cute/e2b-sync.json` 里 `sandboxId` 全部是 `imidbwm533c73k8wdhz4a`。

2. **所有会话都落在默认 context。**
   `e2b_sandbox_backend.py` 调用 `sandbox.run_code(wrapped)` 时没有传 `context`，E2B 就会用默认内核。默认内核是沙箱级的，不区分会话，这是直接原因。

3. **E2B 的 pause 是休眠，不是关机。**
   `sandbox_backend_config.py:169` 的 `pause_e2b_sandbox(sandbox, keep_memory=True)` 会把内存快照一起持久化，resume 后进程和变量原样恢复。真正丢内存只有一处：`user_sandbox_manager.py` 的 `_compact_if_idle()` 调用 `self._pause(sandbox, False)`。

4. **进程被强杀时，暂停定时器随内存消失。**
   正常关闭路径依赖 `_pending_pause_at`（纯内存字典）。用户直接关掉整个项目后，数据库里留下 `state = RUNNING` 的孤儿记录。重启后 `process_due_pauses()` 和 `reap_idle()` 都不会处理它，于是它一直停在 `RUNNING`，直到下次被 `acquire()` 复用。

## 目标

1. 每个会话第一次执行 Python 时，创建一个独立的 E2B code context，后续执行复用它。
2. context 的工作目录固定为该会话的远程工作区，`import` 能命中会话自己的文件。
3. context 失效（沙箱被压缩、被重建）时能自动重建，不影响用户。
4. 每个 owner 的 context 数量有上限，超出按最久未用淘汰，避免沙箱内存被撑爆。
5. 提供开关，可一键退回当前的默认 context 行为。

## 非目标

- **不解决"同一会话内改文件后重新 import 仍是旧模块"。** 这是 Python 本身的语义，不在本次范围。
- 不改 E2B 模板，不改 `pause(keep_memory=True)` 的默认行为。
- 不改 Bash 路径与 Jupyter 解耦的既有设计（见 `e2b-lazy-jupyter-bash-decoupling.md`）。
- 不追求 context 的跨沙箱迁移。沙箱重建后 context 一律重建。

## 方案设计

### 总体思路

E2B SDK（本地为 `e2b_code_interpreter 2.11.10`）已提供完整的 context API：

```python
ctx = sandbox.create_code_context(cwd="/home/user/workspace/sessions/session-xxx")
sandbox.run_code(code, context=ctx)
sandbox.restart_code_context(ctx)
sandbox.remove_code_context(ctx)
sandbox.list_code_contexts()
```

每个 context 对应一个独立的 Jupyter 内核进程，模块、变量、`sys.path`、工作目录天然隔离。因此只需把"会话到 context"的映射持久化，并在 `execute()` 时带上即可。

### 数据模型

在 `user_sandbox_manager.py` 的同一个 SQLite 中新增一张表：

```sql
CREATE TABLE IF NOT EXISTS e2b_session_context (
    owner_key    TEXT NOT NULL,
    session_id   TEXT NOT NULL,
    sandbox_id   TEXT NOT NULL,
    context_id   TEXT NOT NULL,
    last_used_at REAL NOT NULL,
    PRIMARY KEY (owner_key, session_id)
);
CREATE INDEX IF NOT EXISTS idx_e2b_session_context_sandbox
    ON e2b_session_context (sandbox_id);
```

不复用 `e2b_user_sandbox` 表：那张表是 owner 级（一个 owner 一行），context 是 session 级（一个 owner 多行）。

### Manager 新增方法

`UserSandboxManager` 增加以下方法，只存字符串，不依赖 E2B 类型：

```python
def load_session_context(self, owner: str, session_id: str) -> Optional[sqlite3.Row]
def save_session_context(self, owner: str, session_id: str, sandbox_id: str, context_id: str) -> None
def delete_session_context(self, owner: str, session_id: str) -> None
def delete_contexts_for_sandbox(self, sandbox_id: str) -> None
def oldest_session_contexts(self, owner: str, limit: int) -> list[sqlite3.Row]
```

### 创建与复用流程

在 `E2BPythonSandboxExecutor.execute()` 中，`_ensure_started()` 之后、`run_code()` 之前：

```python
ctx = self._ensure_context()
execution = self._sandbox.run_code(wrapped, context=ctx, timeout=...)
```

`_ensure_context()` 的逻辑：

```python
row = self._manager.load_session_context(owner, session)
if row and row["sandbox_id"] == self._sandbox_id:
    return Context(row["context_id"], "python", self._remote_workspace)

self._enforce_context_limit()
ctx = self._sandbox.create_code_context(cwd=self._remote_workspace)
self._manager.save_session_context(owner, session, self._sandbox_id, ctx.id)
return ctx
```

### 初始化代码（bootstrap）

现有 `_wrap_user_code()` 依赖 `self._bootstrapped` 只注入一次。由于 executor 每次工具调用都是新对象、context 也可能重建，这个标记不可靠，**改成每次执行都注入**（幂等）。

同时必须补上 `sys.path`，因为 `create_code_context(cwd=...)` 只保证工作目录，不保证 `import` 能找到当前目录：

```python
import os, sys
if os.getcwd() not in sys.path:
    sys.path.insert(0, os.getcwd())
```

保留现有的 `os.chdir(remote_cwd)` 作为双保险。

### 失效重建

`run_code` 抛出"context 不存在"类错误时：

1. 删除数据库中的该条记录；
2. 重新 `create_code_context()`；
3. 重试一次；
4. 再失败则原样抛出。

判定必须收紧，只识别明确的 404 / context-not-found，不能对用户代码报错也重试。实现上优先检查异常状态码和请求路径；无法判定时调用 `list_code_contexts()` 确认 id 是否还在。

### 数量上限与淘汰

- 配置 `E2B_MAX_SESSION_CONTEXTS`，默认 `8`。
- 新建前查询该 owner 的记录数，超出时按 `last_used_at` 最旧的逐个 `remove_code_context()` 并删记录。
- 淘汰时跳过最近 60 秒内有活动的会话；找不到可淘汰对象时直接报"会话数已达上限"，不硬杀。
- 淘汰失败（context 已不存在）也要删记录，不能卡住。

### 清理时机

| 场景 | 动作 |
| --- | --- |
| 沙箱被压缩成 `FS_ONLY_PAUSED` | 调用 `delete_contexts_for_sandbox(sandbox_id)`，下次使用自动重建 |
| 服务启动 | 对账：`list_code_contexts()` 与数据库比对，清理孤儿记录 |
| 超过数量上限 | 按最久未用淘汰 |

会话不会删除（已确认），因此不设会话删除钩子，也不新增跨服务回调。
启动扫描在服务启动 30 秒后执行，避开启动瞬间的请求。

### 开关

- `E2B_SESSION_CONTEXT_ENABLED`，默认 `true`。
- 关闭时走现有逻辑：`run_code(wrapped)` 不传 context，行为与今天一致。
- 关闭后不主动删除已存在的 context，交给 LRU 和沙箱压缩清理。
- 开关只在创建/复用入口判断一次，避免执行中途切换。

### 与启动扫描的关系

启动扫描与 context 隔离**同期实施**，不拆成两个批次：

- context 隔离负责防止跨会话污染。
- 启动扫描负责清理闲置沙箱和过期 context 记录，避免数据库与沙箱状态不一致。
- 两者的验证分开做，合并验收。

## 实施步骤

### 第一步：真实沙箱验证（必须先做）

不改业务代码，在真实 E2B 沙箱上验证四件事：

1. 连续 `create_code_context()` 两次，得到不同 id，且两个 context 各自 `import` 同名模块互不影响。
2. `create_code_context(cwd=会话目录)` 后，`os.getcwd()` 正确，且 `sys.path` 能命中该目录（必要时用上面的显式插入）。
3. 沙箱 `pause(keep_memory=True)` → resume 后，context 仍然可用。
4. 用 `timeout=2` 跑一个死循环，超时返回后同一个 context 还能正常执行下一段代码，确认超时确实中断了内核而不是让内核继续空转。

完成标准：四条都有真实执行输出，任何一条不成立就停下来报告，不要继续改主流程。

**执行结果（2026-11-25，`cute-tool/scripts/verify_e2b_session_context.py`）：**

| 检查项 | 结果 |
| --- | --- |
| 两个 context id 不同 | ✅ |
| `cwd` 固定到会话目录 | ✅ |
| 同名模块互不污染 | ✅ |
| `pause(keep_memory=True)` → resume 后 context 可用 | ✅ |
| 超时后同一 context 继续执行 | ❌ 内核仍在跑死循环，后续请求继续超时 |
| 超时后 `restart_code_context()` 恢复 | ✅ 恢复可用，变量丢失 |
| 超时后 `remove_code_context()` + 重建恢复 | ✅ 备选方案同样可行 |
| `list_code_contexts` / `remove_code_context` | ✅ |

关键结论：E2B SDK 的 `timeout` 只是客户端断开流，**不会中断沙箱内核**。
"超时后继续复用内核"不成立，因此改为"超时后 `restart_code_context()`"，
代价是该 context 的变量丢失（用户已确认接受）。

### 第二步：接入主流程

- `user_sandbox_manager.py`：建表、加索引、实现五个方法。
- `e2b_sandbox_backend.py`：
  - 新增 `_ensure_context()` 和 `_enforce_context_limit()`；
  - `execute()` 改为 `run_code(..., context=ctx)`；
  - 去掉 `_bootstrapped`，bootstrap 每次注入并补 `sys.path`；
  - 失效重建 + 单次重试。

完成标准：两个会话写同名 `backtest.py`，分别执行，互不影响；同一会话两次执行复用同一 context。

### 第三步：保护、清理与启动对账

- 加 `E2B_MAX_SESSION_CONTEXTS` 和 `E2B_SESSION_CONTEXT_ENABLED`。
- 沙箱压缩时清理该沙箱的 context 记录。
- 启动时扫描 `e2b_user_sandbox` 与 `e2b_session_context`：
  - 闲置超过 `E2B_FS_ONLY_IDLE_SEC` 的 `RUNNING` 记录压缩成 `FS_ONLY_PAUSED`；
  - 未超阈值的 `RUNNING` 记录补回 `_pending_pause_at` 定时器；
  - 用 `list_code_contexts()` 清理数据库中已不存在的 context 记录。
- 不设会话删除钩子（会话不会删除）。

完成标准：超过上限时最旧的被回收；关闭开关后行为退回默认 context；重启服务后不存在过期的 `RUNNING` 记录和孤儿 context 记录。

#### 启动扫描的详细设计

状态处理表：

| 当前 state | 条件 | 动作 |
| --- | --- | --- |
| `FS_ONLY_PAUSED` / `MISSING` / `CREATING` | 任意 | 跳过 |
| `COMPACTING` / `FULL_PAUSING` | 任意 | 跳过（视为进行中） |
| 任意 | `in_flight > 0` 或 hold 未过期 | 跳过 |
| `RUNNING` 等活跃态 | `now - last_used_at < idle_sec` | 补 `_pending_pause_at[owner] = now + debounce` |
| `RUNNING` 等活跃态 | 已超 `idle_sec` | 直接压缩到 `FS_ONLY_PAUSED` |
| `FULL_PAUSED` | 已超 `idle_sec` | 复用现有 `_compact_if_idle()` |

实现要点：

- 新增 `recover_on_startup()` 同步方法，便于单测直接调用；在 `UserSandboxManager.__init__` 启动 reaper 后，延迟 30 秒起一个 daemon 线程执行。
- 新增 `_load_all()` 返回全量记录（当前只有按 owner 查询的 `_load()`）。
- 抽取公共压缩方法 `_pause_to_fs_only()`，供 `_compact_if_idle()` 和启动扫描共用。
- 连接失败时复用 `discard_if_gone()`：判定沙箱已不存在就清空 `sandbox_id` 并标记 `MISSING`；其他异常记日志并保留原状态。
- 单条记录失败不影响后续记录；日志至少包含 owner、sandbox_id、闲置秒数、动作、耗时。

## 测试计划

### 单元测试

在 `cute-tool/tests/test_e2b_sandbox_backend.py` 扩展，使用假的 `sandbox` 对象记录调用：

| 用例 | 构造 | 断言 |
| --- | --- | --- |
| 首次执行建 context | 无历史记录 | `create_code_context` 调用一次，`run_code` 收到该 context |
| 同会话复用 | 已有记录 | 不重复创建，context.id 一致 |
| 换沙箱重建 | 记录的 sandbox_id 不一致 | 重新创建并覆盖记录 |
| context 失效 | `run_code` 首次抛 404 | 重建并重试一次，最终成功 |
| 普通报错不重试 | `run_code` 抛用户代码异常 | 不重建，原样抛出 |
| 超限淘汰 | 已有 8 条记录 | 最旧的被 `remove_code_context` 并删记录 |
| 开关关闭 | `ENABLED=false` | `run_code` 不传 context |
| 启动扫描：过期 RUNNING | `state=RUNNING`，`last_used_at = now - 3600` | `pause_fn` 收到 `keep_memory=False`，终态 `FS_ONLY_PAUSED` |
| 启动扫描：未过期 | `last_used_at = now - 60` | 不调用 `pause_fn`，`_pending_pause_at` 有该 owner |
| 启动扫描：in_flight | `in_flight = 1` | 完全跳过 |
| 启动扫描：沙箱不存在 | `connect_fn` 抛 not-found | 标记 `MISSING`，不抛出 |

### 集成验证

1. 真实沙箱：会话 A 写 `backtest.py`（无 `grid_search`），会话 B 写同名文件（有 `grid_search`），B 执行成功。
2. 会话 B 执行后，A 再执行，仍拿到 A 自己的版本。
3. 压缩沙箱后再执行，context 自动重建且能正常 `import`。

## 风险与权衡

- **内存增长。** 每个 context 一个内核进程。默认上限 8，超出 LRU；上限值需要按沙箱规格确认。
- **首次执行变慢。** 新建内核需要几百毫秒到几秒。可接受，但要在日志里记录耗时。
- **失效重试可能掩盖错误。** 只对明确的 context-not-found 重试，其余原样抛出。
- **上下文丢失。** 沙箱压缩后变量会丢，这是预期行为；用户重跑即可。
- **超时重启也会丢变量。** 死循环等超时后 `restart_code_context()` 会清空该会话变量；用户重跑即可。
- **并发。** 拆分部署时 `sandbox` 角色固定 `workers=1`，`UserSandboxManager` 是单实例；同一会话由 `session_gate` 串行化，不同会话操作不同 context。若以后 `sandbox` 改为多 worker，需要重新评估。

## 验收标准

1. 两个会话写同名 `backtest.py`，互不污染（真实 E2B 验证）。
2. 同一会话连续执行复用同一 context，不重复创建。
3. context 失效后能自动重建，用户无感。
4. 超过 `E2B_MAX_SESSION_CONTEXTS` 时最旧的被回收。
5. 关闭 `E2B_SESSION_CONTEXT_ENABLED` 后行为与当前一致。
6. 现有 `test_e2b_sandbox_backend.py` 全绿，无回归。

## 已确认决策

| 决策 | 结论 |
| --- | --- |
| 开关默认值 | 默认开，保留环境变量可关 |
| 创建时机 | 懒创建，第一次执行时建 |
| 数量上限 | 每 owner 8 个，按最久未用淘汰 |
| 创建失败 | 直接报错，不回退默认 context |
| 失效判定 | 主判据 404 / context-not-found，判断不了时用 `list_code_contexts()` 兜底 |
| 会话删除 | 会话不会删除，不设钩子 |
| 启动扫描 | 与 context 隔离同期实施 |
| 升级时变量丢失 | 接受，用户重跑即可 |
| 同会话改文件 | 不在本次范围 |
| 验证失败预案 | 停下报告，不硬切备用方案 |
| LRU 保护 | 跳过 60 秒内有活动的会话，找不到可淘汰的就报上限 |
| 执行超时 | 超时后调用 `restart_code_context()`（2026-11-25 改判：实测 timeout 不会中断内核，原“继续复用”会让会话永久卡死） |
| 开关关闭后已有 context | 不主动删除，靠 LRU 和压缩清理 |
| 沙箱内存 | 实测 3931MB 总量，每个 context 约 59MB，8 个约 470MB，安全 |
| 启动扫描延迟 | 启动后 30 秒再扫 |
| 手动重置入口 | 暂不做 |
| Jupyter 重启导致集体失效 | 接受，各会话自动重建 |

## 待确认

- 已实测（`cute-code-playwright-desktop` 模板）：沙箱总内存 3931MB，基线占用 967MB；
  连建 8 个 context 并各跑一次代码后占用 1439MB，即每个 context 约 59MB、8 个约 470MB。
  默认上限 8 安全，无需调整。

## 实施记录

2026-11-25 已实现：

- `sandbox_backend_config.py`：新增 `E2B_SESSION_CONTEXT_ENABLED`（默认 true）、`E2B_MAX_SESSION_CONTEXTS`（默认 8）。
- `user_sandbox_manager.py`：
  - 新增 `e2b_session_context` 表与 sandbox 索引，以及 load/save/delete/按 sandbox 清理/按最久未用查询五个方法；
  - 沙箱压缩为 `FS_ONLY_PAUSED`、沙箱确认消失、`discard_if_gone()` 时同步清理 context 记录；
  - 新增 `recover_on_startup()`：启动 30 秒后对账，过期 `RUNNING` 直接压缩、未过期补 `_pending_pause_at`、`in_flight`/hold 跳过、`RUNNING` 沙箱用 `list_code_contexts()` 清理失效记录；
  - 新增 `_reset_orphan_in_flight()`：上一进程被强杀时 `in_flight` 不会归零，按 `updated_at < 本进程启动时间` 判定为孤儿并清零，否则启动扫描永远跳过这类记录（这正是本次故障的形态）；
  - 抽取 `_pause_to_fs_only()` 供空闲回收与启动扫描共用。
  - 压缩失败且原状态为活跃态时，把 owner 交回 `_pending_pause_at` 队列，让 reaper 走完整 pause 后再重试压缩；否则记录回退成 `RUNNING` 后没人再处理，又变成孤儿。
- `e2b_sandbox_backend.py`：
  - `execute()` 每次执行前 `_ensure_context()`，`run_code(..., context=ctx)`；
  - bootstrap 每次注入并补 `sys.path`，移除 `_bootstrapped` 状态；
  - context 失效（404/列表中不存在）时删记录、重建、重试一次；
  - 执行超时后 `restart_code_context()`，重启失败再重建；
  - 每个 owner 超过上限时按最久未用淘汰，最近 60 秒有活动的会话不淘汰；
  - 开关关闭时 `run_code` 不传 context，行为与旧版一致。
- `docker-compose.yml` 与 `cute-tool/.env_template` 补充两个新环境变量。
- 新增真实沙箱验证脚本 `cute-tool/scripts/verify_e2b_session_context.py`（8 项全部通过）。
- 新增端到端脚本 `cute-tool/scripts/verify_e2b_session_context_e2e.py`：两个会话写同名 `probe_mod.py` 各自 `import`，A→`VALUE=A`、B→`VALUE=B`、A 再执行仍 `VALUE=A`，同 owner 两个 context 落在同一沙箱。

测试结果（`cute-tool/tests`）：

- 功能相关文件（backend / manager / sandbox_backend_config / session_sync / skill_sync / python_sandbox_executor / bash_sandbox / direct_code_execution）：131 通过、2 失败，两项均为既有 Windows 环境问题：
  - `test_sandbox_backend_config::test_desktop_launcher_does_not_depend_on_opencli_cli`：本机 locale 为 GBK，读 `template.py` 时 `UnicodeDecodeError`。
  - `test_python_sandbox_executor::test_should_rewrite_ndarray_ptp_for_numpy2`：多文件同跑时临时目录被已关闭子进程短暂占用（`PermissionError`），单独跑该文件或单独跑该用例均通过，属于既有竞态。
- 全量：645 通过、2 跳过、11 失败。11 项失败已逐项确认与本次改动无关：

| 失败 | 原因 |
| --- | --- |
| `test_code_interpreter_runtime_guard` 1 项 | Windows GBK 编码读中文文件名 |
| `test_file_util_upload` 2 项 | 测试替身 `_FakeSession` 缺 `get` 方法 |
| `test_grok_channel` 2 项 | 真实 LLM 端点无内容返回 |
| `test_mrag_eval_trace` 3 项 + `test_mrag_image_retriever` 1 项 | HuggingFace 下载被网络阻断 |
| `test_sandbox_backend_config::desktop_launcher` 1 项 | Windows GBK 读 `template.py` |
| `test_python_sandbox_executor::test_should_inject_file_and_main_name` 1 项 | 与上面 `rewrite_ndarray_ptp` 同类的临时目录清理竞态；单独跑 `test_python_sandbox_executor.py` 时 9 项全过 |

- 基线对照（`git stash` 后跑改动前代码）：`test_api_tool_router_contract + test_python_sandbox_executor` 改动前 9 失败、改动后 1 失败；`runtime_guard + file_util_upload` 改动前后完全一致。
- `tests/conftest.py` 新增 autouse fixture 强制 `CODE_SANDBOX_BACKEND=local`。原因：导入 `cute_tool.api.tool` 会 `load_dotenv()` 把 `.env` 里的 `e2b` 注入进程，导致单测偷跑真实云沙箱。
- 既有缺陷（未修，不在本次范围）：`_LocalPythonSandboxExecutor.close()` 返回后子进程仍会短暂占用工作目录，Windows 上 `rmtree` 偶发 `PermissionError`，实测延迟 0–25ms。
