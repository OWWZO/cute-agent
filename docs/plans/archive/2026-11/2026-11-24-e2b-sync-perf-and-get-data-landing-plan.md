---
title: E2B 工作区同步提速、get_data 落盘与分析 skill 计划
status: implemented
owner: wwz
created: 2026-11-24
last_reviewed: 2026-11-25
scope: Cute-agent / cute-tool · E2B 同步开销 · 大文件上限 · get_data 取数落盘
supersedes:
superseded_by:
---

# E2B 工作区同步提速、get_data 落盘与分析 skill 计划

> 2026-12-22 王确认免验收，直接归档。

给实现 Agent 使用。目标是把一次 `code_execution` 的同步开销从「每轮把整个工作区重新读一遍」
降到「只做 stat，必要时才算哈希」，同时把大文件从「静默跳过」改成「明确报错」，
新增一个把取数结果落成文件的 `get_data` 工具（格式见 3.4.3），
并把唯一需要的统计算法沉淀成 `data-analysis` skill（见 3.5）。

## 0. 一页结论

| 编号 | 改动 | 做法 | 预期收益 |
| --- | --- | --- | --- |
| A | 指纹默认不算哈希 | `snapshot_local_files` 默认 `include_hash=False`，只有 size 和 mtime 都相同才补算 sha256 | 50MB 文件从「每轮读 300MB」降到「几个 stat」 |
| B | 合并重复快照 | `reconcile()` 里同一时刻只算一次本地/远端快照 | 单次调用本地快照 6 次 → 2~3 次，远端 4 次 → 2 次 |
| C | 大文件上限 400MB + 显式失败 | 默认值与 `.env` 都调到 400MB；超限直接抛结构化错误 | 不再出现「云端 FileNotFoundError，模型一头雾水」 |
| D | `get_data` 落盘 | Java 进程内直接取数 → 写工作区文件 → 路径作为工具入参；行数上限改可配置（默认 20,000） | 数据不进 LLM 上下文，下一轮 `code_execution` 直接从文件读 |
| E | 分析能力沉淀为 skill | 只把 `insight`（7 种统计方法）做成 `data-analysis` skill | 模型自己写 pandas，算法部分可版本化、可复用 |

**本期不做**：自动分片、把变量驻留在沙箱内存、改 `data_analysis` 的挂载逻辑。

## 1. 背景与已确认事实

### 1.1 一次 `code_execution` 现在做了什么

`cute-tool/cute_tool/tool/e2b_sandbox_backend.py` 的 `execute()`：

1. `_ensure_started()` 取沙箱并启动 Jupyter；
2. 建 `SessionWorkspaceMirror`，调 `reconcile()`（本地 → 远端）；
3. `snapshot_remote()` 记录执行前的远端状态；
4. `sandbox.run_code()` 执行用户脚本；
5. `apply_remote_changes()` 把远端产物拉回本地；
6. `close()` 只做 `manager.release(owner_key)`，沙箱仍留在 `_live` 缓存。

### 1.2 代码事实（行号以当前工作区为准）

- `cute-tool/cute_tool/tool/e2b_session_sync.py:46`
  `_DEFAULT_MAX_FILE_BYTES = 100 * 1024 * 1024`；`_max_file_bytes()` 在 `:283` 读
  `E2B_SYNC_MAX_FILE_BYTES`。
- `snapshot_local_files()`（`:366`）对每个文件都调用 `_file_fingerprint(path)`，
  函数默认 `include_hash=True`（`:274`），所以每次快照都会把文件完整读一遍算 sha256。
  `include_hash=False` 这个分支**目前没有任何调用方**。
- 超限文件在 `:377-380`：
  ```python
  if size > limit:
      if skipped_large is not None:
          skipped_large.append(rel)
      continue
  ```
  不报错、不上传，只记进 `SyncResult.skipped_large_files`。
- `FileFingerprint.changed_from()`（`:64`）先比 `size`/`mtime_ns`，不同就直接返回 `True`，
  相同才用 `sha256` 做二次确认。也就是说**哈希只是确认项，不是主判据**。
- `reconcile()`（`:634`）本地快照出现 4 次：`:650`、`:661`（recover 后重算）、`:678`、`:688`；
  远端快照 3 次：`:655`、`:683`、`:693`。此外 `apply_remote_changes()` 在 `:729` 再快照一次本地、
  在 `:727` 再快照一次远端，收尾在 `:825` 再快照一次本地。
  合起来一次 `code_execution` 是本地 6 次、远端 4 次。
- `_remote_matches_local()`（`:545`）判断「本地与远端内容是否一致」时**依赖 fingerprint.sha256**，
  空哈希会直接返回 `False`，进而把本来一致的文件报成冲突。这是 A 方案必须一起处理的点。
- `_push_local_changes()`（`:977`）本身已是增量：按 32 个一批，未变则 `continue`。
- 同步状态存 `workspace/.e2b-sync-state.json`，含 `owner_key` / `sandbox_id` / `generation`。
- `record_uploaded()`（`:1051`）写 manifest 时用的是 `_file_fingerprint(path)`，即带哈希。

### 1.3 取数链路事实

- `cute-tool/cute_tool/tool/analysis_component/schema_data.py` 的 `get_data()` 直接 POST
  `ANA_DATA_URL`；当前 `.env` 指向 `http://localhost:8100/data/apiChatQuery`。
- 8100 是本机 Java 服务（`application-dev.yml` 的 `server.port`），对应
  `Cute-agent-trigger/.../http/dataagent/DataAgentController.java`。
  **E2B 云端访问不到 `localhost:8100`，所以取数必须留在本机执行。**
- 返回结构是 `List<DataQueryResultResponseVO>`，关键字段：`dataList`（行）、`columnList`
  （列名 + `dataType`）、`nl2sqlResult`（SQL）、`limit`、`loadSucceed` / `errorMessage`。
- 上游有行数硬上限：`Nl2SqlQueryService.MAX_RESULT_ROWS` 当前是 `500`，超出的行会被截断
  （`Nl2SqlQueryService:196/213-217`）。**这一点直接决定 `get_data` 能取到多少数据，见 3.4.4。**
- `DataAgentQueryService.apiChatQuery()` 会吞掉执行异常并返回空列表
  （`DataAgentQueryServiceImpl:125-135`），调用方**无法区分「没有数据」和「查询失败」**。
  工具要报错就必须绕开这个降级语义，见 3.4.1。
- E2B 模板（`cute-tool/scripts/e2b_template/template.py`）已装 `pyarrow` / `duckdb`，云端可读写 Parquet；
  但 Java 侧没有任何 parquet 依赖。这直接决定了 3.4.3 的格式选择。

### 1.4 一个必须写进文档的语义限制：内存变量不是契约

E2B 的 Python 是持久内核：`run_code()` 每次打的是同一个 Jupyter 内核，`close()` 只释放租约。
所以同一个沙箱里，上一轮的 `df`、`import`、`sys.path` 修改**确实通常还在**。

但生命周期有三道坎（`user_sandbox_manager.py`）：

| 阶段 | 触发 | 文件 | 内存变量 |
| --- | --- | --- | --- |
| full pause | 空闲约 3 秒（`E2B_FULL_PAUSE_DEBOUNCE_SEC`） | 保留 | 保留（`keep_memory=1`，`:493`） |
| fs-only compact | 空闲约 20 分钟（`E2B_FS_ONLY_IDLE_SEC`） | 保留 | **丢失**（`keep_memory=0`，`:609`/`:632`） |
| 沙箱回收 / generation 变化 | E2B 侧回收或 owner 切换 | 丢失 | 丢失 |

另外本地后端每轮新建进程，变量从来不保留。

所以：**「上一轮 `df` 下一轮还在」是加速，不是契约**。

准确的说法是：同一个沙箱、间隔在 20 分钟以内，变量**可以复用**；
但脚本不能假设它一定在，因为中断可能来自「隔了很久」「沙箱被回收」「换了 generation」。
推荐写法是防御式复用：

```python
try:
    df  # 上一轮已经加载过
except NameError:
    df = pd.read_csv("sales/channel-30d.csv", parse_dates=["dt"])
```

默认每轮重读也完全可以：20,000 行的 CSV 读取只要几十毫秒，
比一次工具调用的其它开销小得多，而且能避免**读到过期数据**——
如果 `get_data` 用同一个 `outputPath` 覆盖了文件，内存里的旧 `df` 就是错的。

两个衍生问题：

- **内存会累积**：多个 20,000 行的 DataFrame 一直挂在 globals 里会占沙箱内存。
  大表用完建议 `del df`，或直接每轮重新 `read_csv`（文件在盘上，重读很便宜）。
- **skill 模块会过期**：Python 的 `sys.modules` 会缓存 `cute_analysis`，
  即使 skill 文件更新并重新推到沙箱，`from cute_analysis import ...` 拿到的还是旧对象。
  改 skill 后需要重启沙箱，或在脚本里 `importlib.reload(cute_analysis)`。

## 2. 目标与非目标

### 2.1 目标

- G1：一次 `code_execution` 的同步阶段不再全量读文件内容，50MB 级工作区的额外开销降到百毫秒级。
- G2：同一阶段内不重复扫描同一份文件列表。
- G3：超过上限的文件必须让模型看到明确错误（文件名、实际大小、上限、建议动作）。
- G4：新增 `get_data`，把取数结果写成工作区里的文件，并把路径返回给模型。
- G5：把 `insight`（7 种统计方法）做成 skill，读取和聚合由模型用 pandas 自由完成。

### 2.2 非目标

- N1：不做自动分片，不做大文件切片上传。
- N2：不改变 `_live` 缓存、`keep_memory`、pause/hold/idle compact 语义。
- N3：不改 `local` 后端行为（本期只针对 `CODE_SANDBOX_BACKEND=e2b`）。
- N4：不移除 `data_analysis` 工具，也不改 `dataAgent` 模式。
- N5：不把行数上限改成「无上限」；只做成有硬顶的配置项（见 3.4.4）。

## 3. 设计

### 3.1 A：指纹默认不算哈希

**改法**

1. `snapshot_local_files()` 增加参数 `include_hash: bool = False`（默认关）。
2. size 与 mtime 都相同的情况下，才按需补算 sha256 做二次确认；
   由环境变量控制严格模式：

   | 变量 | 默认 | 作用 |
   | --- | --- | --- |
   | `E2B_SYNC_HASH_ON_MISMATCH` | `false` | `true` 时恢复「同 size + 同 mtime 仍算哈希」 |

3. `_remote_matches_local()` 不再依赖快照里的 `sha256` 字段，改为**当场读本地文件算哈希**
   （只对候选文件，通常是 0~几个），语义保持不变。
4. `record_uploaded()` 写 manifest 时同样不算哈希。
5. 比较两个 `FileFingerprint` 时忽略空哈希：
   ```python
   def _same_fingerprint(a, b) -> bool:
       if a.size != b.size or a.mtime_ns != b.mtime_ns:
           return False
       if a.sha256 and b.sha256:
           return a.sha256 == b.sha256
       return True   # 两侧都没有哈希时，size+mtime 就是结论
   ```
   `_push_local_changes` 里的 `state.local[rel] == fingerprint` 换成这个比较。
   这样旧 manifest（带哈希）和新快照（不带哈希）混用不会触发一次全量重传。

**收益**：50MB 文件的 sha256 约 200-300ms，10 个文件就是 2-3 秒；改成 stat 后可以忽略。

**代价**：内容变了但 size 和 mtime 都没变时会漏检。正常编辑不可能出现，只有人为伪造 mtime 才会，
需要严格模式时打开 `E2B_SYNC_HASH_ON_MISMATCH=true`。

**影响面**：`snapshot_local_files()` 同时被 `bash` 路径和本地后端（`CODE_SANDBOX_BACKEND=local`）
使用，但它们只是不需要哈希，行为不变；3.3 的超限报错也会同样作用到这两条路径，
语义一致（大文件同样无法同步进云端工作区）。

### 3.2 B：合并重复快照

**当前（一次 reconcile）**

| 顺序 | 位置 | 快照 | 是否必要 |
| --- | --- | --- | --- |
| 1 | `:650` | local_before | 必要（recover 的输入） |
| 2 | `:655` | remote_before | 必要 |
| 3 | `:661` | local_before 重算 | 只在 recover 真的写了本地文件时必要 |
| 4 | `:678` | local_current | 与 3 相同（中间只删远端、不写本地） |
| 5 | `:683` | remote_current | 必要（删除后必须重新看） |
| 6 | `:688` | baseline_local | 与 4 相同（push 只读本地） |
| 7 | `:693` | baseline_remote | 与 5 相同 |

**改法**

- `_recover_remote_changes()` 返回「是否写入了本地文件」（或直接看 `result.downloaded` 是否为空）：
  没有下载就复用第 1 次快照，不重算。
- `local_current` 直接复用 recover 之后的本地快照（`:678` 删除）。
- `_baseline_local` 直接复用 `local_current`（`:688` 删除）。
- 远端：记录 `_delete_remote_for_local_deletes` 是否真的删了东西；
  删了才重新 `snapshot_remote_files`，没删就复用 `remote_before`。
  `_baseline_remote` 复用最终的 `remote_current`（`:693` 删除）。
- `apply_remote_changes()` 与收尾的本地快照保留：它们属于「执行前 / 执行后」两个不同时刻，不能合并。
- 注意 `apply_remote_changes()` 内 `local_after.get(rel) != local_before.get(rel)`（`:740`）两边都是
  本次新快照、哈希状态一致，不需要额外处理。

**结果**：一次 `code_execution` 的本地全量扫描从 6 次降到 2~3 次，远端从 4 次降到 2 次。
配合 A，扫描本身也只剩 stat 成本。

**验收口径**：在 `SessionWorkspaceMirror.reconcile()` 里加计数打点（debug 日志即可），
一次正常调用（无远端改动、无删除）必须满足 `local_snapshots <= 2`、`remote_snapshots <= 2`。

### 3.3 C：大文件 400MB + 显式失败

**改法**

1. `_DEFAULT_MAX_FILE_BYTES` 改成 `400 * 1024 * 1024`。
2. `cute-tool/.env` 增加 `E2B_SYNC_MAX_FILE_BYTES=419430400`
   （`docker-compose.yml` 的 `cute-sandbox` / `cute-tool` 都 `env_file: ./cute-tool/.env`，
   所以只改 `.env` 即可生效，不需要动 compose）。
3. `snapshot_local_files()` 超限时不再 `continue`，直接抛：

   ```python
   raise WorkspaceSyncError(
       "WORKSPACE_FILE_TOO_LARGE",
       f"workspace file {rel} is {size_mb:.1f} MB, over the {limit_mb:.0f} MB sync limit; "
       f"write a smaller file or split it, then retry",
   )
   ```

   错误信息必须同时包含：相对路径、实际大小、上限、下一步建议。
   `snapshot_local_files()` 拿不到 `SyncResult`，保持不传；`reconcile()` /
   `apply_remote_changes()` 需要附带统计时在 catch 里补 `result` 再抛。
4. 删除 `skipped_large_files` 相关死代码：
   - `SyncResult.skipped_large_files` 字段、`merge()` 里的合并、`to_workspace_sync()` 的
     `skippedLargeFiles` 输出；
   - `cute-tool/cute_tool/tool/e2b_session_sync.py` 里所有 `skipped_large=` 传参；
   - Java 侧 `ToolObservationFormatter.java:1543-1552` 的
     `workspace_sync skipped large files` 分支及对应测试。
5. 不做分片；不做「超限自动换成 Parquet/压缩」这类隐式行为。

**为什么必须报错而不是跳过**：跳过之后云端执行时是 `FileNotFoundError`，
模型会去猜「文件是不是没写成功」，重试几次仍然失败。直接告诉它「400MB 上限，请拆小」，
模型下一轮就能自己拆。

**时间成本要写进工具提示**：400MB 在 10Mbps 上行约 5 分半。`code_execution` 当前
`readTimeoutSeconds=660`（`CodeExecutionTool:139-142`），单次上传接近上限时会很紧。
实现时在错误文案或工具描述里提示「大文件首次上传会明显变慢」，不要让它误判成卡死。

### 3.4 D：`get_data` 取数落盘

#### 3.4.1 调用方式：Java 进程内直连，不走 HTTP

`apiChatQuery` 的业务实现本来就在 domain 层（`DataAgentQueryService`），
工具没必要绕一圈 HTTP 再打回本机 8100。做法：

- 在 `CuteRuntimeDependencies` 增加可选字段 `DataAgentQueryService dataAgentQueryService`，
  由 `CuteRuntimeAutoConfiguration` 用 `ObjectProvider` 注入（和 `sessionSearchService` 同一模式）。
- `GetDataTool` 从 `ctx.requireRuntimeDependencies()` 取服务，**直接进程内调用**。
- 不用 `apiChatQuery`，因为它吞异常返回空列表（见 1.3）。新增一个严格方法：

  ```java
  // DataAgentQueryService
  List<DataQueryResult> apiChatQueryStrict(DataAgentChatQuery query);
  ```

  实现直接复用 `prepareNl2SqlQuery` + `nl2SqlQueryService.runNL2SQLSync(...)`，异常照常抛出。
  这样工具有两种明确的失败面：查询失败（有异常信息）和查询成功但零行（`rows == 0`）。

好处：少一跳网络、少一个服务依赖、错误栈完整；cute-tool 里的 `schema_data.get_data()`
只服务于 `auto_analysis`，不需要改。

#### 3.4.2 工具契约（对模型可见）

| 项 | 内容 |
| --- | --- |
| 名称 | `get_data` |
| 描述 | 用自然语言取数，把结果写成工作区里的 CSV；返回文件路径和行列数，不返回数据正文 |
| 参数 `query` | 必填，自然语言取数描述（沿用 Python 端 `analysis_component.GetDataTool` 的规则文本，不另写一套） |
| 参数 `outputPath` | 选填，落盘路径。**只接受相对路径**，按会话工作区根解析（`sales/a.csv` → `<workspace>/sales/a.csv`）；以 `/` 结尾视为目录、自动命名；缺省落工作区根；绝对路径与 `..` 越界一律拒绝 |
| 参数 `maxRows` | 选填，默认取配置值（20,000），最大不超过配置硬顶；实际做法是往 query 末尾追加「取 N 条」，与 Python 端一致（见 3.4.4） |

返回（JSON，全部是元数据）：

`path` 是**相对工作区**的路径（模型可以直接把它交给 `pd.read_csv`），
不是宿主绝对路径：

```json
{
  "ok": true,
  "tool": "get_data",
  "path": "sales-20261124-1530.csv",
  "rows": 480,
  "columns": [
    {"name": "city", "type": "string"},
    {"name": "channel", "type": "string"},
    {"name": "amount", "type": "decimal"},
    {"name": "dt", "type": "date"}
  ],
  "bytes": 182734,
  "sql": "SELECT city, channel, SUM(amount) ...",
  "truncated": false
}
```

**绝不把 `dataList` 放回 LLM 上下文。** 这是这个工具存在的全部意义。

列类型要一起返回，原因见 3.4.3：模型要自己写
`pd.read_csv(..., dtype=..., parse_dates=...)`。没有类型信息，它只能猜。

#### 3.4.3 落盘细节

- **格式改为 CSV（UTF-8，RFC 4180），只写这一个文件，不再配 sidecar。**
  这是对之前「用 Parquet」的修正，理由有三条：
  1. 默认上限 20,000 行，Parquet 的列裁剪、压缩、大表优势在这里基本用不上；
  2. Java 侧没有 Parquet writer。要写就得引入 `parquet-avro` + Hadoop，或 60MB 的
     DuckDB JDBC，只为了几 MB 的取数结果，代价和收益不成比例；
  3. CSV 在沙箱里 `pd.read_csv` 直接可用，人也能直接打开看。

  类型信息不落 sidecar，直接随 `get_data` 的返回值给模型（见 3.4.2 的 `columns[].type`）。
  模型读文件时自己写 `dtype` / `parse_dates`，不需要额外的元数据文件。

  **什么时候切回 Parquet**：单表稳定超过 5 万行，或者需要按列裁剪读取时。
  切换点只有 `GetDataTool` 里一个写文件的方法，模型侧的读法不受影响。

  **读取方式不封装**：CSV 就是普通文件，模型自己
  `pd.read_csv(...)`、用 DuckDB `SELECT * FROM 'xxx.csv'`、或者 `csv.DictReader` 逐行读都可以。
  数据上万行时，用 DuckDB 直接查文件比全量读进 pandas 更省内存（模板已装 duckdb）。
- 列顺序严格按 `columnList` 的返回顺序；空值写空字符串，可空性体现在工具返回的列类型里。
- 文件名：`outputPath` 给了就用（不是 `.csv` 结尾时补后缀）；以 `/` 结尾视为目录，
  自动命名；没给就用 `query-<yyyyMMdd-HHmmss>-<4位随机>.csv`。
- 路径必须落在会话工作区内：复用 `WorkspaceService.resolveWritablePath`，
  语义与 `workspace_write` 的 `path` 完全一致——相对路径按工作区根解析，
  绝对路径和 `..` 越界直接报错。
- 取数失败 / 空结果：返回失败 payload，不落空文件（避免模型读到空表还以为查询成功）。
- 本机写盘后**不需要主动推送**：下一次 `code_execution` 的 `reconcile()` 会按
  size+mtime 发现新文件并增量上传（这正是 A/B 要修的那条链路）。
- 同一个会话反复取数时，默认文件名带时间戳，不会互相覆盖；模型也可以显式传固定
  `outputPath` 来覆盖旧结果。

#### 3.4.4 行数上限：改成可配置，默认 20,000，硬顶 100,000

500 这个数最早是为了防「结果塞爆模型上下文」。但落盘方案里**数据根本不进上下文**，
只回路径和行列数，所以这条理由已经不成立。真正的约束变成了三个：

| 约束 | 500 行 | 20,000 行 | 100,000 行 |
| --- | --- | --- | --- |
| Java 堆（`List<Map>` 全量驻留） | 忽略不计 | 约 20-40MB | 约 100-200MB |
| CSV 体积（20 列估算） | ~50KB | ~4MB | ~40MB |
| 首次同步到 E2B（10Mbps） | 忽略 | 2-4 秒 | 30-40 秒 |
| 数据库侧 LIMIT | 500 | 20,000 | 100,000 |

所以：**不取消上限，改成有硬顶的配置项**。

- 新增配置 `autobots.data-query.max-result-rows`，默认 `20000`，启动时校验不大于 `100000`；
- `Nl2SqlQueryService` 里 `MAX_RESULT_ROWS` 常量换成配置值，
  `dataQueryExecutionPort.query(realSql, limit)`（`:196`）和兜底截断 `capResultRows`
  （`:213-217`）都用同一个值，不能一处改一处漏；
- `GetDataTool` 的 `maxRows` 默认取配置默认值；超过配置值**直接拒绝**并说明上限，
  不要静默截断；
- 上游返回行数等于上限时，返回体带 `truncated: true`。

**注意**：`data_analysis` 走的是同一条 NL2SQL 链路，这个配置一改它也一起变。
这不是副作用，是同一份能力；但要知会，别以为只影响新工具。

**为什么硬顶 100,000**：再大就不是「同步慢」的问题，而是 JDBC 把结果全量读进 JVM 的内存问题，
以及 400MB 单文件上限和 5 分钟上传的现实问题。真要做百万行，应该走「数据库侧聚合 + 分页拉取」，
不是调大这个数。

#### 3.4.5 Java 侧注册

- 新增 `Cute-agent-domain/.../runtime/tool/common/GetDataTool.java`，仿 `DataAnalysisTool` 的写法
  （`BaseTool` + `AgentContext`），但**不调远程服务**：
  1. `DataQueryResult` 列表 → 校验非空；
  2. 按 `columnList` 组装 CSV 行（字段含逗号/引号/换行的按 RFC 4180 转义）；
  3. 用 `WorkspaceService.resolveWritablePath(root, outputPath)` 落盘（只写 CSV）；
  4. 返回 3.4.2 的元数据 JSON。
- `AgentToolCollectionFactory` 在 `agentToolList.contains("get_data")` 时注册；
  并把 `get_data` 加进默认工具串（`application-dev.yml:242` 与 factory 内的默认值要一起改，
  注释里已说明「只改 yml 无效」）。
- `ToolObservationFormatter` 增加 `get_data` 的投影：只保留 `path/rows/columns/bytes/truncated`，
  不要把 `sql` 全量塞进观测（SQL 可能很长，按需截断到 300 字符）。
- 登记产物：把落盘的 CSV 用 `context.registerGeneratedArtifact(...)` 登记成 `File`，
  这样前端能预览/下载，replay 也能还原。
- `dataAgent` 模式（`outputStyle == "dataAgent"`）**不加** `get_data`，它已经有 `data_analysis`；
  两者职责不同：一个是「查完落盘给代码用」，一个是「查完直接给结论」。

#### 3.4.6 工具描述要改的一处旧文案

`CodeExecutionTool.getDescription()` 现在写着「上一次脚本定义或 import 的变量、函数、模块状态会保留到下一次调用」。
这在 E2B 上只是缓存命中，不是保证（见 1.4）。本期改成：

> 同会话会复用沙箱，短间隔内变量通常还在，但不保证（空闲 20 分钟、沙箱回收都会丢）。
> 跨轮使用时，不确定就重新 `pd.read_csv(...)`；确定要复用就加 `try/except NameError` 兜底。

### 3.5 E：把分析能力沉淀成 skill（不注入全局）

#### 3.5.1 为什么不注入

最初的想法是「在 bootstrap 里 exec 一段代码，把函数塞进全局变量」。想清楚后**不采用**，
理由是注入把「知识」藏进了运行时：

1. **算法需要说明书，函数不需要**。`insight` 有 7 种方法，
   什么时候用 `Trend`、什么时候用 `ChangePoint`、`measure_type` 怎么填，这些是判断力，
   得写在 `SKILL.md` 里。注入一堆裸函数，模型只能猜参数。
2. **版本化和可读性**。skill 是 git 里的文件，改完下一轮同步就生效；
   注入是 Python 服务里的字符串，改算法要动服务、还要考虑沙箱缓存。
3. **仓库已有成熟体系**。frontmatter、按用户启用/禁用、渐进披露、skill 目录隔离，
   全都现成，没必要另造一套「分析函数注入协议」。
4. **本地后端也能用**。bash 在本地用 junction 把 `runtime/skills` 挂进工作区，
   skill 方案天然兼容；注入则要写两套。
5. **不污染每个沙箱的全局命名空间**。注入的函数会跟着每次执行走，
   哪怕这次只是画个图。

所以：**算法和用法沉淀成 `data-analysis` skill，模型用之前先读 SKILL.md，再 import 脚本。**

#### 3.5.2 能力边界没有变：`get_data` 仍然只能是 Java 工具

| 能力 | 放在哪 | 原因 |
| --- | --- | --- |
| `get_data(query)` | Java 工具（3.4） | 要访问 `localhost:8100`，云端沙箱到不了 |
| `insight(...)` | skill 脚本 | pandas + scipy，7 种统计方法，是唯一需要封装的算法 |
| 读 CSV / 算占比 / 存结论 | 不封装 | `pd.read_csv` / `groupby` / `Path.write_text` 都是通用能力，模型自己写更灵活 |
| `final_answer(...)` | 不提供 | 它是 smolagents 编排的终止信号，在代码执行里没有意义 |

整条链路：

```text
Java get_data  →  本机工作区生成 xxx.csv
                    ↓（下一次 code_execution 自动同步）
沙箱 pd.read_csv("xxx.csv") → 模型自己 groupby/算占比 → insight(...) → 结论
```

#### 3.5.3 skill 目录结构

```text
runtime/skills/data-analysis/
    SKILL.md                      # 何时用、参数怎么填、开场代码
    scripts/cute_analysis.py      # 只暴露 insight
    references/insight-methods.md # 7 种洞察的适用条件（可选，按需读）
```

`SKILL.md` 要有三部分：

1. frontmatter：`name: data-analysis`、`description` 写清「取数落盘后做占比/排名/增长、
   极值/归因/趋势/拐点/相关性分析」；
2. 固定的开场代码（模型照抄即可）：

   ```python
   import sys
   sys.path.insert(0, "skills/data-analysis/scripts")
   from cute_analysis import insight
   ```

3. 每种洞察方法适合什么数据、`measure_type` 怎么选、什么情况下不要用。

**skill 只装算法，不装读取、聚合和存储**：CSV 用 `pd.read_csv` / DuckDB 读，
占比、排名、增长这些 `groupby` 一行就写完，结论用 `Path(...).write_text(...)` 或直接写进回答。
`insight` 自己会按 `breakdown` 再聚合一次（`SiblingGroup.get_data()`），
所以传原始明细行也行，不需要先手工汇总。

**为什么固定成「sys.path + import」这一种写法**

- 沙箱是持久内核，`import` 进来的函数能跨语句、跨调用复用；`runpy.run_path(...)`
  执行完就丢命名空间，`subprocess` 更是独立进程，拿不到内存里的 DataFrame。
- Python 默认只搜当前目录和已安装包，不会自动进 `scripts/` 子目录，
  所以必须先 `sys.path.insert`，否则就是 `ModuleNotFoundError`。
- 路径是相对**会话工作区**的，这就是 skill 必须落在
  `workspace/skills/<name>/scripts/` 的原因（见 3.5.5）。
- 用 `insert(0, ...)` 是为了让 skill 里的文件优先命中；因此 `scripts/` 里**不要放**
  与标准库同名的文件（`json.py`、`types.py` 之类），否则会遮蔽标准库。
- `sys.path` 的修改只对当前内核生效；沙箱重建会丢，所以每段脚本都重复这三行，
  不要指望「上一次加过了」。

**对推送的硬约束**

- 代码里要出现**字面量** `skills/data-analysis/scripts`，3.5.5 的自动检测才抓得到；
- 模型如果把路径拼成变量（`f"skills/{name}/scripts"`），就必须用
  `skills: ["data-analysis"]` 显式声明，否则文件不会被推上去。

#### 3.5.4 算法仍然只有一份

现在 `DataTransTool.forward` / `InsightTool.forward` 的算法写在 `analysis_tool.py` 的
`smolagents.Tool` 子类里，直接搬进沙箱会把 `smolagents` 一起带进去（模板里没有）。

做法：

1. 新增 `cute-tool/cute_tool/tool/analysis_component/analysis_ops.py`：
   - `transform_data(df, column, measure, measure_type, trans_type)`
   - `analyze(df, breakdown, measure, measure_type, analysis_method)`

   注意：`transform_data` 只为 `auto_analysis` 的 `DataTransTool` 保留，
   **不进 skill**。模型自己做占比/排名本来就更灵活，没必要替它写。
2. `DataTransTool.forward` / `InsightTool.forward` 改成调用它，`auto_analysis` 行为不变。
3. `data_model.py` / `insights.py` 去掉对 `cute_tool`、`loguru` 的硬依赖
   （`try: ... except ImportError:` 兜底），这样 skill 目录里可以直接放这两个文件。
4. skill 里的 `cute_analysis.py` **只 re-export `analyze` 并改名 `insight`**，
   不复制算法，避免以后两份实现漂移。
5. 因为模型现在自己写 pandas 做前置处理，`insight` 入口要补输入校验：
   `breakdown` / `measure` 列必须存在、`measure` 必须是数值列且无 NaN、
   `Trend` / `ChangePoint` 的时间列要能转 `datetime`。缺什么就报什么，
   不要让它变成一个难懂的 `KeyError`。

#### 3.5.5 `code_execution` 的 skill 推送设计

先把事实说准：

- **读 SKILL.md 不受影响**。模型用的是 Java 的 `skill_view(name, file_path)`，
  它从 `runtime/skills` 直接读库，根本不经过沙箱（`SkillViewTool`）。
- **缺的只是「运行脚本时文件不在沙箱里」**。`direct_code_execution` 完全没接 skill，
  它的快照还显式 `skip_top={"input","skills"}`（`:113`、`:154`）。

**bash 现在的做法（可以直接照抄）**

1. `_SKILL_PATH_RE` 从命令文本里抓 `skills/<name>`（`bash_sandbox.py:66`）；
2. 和「库里已启用的 skill」求交集（`_resolve_skills_to_push`，`:93`）；
3. `_e2b_push_skills_incremental` 只推这些包，按文件增量（`:704`）；
4. 推完 `record_uploaded(...)` 把 skills 写进 manifest（`:631`），下次同沙箱直接跳过。

**code_execution 按同一模型改**

- `run_code` 之前算一次要推的包：

  ```python
  names = set(request.skills or []) | set(resolve_skills_to_push(source, lib_root, disabled))
  push_skills_incremental(
      sandbox, lib_root, remote_root, disabled, uploaded, only_names=names
  )
  ```

- `uploaded` 取 `mirror.local_state()`（和 bash 一样），skills 记录在 manifest 里，
  所以**第一次推过的 skill，后续调用是 no-op**，只有改过才重传；
- 新增可选入参 `skills: ["data-analysis"]`，给「源码里动态拼路径」的情况兜底；
- 源码引用了 `skills/<name>`、但库里没有或被禁用 → 直接报 `SKILL_NOT_FOUND` 并列出可用名，
  不要静默跳过；
- 推整个 skill 目录（含 SKILL.md）。几 KB，和 bash 保持一致，省得两套语义。

**模型侧的两种写法**

```python
# 写法一：静态路径，能被自动检测
sys.path.insert(0, "skills/data-analysis/scripts")
from cute_analysis import insight
```

```json
// 写法二：动态拼路径时，显式声明
{"source": "...", "skills": ["data-analysis"]}
```

#### 3.5.6 skill 在沙箱里的生命周期

- **不会被删**。push 只写不删（`_e2b_push_skills_incremental` 没有 remove 分支）；
  bash 的写回 `_e2b_incremental_sync_skills`（`:833`）也只拉不删。
- 落点是 `/home/user/workspace/sessions/<sessionId>/skills/<name>/...`，
  属于沙箱文件系统，不是临时目录。
- 同一个 owner 沙箱在 `_live` 缓存里，`release` 只是释放租约、pause 保留磁盘，
  所以后续调用直接能用。
- 沙箱被回收或 generation 变化 → 磁盘没了，manifest 失效 → 下次用到时自动重推，
  不需要手工清理。
- `resetWorkspace=true` 只清 `input/`、`output/`、`__last_source__.py`
  （`direct_code_execution.py:303-311`），**不动 skills**。
- 会话之间按 sessionId 隔离：A 会话推过的 skill，B 会话目录里看不到，需要各自推。

**一个不对称，本期接受**：bash 会把沙箱里改过的 `skills/**` 写回库，
`code_execution` 不做写回。也就是说模型在代码里改 skill 不会污染全局库，
要改 skill 走 bash 或管理后台。这个对分析脚本是好事，不用为了对称再加一条回写链路。

#### 3.5.7 模型侧用法与验收

模型看到 skills 列表里的 `data-analysis`，读一次 `SKILL.md`，然后写：

```python
import sys
sys.path.insert(0, "skills/data-analysis/scripts")
from cute_analysis import insight

df = pd.read_csv("sales/channel-30d.csv", parse_dates=["dt"])
share = df.groupby("channel")["amount"].sum()
share = share.div(share.sum()).reset_index(name="share")
print(insight(share, "channel", "share", "ratio", "OutstandingFirst"))
share.plot.bar(x="channel", y="share")
plt.savefig("channel-share.png")
```

开头这三行是**固定开场**，模型不要改写：改成动态拼路径，自动检测就抓不到，
必须改用 `skills: ["data-analysis"]` 显式声明。路径写错或文件没推上去时，
报错是 `ModuleNotFoundError: No module named 'cute_analysis'`。

读文件的方式随数据量选，skill 不管这一层：

```python
# 小结果：pandas，类型按 get_data 返回的 columns[].type 指定
import pandas as pd
df = pd.read_csv("sales/channel-30d.csv", parse_dates=["dt"])

# 上万行：直接查文件，不用全量进内存
import duckdb
df = duckdb.sql("SELECT channel, SUM(amount) AS amount FROM 'sales/channel-30d.csv' GROUP BY 1").df()
```

`insight` 接收的是 DataFrame，不关心它是怎么读进来的，也不要求先聚合
（`SiblingGroup.get_data()` 会按 `breakdown` 自己聚合）。

跨轮复用变量时按 1.4 的防御式写法（`try/except NameError` 兜底），不要裸用上一轮的 `df`；
如果 `get_data` 用同一个 `outputPath` 覆盖了文件，内存里的旧 `df` 已经过期，必须重读。

验收：

- 新会话第一次直接 `code_execution` 就能 import（证明 3.5.5 的推送生效了）；
- 7 种洞察结果与 `auto_analysis` 现有实现一致；
- 图片等产物能同步回本机；
- skill 被禁用时脚本明确报 `ModuleNotFoundError`，不静默降级成别的行为。

依赖：E2B 模板已有 `pandas` / `numpy` / `scipy`；`pydantic` 需先验证，
缺失就加进 `template.py` 的 `_PIP_PACKAGES`。

## 4. 实施步骤

> 实施记录（2026-11-25）：Phase 1–6 已落地。
> 真实 E2B smoke 通过：`data-analysis` skill 自动推送后可 `import`，模板内 `pydantic 2.14.3` 可用。
> 未做项：50MB 工作区改前/改后耗时对比（需要稳定样本，未在本轮采集）。
>
> 同一日追加决策：`data_analysis` 停止挂载，类与账本输出暂时保留；
> `dataAgent` 改为 `get_data` + `code_execution`；`data-analyst` 子 Agent 白名单同步换成 `get_data`。
> skill 里只保留 `insight`，读 CSV 由模型自由写 pandas，不封装 `load_data` / `transform_data`。

### Phase 1：A 指纹去哈希（独立可上线）

- [x] `e2b_session_sync.py`：`snapshot_local_files(include_hash=False)` + `E2B_SYNC_HASH_ON_MISMATCH`
- [x] `_same_fingerprint()` 替换 `_push_local_changes` 的直接相等比较
- [x] `_remote_matches_local()` 改为按需读本地文件算哈希
- [x] `record_uploaded()` 不再写哈希
- [x] `tests/test_e2b_session_sync.py`、`tests/test_workspace_mirror.py` 补用例

验证：同一工作区连续两次 `reconcile()`，第二次 `uploaded == 0`；
spy 断言「mtime 未变时没有调用 `file_sha256`」。

### Phase 2：B 合并快照

- [x] 用 `result.downloaded` / `result.deleted_local` 判断是否需要重算本地快照
- [x] `reconcile()` 删除三处重复快照，按 3.2 复用
- [x] 用单测 spy 统计快照次数（替代 debug 计数日志）

验证：单测里用 spy 统计 `snapshot_local_files` / `snapshot_remote_files` 调用次数，
无变更场景必须 ≤2 / ≤2；有远端下载或删除的场景允许各多 1 次。

### Phase 3：C 上限 400MB + 显式失败

- [x] `_DEFAULT_MAX_FILE_BYTES` → 400MB
- [x] `cute-tool/.env` / `.env_template` 增加 `E2B_SYNC_MAX_FILE_BYTES=419430400`
- [x] 超限抛 `WORKSPACE_FILE_TOO_LARGE`（含路径/大小/上限/建议）
- [x] 删除 `skipped_large_files` 全链路 + Java `ToolObservationFormatter` 分支

验证：单测用 2MB 文件 + 1MB 上限，断言文案包含文件名、实际大小、上限和「split」；
未额外创建 401MB 样本。

### Phase 4：D `get_data`（Java 进程内）

- [x] `DataAgentQueryService` 增加 `apiChatQueryStrict`，实现不复用 `apiChatQuery` 的吞异常逻辑
- [x] `CuteRuntimeDependencies` 增加 `dataAgentQueryService`；`CuteRuntimeAutoConfiguration` 注入
- [x] `MAX_RESULT_ROWS` 改成配置项（默认 20000、硬顶 100000），两处截断共用同一个值
- [x] 新增 `GetDataTool.java`：取数 → 写 CSV → 返回元数据（含列类型）
- [x] factory 注册 + 默认工具串（`application-dev.yml` / `application-prod.yml` 同步改）
- [x] `ToolObservationFormatter` 增加 `get_data` 投影
- [x] `AgentToolCollectionFactoryTest` 补注册与 schema 用例

验证：在真实会话里让 Agent「查一下最近 30 天各渠道销售额」，然后紧接着调 `code_execution`
执行 `pd.read_csv('xxx.csv').head()`，能读到同一份数据；两次调用之间没有任何手工上传。

### Phase 5：E `data-analysis` skill

- [x] 抽 `analysis_component/analysis_ops.py`，`DataTransTool` / `InsightTool` 改为复用它
- [x] `data_model.py` / `insights.py` 去 `cute_tool` / `loguru` 硬依赖（import 兜底）
- [x] 新增 `runtime/skills/data-analysis/`：`SKILL.md` + `scripts/cute_analysis.py`（只 re-export）
- [x] `SKILL.md` 写入固定开场（`sys.path.insert` + `from cute_analysis import insight`）
- [x] 抽 `cute-tool/cute_tool/tool/e2b_skill_sync.py`：`resolve_skill_names` / `push_skills_incremental`
- [x] `CodeExecutionRequest` 增加可选 `skills`；源码 `skills/<name>` 自动识别作为主路径
- [x] `E2BPythonSandboxExecutor.execute()` 在 `run_code` 前推 skill，未知 skill 报 `SKILL_NOT_FOUND`
- [x] 验证模板 pydantic：真实沙箱内为 `2.14.3`；`template.py` 仍显式加入 `pydantic` 兜底

验证：3.5.7 的验收脚本在真实 E2B 沙箱里一次跑通（**新会话第一次直接 code_execution**），
图片等产物能同步回本机。

### Phase 6：回归

- [x] `cute-tool/` 下 E2B 同步 / 镜像 / 后端 / skill / analysis 测试共 108 项通过
- [x] `mvn` 侧 `ToolObservationFormatterTest`、`AgentToolCollectionFactoryTest`、`GetDataToolTest`、`CodeExecutionTool*Test` 通过
- [x] 真实 E2B skill smoke：新会话首次 `code_execution` import `cute_analysis` 成功
- [ ] 50MB 工作区改前/改后同步耗时对比（未采集）

## 5. 测试计划

| 层级 | 用例 | 断言 |
| --- | --- | --- |
| 单测 | mtime 未变、内容未变 | 不计算 sha256，`uploaded` 为空 |
| 单测 | 旧 manifest 带哈希 + 新快照不带哈希 | 不触发重传 |
| 单测 | 本地与远端内容一致但哈希为空 | 不报冲突 |
| 单测 | 401MB 文件 | 抛 `WORKSPACE_FILE_TOO_LARGE`，文案含路径与上限 |
| 单测 | 无远端改动的 `reconcile()` | 本地快照 ≤2 次、远端 ≤2 次 |
| 单测 | `get_data` 空结果 / 请求失败 | 返回失败 payload，不落文件 |
| 单测 | `get_data` 的 `outputPath` 越界 | 拒绝，不写工作区外 |
| 单测 | `outputPath` 传绝对路径 / 含 `..` | 拒绝，错误信息说明只接受工作区相对路径 |
| 单测 | `outputPath` 以 `/` 结尾 | 视为目录，自动生成文件名并落在该目录 |
| 单测 | `get_data` 的 `maxRows` 超过配置上限 | 拒绝并说明上限，不静默截断 |
| 单测 | 配置上限 > 100000 | 启动失败或回落硬顶，并打警告 |
| 单测 | 查询返回行数 = 配置上限 | 返回 `truncated: true` |
| Java | factory 注册 | `get_data` 在 `getToolMap()` 中，schema 正确 |
| 单测 | `analysis_ops` 与旧 Tool 行为对齐 | `transform_data`（仍供 auto_analysis）与 7 种洞察结果一致 |
| 单测 | `insight` 输入缺列 / measure 有 NaN / 时间列不可转 | 返回可读错误，不是 `KeyError` |
| 单测 | 源码含 `skills/data-analysis` | `push` 被调用一次，目录结构完整 |
| 单测 | `SKILL.md` 开场代码 | 含 `skills/data-analysis/scripts` 字面量与 `insight` |
| 单测 | 源码含动态路径 + `skills: ["data-analysis"]` | 显式声明时同样推送 |
| 单测 | 源码引用不存在的 skill | 报 `SKILL_NOT_FOUND`，列出可用名 |
| 单测 | 连续两次执行同一 skill | 第二次上传 0 个文件（manifest 命中） |
| 手工 | 50MB CSV 工作区连调 3 次 `code_execution` | 第 2、3 次同步耗时可忽略；日志无全量哈希 |
| 手工 | `get_data` → `code_execution` 读 CSV | 数据一致，行数/列名与返回元数据一致 |
| 手工 | 沙箱重建后再 import skill 脚本 | 仍可用（skill 同步按 generation 重放） |
| 手工 | 禁用 `data-analysis` skill | 脚本报 `ModuleNotFoundError`，不静默降级 |

## 6. 风险与权衡

1. **mtime 伪造会漏检**（A 的固有代价）。默认接受；需要时开 `E2B_SYNC_HASH_ON_MISMATCH=true`。
2. **首次升级会多一次扫描**。旧 manifest 与新快照混合时，如果没有 `_same_fingerprint()` 兜底，
   会把所有文件当成「变了」重传一遍；这是必须在 Phase 1 一起做的原因。
3. **400MB 上传可能超时**。10Mbps 上行约 5 分半，接近 `readTimeoutSeconds=660` 的边界。
   如果实测经常超时，再考虑调超时或回到「不超过 100MB 更稳」的策略，不要直接上分片。
4. **行数上限调大后的真实成本**：20,000 行对堆和上传都还能接受；到 100,000 行时
   CSV 可能 40MB、上传 30-40 秒、Java 堆 100-200MB。并发多个会话同时取大结果时要盯内存。
   这是「默认 20,000」而不是「默认 100,000」的原因。
5. **`data_analysis` 也会跟着变**：上限配置是共享的，放开后 `data_analysis` 的结果集也会变大，
   要确认它的下游（SSE 推送、前端渲染）扛得住。
6. **CSV 而不是 Parquet**：20,000 行以内没有区别；再往上 CSV 的体积和类型问题会先暴露，
   所以切换触发条件写在 3.4.3，不要等到出问题再临时换。
7. **skill 的发现成本**：模型要先读 SKILL.md 才知道怎么 import，多一次工具调用。
   这是用「可读、可版本化」换来的，和仓库其它 skill 的行为一致。
8. **skill 可被用户禁用**：禁用后脚本会报 `ModuleNotFoundError`。要么把 `data-analysis`
   设为默认启用，要么在 `code_execution` 描述里写「仅当 skills 中存在 data-analysis 时可用」。
9. **算法漂移**：`analysis_ops.py` 成为唯一实现后，`auto_analysis` 与 skill 必须走同一份；
   如果有人在 `analysis_tool.py` 里直接改算法，两边就会不一致，测试要卡住这一点。
10. **变量不保留**：任何依赖「上一轮 df 还在」的提示词或脚本都会间歇性失败。
   本期通过工具文案把这条约束显式化。
11. **模型自由写 pandas 的口径风险**：占比按 sum 还是 max、要不要先过滤，
    这些现在由模型决定，`insight` 只能保证“拿到什么数据就算什么”。
    缓解手段是 SKILL.md 写清输入契约 + `insight` 做输入校验，
    但不要指望封装能替模型做业务判断——封装 `transform` 也防不住它绕过。

## 7. 范围边界

- 不改 `UserSandboxManager` 的 acquire/release、pause、hold、idle compact。
- 不改 `bash` 的功能行为（哈希开关只是少算哈希，同步结果不变）。
- 不改 workspace 权限模型、`resolveWritablePath`、`ToolArtifactSource` 登记方式。
- 本期把 `data_analysis` 从装配中摘除，但**不删除类与账本输出**；`dataAgent` 改为 `get_data` +
  `code_execution`。旧的 `code_interpreter` 与全自动数据分析 Agent 同样只停止装配，代码保留。
- 不改 NL2SQL 的 SQL 生成与只读门禁；行数上限只做配置化，不做无上限。
- 不新增数据库表；环境变量只动两个：新增 `E2B_SYNC_HASH_ON_MISMATCH`，把已存在的
  `E2B_SYNC_MAX_FILE_BYTES` 从「未设置」改为显式 `419430400`。
- 新增一个应用配置 `autobots.data-query.max-result-rows`（默认 20000，硬顶 100000）。
- `docs/` 不进 Git，本文档不提交。

## 8. 关键文件索引

| 文件 | 作用 |
| --- | --- |
| `cute-tool/cute_tool/tool/e2b_session_sync.py` | A/B/C 的主战场（指纹、快照、推送、manifest） |
| `cute-tool/cute_tool/tool/e2b_sandbox_backend.py` | 一次执行的编排（reconcile → run_code → apply） |
| `cute-tool/cute_tool/tool/direct_code_execution.py` | `_workspace_path()` / `code_execution` 入口 |
| `cute-tool/cute_tool/tool/analysis_component/analysis_ops.py` | 新增：沙箱与 auto_analysis 共用的纯函数 |
| `cute-tool/cute_tool/tool/analysis_component/insights.py` | 7 种洞察算法（去 `cute_tool` 硬依赖） |
| `cute-tool/cute_tool/tool/analysis_component/data_model.py` | DataFrame/指标模型（去 `cute_tool` 硬依赖） |
| `cute-tool/cute_tool/tool/e2b_skill_sync.py` | 新增：bash 与 code executor 共用的 skill 同步 |
| `runtime/skills/data-analysis/SKILL.md` | 新增：何时用、参数怎么填、开场代码 |
| `runtime/skills/data-analysis/scripts/cute_analysis.py` | 新增：只导出 `insight` |
| `Cute-agent-domain/.../rag/DataAgentQueryService.java` | 新增 `apiChatQueryStrict` |
| `Cute-agent-domain/.../tool/common/CodeExecutionTool.java` | Java 侧调用与超时配置 |
| `Cute-agent-domain/.../tool/common/GetDataTool.java` | 新增：进程内取数 + 落盘 |
| `Cute-agent-domain/.../tool/factory/AgentToolCollectionFactory.java` | `get_data` 注册位置 |
| `Cute-agent-app/.../config/cute/CuteRuntimeAutoConfiguration.java` | 装配 `dataAgentQueryService` |
| `Cute-agent-domain/.../tool/ToolObservationFormatter.java` | 观测投影（含待删除的 skippedLargeFiles 分支） |
| `Cute-agent-domain/.../rag/Nl2SqlQueryService.java` | 行数上限的读取与兜底截断 |
