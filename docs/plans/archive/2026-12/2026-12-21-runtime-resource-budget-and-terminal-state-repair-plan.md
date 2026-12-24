---
title: 运行期资源预算、有界输入与终态正确性根治计划
type: plan
status: active
owner: wwz
created: 2026-12-21
last_reviewed: 2026-12-21
scope: cute-tool + domain + case + trigger + app + ui + db + docs
supersedes:
superseded_by:
---

# 运行期资源预算、有界输入与终态正确性根治计划

> 2026-12-22 核查确认已实现/已被后续重构覆盖（文档状态未回填），归档。 尾巴：数据库迁移自动执行器未做（仍手动执行），子 Agent 累计配额未做（费用闸门已由共享 RunBudget 承担）。

日期：2026-12-21
改造范围：`cute-tool`、`Cute-agent-domain`、`Cute-agent-case`、`Cute-agent-trigger`、`Cute-agent-app`、`ui`、`db`、`docs`

关联文档：

- `docs/reference/tool-observation-and-output-budget-contract.md`（工具预算现状）
- `docs/reference/tool-contract.md`（工具契约与 `resultBudget`）
- `docs/architecture/runtime/subagent-spawn.md`（子 Agent 派发）
- `docs/reference/event-catalog.md`（事件网关与重放）
- `docs/architecture/workspace-and-artifacts.md`（工作区与产物）

## 0. 一句话

这批问题不是二十个独立 bug，而是四个系统性缺口的外溢：

1. **没有 run 级总预算** —— 所以子 Agent、媒体、上下文、Shell 输出都可以无界增长；
2. **外部输入没有统一的有界读取** —— 所以 HTTP、WebHook、文件同步各自裸读内存/磁盘；
3. **终态写入不是 CAS** —— 所以并发重试、多实例、外部 kill 都能把「真实结果」写成「假的成功」或「永久卡住」；
4. **契约变更没有兼容期** —— 所以升级即坏，且没有自动迁移执行器兜底。

本计划按「先止血、再修终态、最后补兼容」推进，**不做逐条打补丁**。

## 1. 已核实的问题清单

以下每条都在当前工作区代码里核对过，附证据位置。标「✅ 已修」的只做回归保护，不重复改。

| ID | 问题 | 严重度 | 证据 |
|---|---|---|---|
| R1 | `RunBudget` 生产链路从未挂载，run 级 token 上限完全不生效 | **P0** | `RunBudget.create(...)` 仅出现在测试与评测 CLI；`AgentContext.setRunBudget` 只有定义无调用方 |
| R2 | 子 Agent 累计配额被移除，只剩深度 2 + 同树存活 10，串行 spawn 无费用闸门 | **P0** | `SubAgentTreeLimits.java:13-14` |
| R3 | `maxModelBytes` 按字符数计量，中文实际入模量可达名义值 3 倍 | **P0** | `ToolObservationBudget.java:94` 用 `observation.length()` |
| R4 | 媒体只有单块 10MB、最多 8 块，无总量预算，单次工具结果可带约 80MB base64 | **P0** | `ToolObservationBudget.java:45-46` |
| R5 | `web_fetch` 已有 2MB 上限，但 `document_fetch` 三个 provider 仍全量 `response.text()` | **P0** | `web_fetcher.py:44`；`mcp_fetch.py:64`、`jina_reader.py:66`、`exa_contents.py:71` |
| R6 | Shell `buffer` 只增不截，`transcript` 才有 1MB 截断；日志洪流可 OOM | **P0** | `shell_session.py:342`、`:388-394` |
| R7 | skill 回写用 `mkstemp`（0600）再 `os.replace`，执行位被一并覆盖；下载前无大小上限 | **P0** | `e2b_session_sync.py:825`、`:491` |
| R8 | WebHook 用 `@RequestBody String`，验签前整个 body 已进内存，无请求体上限 | **P0** | `ExternalWebhookController.java:44` |
| R9 | 文件监听防抖每次事件都重置 150ms，持续写入时永不 flush；`pendingPaths` 无界 | **P1** | `LocalFsWorkspaceFileWatcher.java:319-327`、`:573` |
| R10 | 控制标记清洗未闭合块整段扣留且无上限；每次调用编译 8 个正则 | **P1** | `LlmControlTagSanitizer.java:77`、`:176-177` |
| R11 | `reopenForRetry` 允许 `RECEIVED → RECEIVED`，并发 retry 双双处理；换 eventId 重试旧行永卡 `RECEIVED` | **P1** | `external_event_mapper.xml` 的 `reopenForRetry` |
| R12 | `exec_command` 的 `cwd` 全链路透传并回显，但 `_start_pipe` 固定用 `remote_root` | **P1** | `ExecCommandTool.java:132`；`shell_session.py:1178` |
| R13 | pipe 模式取不到退出码默认 0，被外部 kill 时报成功 | **P1** | `shell_session.py:1501` |
| R14 | 扫码先 `onActivated` 再 `finish(COMPLETED)`，激活异常导致任务永卡 `PENDING` | **P1** | `ChannelBindingQrService.java:97-104` |
| R15 | `WorkspaceWatchRegistry.fanOut` 在锁外迭代普通 `LinkedHashSet`；`subscribe` 失败留僵尸监听；注册持全局锁做 FS IO | **P1** | `WorkspaceWatchRegistry.java:158`、`:69-73` |
| R16 | 结算看门狗仅按 `bootId` 区分，多实例时会把别的实例刚跑完的 run 写成「服务重启中断」 | **P1** | `RunSettlementWatchdog.java:110-118` |
| R17 | `run_sql` CSV 文件名只到秒，并行子 Agent 同秒覆盖 | **P1** | `RunSqlTool.java:62-63`、`:345` |
| R18 | 同会话同文案 24h 内静默 `return`，无提示；本地 pending 账本无容量上限 | **P1** | `pendingCommandRegistry.ts:17`、`:75` |
| R19 | code-mode 失败数被 20 条上限截断，`count()` 返回截断值冒充总数 | **P2** | `CodeModeFailureCollector.java:20` |
| R20 | 标题迁移把历史手动标题一律标成 `first_input`，AI 可覆盖 | **P2** | `20261214_session_title_source.sql` |
| R21 | 迁移非幂等 + 双目录（42 + 23 个文件）+ 无自动执行器 | **P2** | `db/migrations`、`Cute-agent-app/src/main/resources/db/migrations`；pom 无 Flyway/Liquibase |
| R22 | TaskStop 删掉 `agent_id → task_id` 别名，旧会话调用直接失败 | **P2** | `75f213a2a` |
| R23 | 精选 replay 端点被直接替换为 `rows`，旧前端缓存 404 | **P2** | `841276bdc` |
| R24 | `ModelContent.fromJson` 对非数组脏数据直接抛异常，整会话重放中断 | **P2** | `ModelContent.java:133` |
| R25 | 正文里字面写 `[Image #1]` 但无附件时被拒 | **P2** | `AssetPlaceholderExpander.java:54` 起 |
| R26 | MCP 纯中文工具名回退成 `hashCode()` 36 进制，可能碰撞；截断 64 后无去重 | **P2** | `McpToolNamePolicy.java:36` |
| R27 | Nonce 缓存不分来源、不过期，少于 4096 条永不清理 | **P2** | `InternalEventSecurity.java:24`、`:150-155` |
| R28 | autogen 文件名只有 4 位 hex，同秒批量产物碰撞 | **P2** | `FileArtifactUploader.java:103-105` |
| R29 | 一次性修复工具无事务，中途失败留残缺投影且重跑跳过 | **P2** | `db/repair/RepairHistoricalRuns.java`（无 `setAutoCommit(false)`） |
| R30 | `docread` 已退役但 `paths.py` 仍在 import 时建家目录 | **P2** | `docread/service.py:75`；`util/file_paths.py` 模块级 `mkdir` |
| R31 | OpenUI 同时打包 official + legacy spec（222KB + 112KB），不可渲染程序解析两遍 | **P3** | `ui/src/generated/openui/spec.json`、`spec-legacy.json`；`openUiValidation.ts` |
| R32 | 能力重试调度器先 `schedule` 再 `put`，并发时可能把已取消 future 留在 pending | **P3** | `BoundedCapabilityRetryScheduler.java` |
| R33 | bsk 窗口关闭时 `stopped_session_ids` 为空与字段缺失走同一回退，可能误杀同名窗口 | **P3** | `BskCliRelay.java:646-656` |
| R34 | WebFetch 描述已改 `exec_command` | ✅ 已修 | `WebFetchTool.java:877-890` |

## 2. 目标、非目标与成功标准

### 2.1 目标

1. 任意一次 run（含其全部子 Agent）都有**可配置的 token / 工具调用 / 墙钟上限**，超限走已有收尾语义而不是硬中断。
2. 所有外部输入（HTTP 响应、WebHook body、Shell 输出、远端文件、Skill 包）都有**明确上限**，超限产生可识别错误而不是 OOM。
3. 所有终态写入都是**条件更新**，并发、多实例、进程死亡都不能写出与事实不符的状态。
4. 已发生的契约变更补上**兼容期**，升级不必前后端同版本上线。
5. 迁移收敛为**单一目录 + 自动执行器 + 启动校验**。

### 2.2 非目标

- 不改工具名、工具描述、入参 schema（TaskStop 是「恢复旧别名」，不是再改一次契约）。
- 不重写 `ToolObservationFormatter` 的投影逻辑，只在预算层加约束。
- 不引入新的前端状态管理库，不重做时间线渲染。
- 不处理 `docs/architecture/known-drift.md` 里已登记的历史漂移。
- 不新增 `docs/` 之外的平行文档索引。

### 2.3 成功标准

| 编号 | 可验证结论 |
|---|---|
| SC1 | 新建 run 后 `context.getRunBudget() != null`，且子 Agent 与父 Agent 是同一个实例 |
| SC2 | 构造一个超预算 run，工具调用被拒绝、run 以 `BUDGET_EXHAUSTED` 收尾、已有证据保留 |
| SC3 | 中文 30,000 字符的工具结果不再进入模型通道；落盘信封的 `KB` 数与实际字节一致 |
| SC4 | 单次工具结果带 8×10MB 媒体时，模型通道媒体总量不超过配置上限 |
| SC5 | 2GB 响应、2GB WebHook body、`yes` 洪流、3GB 远端文件均返回可识别错误且进程存活 |
| SC6 | 两个并发 retry 同一 eventId，只有一个进入处理，另一个得到 `duplicate` |
| SC7 | `exec_command` 带 `cwd=src` 时，`pwd` 实际输出包含 `src`；解析失败返回明确错误 |
| SC8 | pipe 会话被外部 kill 时返回 `exitCode=null` + `status=unknown`，不报成功 |
| SC9 | 扫码成功后任务必达 `COMPLETED` 或 `FAILED`，不会停在 `PENDING` |
| SC10 | 并发注销 watcher 不再抛 `ConcurrentModificationException`；`subscribe` 失败不留监听 |
| SC11 | 双实例部署时，实例 B 的 run 不会被实例 A 写成 `SERVER_RESTART` |
| SC12 | 同秒两次 `run_sql` 产出两个不同 CSV，互不覆盖 |
| SC13 | 同文案在 pending 未对账时再次提交，界面出现明确提示而不是静默丢弃 |
| SC14 | 持续写入 10 秒，前端至少收到一次刷新 |
| SC15 | 模型输出未闭合控制块且长度超限时，正文在阈值处放行，不再永久停滞 |
| SC16 | 旧 `task_id` 调用 TaskStop 仍可用并打 deprecation 日志 |
| SC17 | 旧 `/replay` 端点仍返回 200（内部转调 `rows`） |
| SC18 | 一条 `model_content_json` 为非数组脏数据时，该条降级为空内容，会话仍能重放 |
| SC19 | 正文含 `[Image #1]` 但无附件时请求通过 |
| SC20 | 迁移在空库和已有库上各执行一次均成功，重复执行不报错 |
| SC21 | 历史手改标题迁移后为 `custom`，AI 不再覆盖 |
| SC22 | OpenUI legacy spec 不进入首屏 chunk |

## 3. 方案

### WP-01：把 RunBudget 真正挂到 run 上（R1、R2）

**根因**：预算对象写完了，但装配点没接线；子 Agent 只是「继承父的预算」，父为 null 时继承也是 null。

**改法**：

1. 在 `PrepareAgentContextAssembly.assemble(...)` 里，`AgentContext.builder()` 之后、`ExecutionLedgerRunSupport.initializeRun(...)` 之前，创建并挂载预算：
   - 从 `CuteRuntimeDependencies` 读配置（新增 `RunBudgetProperties`，前缀 `autobots.autoagent.run-budget`）；
   - 字段：`max-total-tokens`、`max-tool-calls`、`max-wall-seconds`、`max-steps`、`soft-ratio`、`enabled`；
   - `enabled=false` 或全部为 0 时保持 `null`，不改变既有行为（评测 CLI 继续自己创建）。
2. 子 Agent 不改代码：`SubAgentContextFactory` 已有 `.runBudget(parent.getRunBudget())`，父级有值即自动继承。
3. 树级费用闸门放在 `RuntimeBackgroundTaskRegistry` 的配额判定旁（`MAX_ALIVE_AGENTS_PER_TREE` 同处）：
   - 新增「每次 spawn 预扣 `minSpawnTokens`」；预扣失败直接返回 `TREE_BUDGET_EXHAUSTED`；
   - 预扣量在子 Agent 结算后按真实用量回补差额。
4. `RunBudget` 补两个方法：`tryReserveTokens(int)`、`releaseReservation(int)`，用 `AtomicInteger` 保证不超卖。
5. 预算耗尽语义复用现有 `claimFinalization`：`BaseAgent` 已实现「收尾轮」，只需确保 `hardExceededReason` 能被结算层读到并写进 `DialogueRunFinishRecord.errorCode`。

**文件**：

- `Cute-agent-domain/.../runtime/budget/RunBudget.java`（加预扣）
- `Cute-agent-domain/.../service/execute/support/PrepareAgentContextAssembly.java`（接线）
- `Cute-agent-app/.../config/cute/RunBudgetProperties.java`（新增）
- `Cute-agent-domain/.../runtime/tasklist/RuntimeBackgroundTaskRegistry.java`（树级预扣）
- `Cute-agent-domain/.../runtime/settlement/DefaultRunSettlementService.java`（写 `errorCode`）

**测试**：

- `RunBudgetFinalizationTest` 补「父有预算 → 子继承同一实例」；
- 新增 `RunBudgetWiringTest`：装配后 `context.getRunBudget() != null`；
- 新增 `SubAgentTreeBudgetTest`：预扣耗尽后 spawn 被拒，且不产生 `RuntimeBackgroundTask` 行。

**注意**：这是全批里唯一「默认行为会变」的改动。必须提供 `enabled` 开关与保守默认值（建议先 `max-total-tokens` 给一个远高于正常会话的值），并在文档里写清「超限是收尾不是报错」。

### WP-02：预算计量改字节 + 媒体总量（R3、R4）

**根因**：字段名是 Bytes，实现是 `String.length()`；媒体只限单块不限总量。

**改法**：

1. `ToolObservationBudget.apply(...)` 的判据改为 `observation.getBytes(UTF_8).length`；
   `truncateTextBlocks` 也按字节推进，避免按字符截断后仍超限。
2. `ToolResultBudgetPolicy` 增加 `maxMediaBytes`（默认 40MB）与 `maxMediaBlocks`（默认 8）；
   `boundMedia` 在单块校验之后再加一次累计校验，超出的块转 `[image omitted: total media budget]`。
3. 信封里的 `KB` 文案改用实际字节数，不再用 `length()/1024`。
4. 媒体总预算也要覆盖 `ModelContent` 里 `FileBlock.dataUrl` 的内联文件，不只 image/video。

**文件**：

- `Cute-agent-domain/.../runtime/tool/ToolObservationBudget.java`
- `Cute-agent-domain/.../runtime/tool/contract/ToolResultBudgetPolicy.java`
- `Cute-agent-domain/.../runtime/tool/contract/ToolContractRegistry.java`（补默认值）

**测试**：

- `ToolObservationBudgetTest` 补中文用例：30,000 字符中文必须落盘；
- 新增 `ToolObservationMediaBudgetTest`：9 块 10MB 媒体，模型通道总量 ≤ 配置值。

**兼容**：不改字段名（避免契约指纹变化），但在文档与注释里明确「按 UTF-8 字节」。

### WP-03：外部输入统一有界读取（R5、R6、R7、R8）

**根因**：每个入口各写各的，只有 `web_fetch` 做了上限。

**改法**：

1. **document_fetch 三个 provider**：抽一个 `_read_limited_text(response, max_bytes)`，先看 `Content-Length`，再流式读、超限抛 `RESPONSE_TOO_LARGE`；默认上限复用 `WEB_FETCH_MAX_RESPONSE_BYTES`，另加 `DOCUMENT_FETCH_MAX_RESPONSE_BYTES` 覆盖。
2. **WebHook**：新增 `WebhookBodySizeFilter`（`OncePerRequestFilter`），在进入 Controller 前按 `Content-Length` 拒绝超过 `autobots.event-gateway.max-body-bytes`（默认 256KB）的请求，返回 413；Controller 保留 `@RequestBody String` 但只在过滤通过后执行。
3. **Shell buffer**：把 `buffer` 改成与 `transcript` 一致的环形缓冲（保留头尾 + `truncated` 标记），上限取 `SHELL_MAX_BUFFER_BYTES`（默认 1MB）；`cursor` 语义改为「相对保留窗口」，`_response` 里的切片同步调整。
4. **Skill 回写**：`download_remote_file_to_path` 增加 `max_bytes` 参数，超限在写盘过程中中止并删除临时文件；`_e2b_incremental_sync_skills` 在下载前用 `item["size"]` 预检。
5. **权限位**：`mkstemp` 后、`os.replace` 前，把临时文件权限对齐目标文件原权限（若目标存在）或 `0o644`；POSIX 下用 `os.chmod`，Windows 上跳过。

**文件**：

- `cute-tool/cute_tool/tool/document_fetch/{mcp_fetch,jina_reader,exa_contents}.py`
- `cute-tool/cute_tool/tool/e2b_session_sync.py`
- `cute-tool/cute_tool/tool/bash_sandbox.py`（skill 下载预检）
- `cute-tool/cute_tool/tool/shell_session.py`
- `Cute-agent-trigger/.../http/events/WebhookBodySizeFilter.java`（新增）
- `Cute-agent-trigger/.../config/EventGatewayProperties.java`

**测试**：

- `cute-tool/tests/test_web_fetcher.py` 补 document_fetch 的 `RESPONSE_TOO_LARGE`；
- 新增 `test_shell_buffer_ring.py`：写入 5MB 后 `len(buffer) <= 1MB` 且头尾都在；
- 新增 `test_skill_sync_permissions.py`：可执行脚本同步后仍有执行位；
- `EventGatewayAdaptersTest` 补 413 用例。

### WP-04：事件重放改 CAS + 幂等键收敛（R11）

**根因**：`reopenForRetry` 的 `status IN ('FAILED','RECEIVED')` 对 `RECEIVED` 是空操作，等于没抢占；换 eventId 重试时旧行不会被关闭。

**改法**：

1. `ai_agent_external_event` 增加 `version BIGINT NOT NULL DEFAULT 0`；
2. `reopenForRetry` 改为：

```sql
UPDATE ai_agent_external_event
SET status = 'PROCESSING', version = version + 1, error_msg = NULL
WHERE event_id = #{eventId} AND deleted = 0
  AND status IN ('FAILED','RECEIVED') AND version = #{expectedVersion}
```

3. `ExternalEventPort` 增加 `Optional<ExternalEventRecord> claimForRetry(String eventId)`，内部「读 version → CAS → 失败重读一次」，返回空表示别人抢到。
4. `EventIngestApplicationService.claimExistingEvent` 改用 `claimForRetry`；抢不到直接返回 `duplicate`。
5. **幂等键收敛**：当 `(source, idempotencyKey)` 已存在但 `eventId` 不同时，把旧行标 `SUPERSEDED` 并记录 `superseded_by_event_id`，不再让旧行永卡 `RECEIVED`。
6. 新增 `PROCESSING` 状态常量，并补 `PROCESSING → ROUTED/IGNORED/FAILED` 的合法迁移；`PROCESSING` 超过 `processing-timeout` 由看门狗回收成 `FAILED`。

**文件**：

- `db/migrations/20261221_external_event_version_and_processing.sql`（新增）
- `Cute-agent-app/src/main/resources/mybatis/mapper/external_event_mapper.xml`
- `Cute-agent-infrastructure/.../events/MyBatisExternalEventPersistence.java`
- `Cute-agent-domain/.../runtime/events/{ExternalEventPort,ExternalEventRecord}.java`
- `Cute-agent-case/.../events/EventIngestApplicationService.java`

**测试**：

- `EventIngestApplicationServiceTest` 补「并发两次 retry 只有一次处理」；
- 新增 `ExternalEventReplayIdempotencyTest`：换 eventId 重试后旧行为 `SUPERSEDED`。

### WP-05：Shell cwd 与退出码（R12、R13）

**根因**：`cwd` 存进了 session 但没用于启动；退出码用 `getattr(..., 0)` 兜底。

**改法**：

1. `_start_pipe` / `_start_pty` 用 `_resolve_cwd(session, body.cwd)`：
   - 相对路径拼到 `remote_root` 下并 `normpath`；
   - 结果必须仍在 `remote_root` 内，否则抛 `SHELL_CWD_INVALID`；
   - 目录不存在时抛 `SHELL_CWD_NOT_FOUND`，不静默回落。
2. `session.cwd` 更新为解析后的绝对路径，`_response` 回显真实值。
3. `_read_pipe` 的退出码改为：

```python
result = getattr(session.handle, "_result", None)
exit_code = getattr(result, "exit_code", None) if result is not None else None
```

   为 `None` 时 `session.exit_code = None`、`session.command_status = COMMAND_UNKNOWN`，并在响应里带 `status="unknown"`。
4. Java 侧 `ShellSessionResult` 的 `exitCode` 改为 `Integer`（已可空），`ShellToolSupport.resultData` 输出 `exitCode: null` 而不是 0。
5. 前端工具卡对 `null` 显示「结果未知」，不显示绿色成功。

**文件**：

- `cute-tool/cute_tool/tool/shell_session.py`
- `Cute-agent-domain/.../tool/common/shell/session/{ShellSessionResult,ShellToolSupport}.java`
- `ui/src/components/Dialogue/tools/*`（终端卡状态）

**测试**：

- 新增 `test_shell_cwd.py`：`cwd=sub` 时 `pwd` 以 `/sub` 结尾；`cwd=../..` 被拒；
- 新增 `test_shell_exit_code.py`：模拟 kill 后 `exit_code is None`；
- `ExecCommandToolTest` 补 `exitCode` 为 null 的断言。

### WP-06：扫码激活顺序（R14）

**根因**：先激活再落完成态，激活异常被外层吞掉。

**改法**：

1. `pollOnce` 的 `COMPLETED` 分支改成：
   - 先 `finish(task, COMPLETED, bindingId, null)`；
   - 再在独立 try/catch 里 `activationListener.onActivated(...)`；
   - 激活失败时把任务改回 `PENDING` 并记 `error="连接重试中"`，由下一轮 `pollOnce` 重试激活（带最大重试次数）。
2. 激活幂等：`QqBotConnectionManager.onActivated` 已按 `bindingId` 查行，补一个「已在 ACTIVE 则直接返回」的短路。
3. 超过重试次数后 `finish(task, FAILED, bindingId, "连接失败，请重新扫码")`，前端能看到终态。

**文件**：

- `Cute-agent-case/.../channel/binding/ChannelBindingQrService.java`
- `Cute-agent-infrastructure/.../channel/QqBotConnectionManager.java`

**测试**：

- `ChannelBindingQrServiceTest` 补「激活抛异常 → 任务不卡 PENDING」；
- 新增「激活重试两次后成功」用例。

### WP-07：WorkspaceWatchRegistry 并发（R15）

**根因**：`PhysicalWatch.logicalWatchIds` 是普通 `LinkedHashSet`，`fanOut` 在锁外迭代；`subscribe` 失败不回滚。

**改法**：

1. `fanOut` 改为在 `synchronized (lock)` 内复制一份 `List<String>` 快照，再在锁外回调。
2. `register` 里 `subscribe` 失败时：`physicalWatches.remove(physicalKey, created)` 并 `unwatch`，再抛原异常。
3. `watch()` / `subscribe()` 的 FS IO 移到锁外：先用 `putIfAbsent` 占位，失败方等待并复用；成功后填 `subscription`。
4. `logicalWatchIds` 改成 `ConcurrentHashMap.newKeySet()`，避免 `remove` 与迭代冲突。

**文件**：

- `Cute-agent-case/.../agent/file/WorkspaceWatchRegistry.java`

**测试**：

- `WorkspaceFileWatchApplicationServiceTest` 补并发注册/注销；
- 新增 `WorkspaceWatchRegistryConcurrencyTest`：100 次并发 register/unregister 不抛异常。

### WP-08：结算看门狗多实例（R16）

**根因**：只用 `bootId` 区分「本进程漏结算」和「进程死过」，没有实例身份。

**改法**：

1. 新增 `instanceId`（启动时生成 UUID，写入 `ai_agent_dialogue_run.instance_id`，随 `boot_id` 一起写）。
2. 看门狗只处理 `instance_id = 当前实例` 或 `instance_id IS NULL`（历史数据）的行；其他实例的行跳过。
3. 跨实例但 `boot_id` 也不同的行，交给「租约过期」判定：`heartbeat_at` 超过 `2 × interval` 才允许写 `SERVER_RESTART`。
4. 查询 SQL 增加 `AND (instance_id = #{currentInstanceId} OR instance_id IS NULL OR heartbeat_at < #{staleBefore})`。

**文件**：

- `db/migrations/20261221_dialogue_run_instance_id.sql`（新增）
- `Cute-agent-app/.../config/RunSettlementWatchdog.java`
- `Cute-agent-domain/.../ledger/model/{DialogueRunStartRecord,DialogueRunFinishRecord}.java`
- `Cute-agent-app/src/main/resources/mybatis/mapper/dialogue_run_ledger_mapper.xml`

**测试**：

- `RunSettlementWatchdogTest` 补「不同 instanceId 不互相覆盖」；
- 新增「heartbeat 未过期不写 SERVER_RESTART」。

### WP-09：run_sql 文件名与并发（R17）

**改法**：

1. `FILE_TIME` 改为 `yyyyMMdd-HHmmss-SSS`，再拼 4 位 `AtomicInteger` 序号或 `UUID` 前 6 位。
2. `resolveTarget` 在目标已存在时追加 `-2`、`-3`，不静默覆盖。

**文件**：

- `Cute-agent-domain/.../tool/data/RunSqlTool.java`

**测试**：

- `RunSqlToolTest` 补「同毫秒两次调用产出不同路径」。

### WP-10：乐观命令可见性与边界（R18）

**根因**：`hasInflightText` 命中后直接 `return`，用户无感知；账本无上限。

**改法**：

1. `pendingCommandRegistry` 增加 `MAX_ITEMS = 20`、`MAX_TEXT_CHARS = 8000`；`add` 超限时淘汰最旧。
2. `hasInflightText` 命中时不再静默 return：
   - 返回结构化结果 `{blocked: true, pendingCommandId}`；
   - `useConversationStream` 在界面上显示「上一条相同内容还在发送中」的轻提示，并允许用户「强制再发」。
3. 强制再发走新 `commandId`，但仍保留旧 pending 直到对账。

**文件**：

- `ui/src/conversation/data/pendingCommandRegistry.ts`
- `ui/src/components/ChatView/useConversationStream.ts`
- `ui/src/conversation/data/optimisticCommands.ts`

**测试**：

- `pendingCommandRegistry` 单测补容量淘汰与超长文本；
- `optimisticCommands.test.ts` 补 blocked 分支。

### WP-11：防抖最大等待 + pendingPaths 上限（R9）

**改法**：

1. `Registration` 增加 `firstPendingAtNanos`；`scheduleEventLocked` 计算
   `delay = min(DEBOUNCE_MILLIS, MAX_WAIT_MILLIS - (now - firstPendingAt))`，最小 0。
2. `MAX_WAIT_MILLIS` 默认 2000ms，可配 `autobots.workspace.watch.max-wait-ms`。
3. `pendingPaths` 超过 `MAX_PENDING_PATHS`（默认 2048）时清空并置 `pendingInvalidated = true`，让前端全量刷新。

**文件**：

- `Cute-agent-infrastructure/.../workspace/LocalFsWorkspaceFileWatcher.java`

**测试**：

- `LocalFsWorkspaceProviderWatchTest` 补「持续写入 3 秒至少 flush 一次」；
- 补「pendingPaths 溢出转 INVALIDATED」。

### WP-12：控制标记清洗上限与预编译（R10）

**改法**：

1. `BLOCK_OPEN` / `BLOCK_CLOSE` 提成静态 `Map<String, Pattern>`，`unclosedBlockStart` 直接复用。
2. `StreamingFilter` 增加 `MAX_PENDING_CHARS`（默认 64KB）：
   - 超限时把 `pending` 头部按普通文本放行（`sanitize` 后输出），只保留尾部窗口；
   - 保证模型不闭合时正文不会永久停滞。
3. `pendingCut` 改为单次扫描，避免 `toString()` 复制整段缓冲。

**文件**：

- `Cute-agent-domain/.../runtime/llm/LlmControlTagSanitizer.java`

**测试**：

- 新增 `LlmControlTagSanitizerStreamingTest`：未闭合块 + 100KB 输入，输出长度有界；
- 补「预编译正则不随调用次数增长」的断言（可用 `Pattern` 引用相等）。

### WP-13：TaskStop 旧参数兼容（R22）

**改法**：

1. 在 `TaskStopTool.contract` 恢复 `.aliases(Map.of("task_id", "agent_id"))`。
2. `execute` 用 `StringUtils.firstNonBlank(agent_id, task_id)` 读取，`task_id` 命中时 `log.warn("TaskStop task_id is deprecated")`。
3. 停止动作改为原子：`RuntimeBackgroundTaskRegistry.stopIfRunning(agentId, expectedRunId)`，用状态 CAS 避免「查到旧 task、停了新 run」。

**文件**：

- `Cute-agent-domain/.../tool/common/planmode/TaskStopTool.java`
- `Cute-agent-domain/.../runtime/tasklist/RuntimeBackgroundTaskRegistry.java`

**测试**：

- `TaskStopScopeTest` 补 `task_id` 别名；
- 新增 `TaskStopRaceTest`：停止与重新 spawn 并发时不会停错。

### WP-14：精选 replay 端点兼容（R23）

**改法**：

1. 恢复 `@GetMapping("/{featuredId}/runs/{requestId}/replay")`，内部转调 `rows` 并按旧 `ConversationRunReplayRespVO` 形状组装。
2. 响应头加 `Deprecation: true` 与 `Link: </.../rows>; rel="successor-version"`。
3. 文档标注「保留到下个大版本」。

**文件**：

- `Cute-agent-trigger/.../http/agent/AgentFeaturedConversationController.java`
- 对应 VO（若已删除则恢复）

**测试**：

- `FeaturedConversationPublicControllerTest` 补旧端点 200 与形状断言。

### WP-15：ModelContent 脏数据降级（R24）

**改法**：

1. `fromJson` 包一层 try/catch：非数组、元素非对象、`type` 未知都返回空内容或跳过该块，并 `log.warn` 带 `sessionId`/`toolCallId`（若可得）。
2. `fromJsonObject` 对 `image`/`video` 缺 `dataUrl` 时降级为 `TextBlock("[image omitted: legacy record]")`。
3. 补一个 `ModelContent.fromJsonLenient` 供重放链路使用，严格版保留给写入校验。

**文件**：

- `Cute-agent-domain/.../runtime/llm/content/ModelContent.java`
- 重放调用点（`WorkingMemoryReplayService`、`ToolInvocationView`）改用 lenient 版

**测试**：

- `ModelContentCodecTest` 补非数组、缺字段、未知 type；
- 新增 `WorkingMemoryReplayDirtyContentTest`：脏行不阻断整会话。

### WP-16：附件占位符只在有附件时校验（R25）

**改法**：

1. `validateRequest` 在 `files` 为空时直接返回，不扫描正文。
2. 有附件时保持现有严格校验。
3. 错误文案补「如果你只是在讨论协议写法，请用反引号包裹」。

**文件**：

- `Cute-agent-domain/.../tool/workspace/AssetPlaceholderExpander.java`

**测试**：

- `AssetPlaceholderExpanderTest` 补「无附件 + 正文含 `[Image #1]` 通过」。

### WP-17：标题迁移修正与 custom 保护（R20）

**改法**：

1. 新增迁移 `20261221_session_title_source_backfill_fix.sql`：
   - 对 `title_source='first_input'` 的历史行，比较 `title` 与 `latest_query_text` 的前 40 字符（去空白）；
   - 一致保留 `first_input`，不一致改 `custom`；
   - `title IS NULL/空/新对话` 保持 `default`。
2. `updateSessionGeneratedTitle` 的 SQL 增加 `AND title_source IN ('default','first_input')`，从根上防止覆盖 custom（即使代码判断漏了）。
3. `DialogueSessionUpsertRecord` 的 upsert 改为「`custom` 优先」：`ON DUPLICATE KEY UPDATE title = IF(title_source='custom', title, VALUES(title))`。

**文件**：

- `db/migrations/20261221_session_title_source_backfill_fix.sql`（新增）
- `Cute-agent-app/src/main/resources/mybatis/mapper/dialogue_session_ledger_mapper.xml`
- `Cute-agent-domain/.../ledger/model/SessionTitleSource.java`（如需补方法）

**测试**：

- `SessionTitleApplicationServiceTest` 补「custom 不被 AI 覆盖」；
- 迁移测试：构造三类历史行，断言回填结果。

### WP-18：迁移收敛与自动执行（R21）

**改法**：

1. 引入 Flyway（`flyway-core` + `flyway-mysql`），配置 `locations=classpath:db/migration`。
2. 把 `Cute-agent-app/src/main/resources/db/migrations` 与仓库根 `db/migrations` 合并到单一目录；按时间戳重排，冲突的加序号后缀。
3. 所有裸 `ALTER TABLE ... ADD COLUMN` 改为幂等写法：
   - 统一用 `information_schema` 判断后再执行，或
   - 用 Flyway 的版本表天然幂等（推荐，前提是历史脚本只跑一次）。
4. 启动校验：`spring.flyway.validate-on-migrate=true`、`clean-disabled=true`；漏跑直接 fail-fast。
5. 历史库首次接入时，用 `baseline-on-migrate=true` + `baseline-version` 指定已应用的最后一个脚本。

**文件**：

- `pom.xml`（根，加依赖与 plugin）
- `Cute-agent-app/pom.xml`
- `Cute-agent-app/src/main/resources/application.yml`
- `db/migrations/**` → `Cute-agent-app/src/main/resources/db/migration/**`

**测试**：

- 新增 `MigrationSmokeTest`（Testcontainers 或本地 MySQL）：空库跑全量、重复跑不报错。

**风险**：这是全批唯一需要停机窗口的改动，必须单独一个 PR，并在合并前备份。

### WP-19：MCP 工具名稳定性（R26）

**改法**：

1. 纯非 ASCII 名改用 `SHA-256` 前 12 位十六进制，替换 `hashCode()`。
2. 截断到 64 时保留前 56 位 + `-` + 8 位 hash，避免前缀相同的长名碰撞。
3. 新增 `McpToolNameRegistry` 记录「FQ 名 → (serverKey, originalToolName)」，构建时检测碰撞并拒绝/加后缀。

**文件**：

- `Cute-agent-domain/.../tool/mcp/model/McpToolNamePolicy.java`
- `Cute-agent-domain/.../tool/mcp/model/McpToolNameRegistry.java`（新增）

**测试**：

- `McpToolNamePolicySegmentTest` 补纯中文、长名、碰撞用例。

### WP-20：Nonce 缓存分源与过期（R27）

**改法**：

1. `NONCE_CACHE` 的 key 改为 `source + "|" + nonce`；`verify` / `verifyScoped` 增加 `source` 参数（内部面传 `"internal"`，WebHook 传 `"github"`/`"generic"`）。
2. `cleanup` 改为「每次校验后按时间窗口清理」，不设 4096 门槛；或引入 Caffeine `expireAfterWrite(window)`。
3. 补 `max-size` 上限，超限按最早插入淘汰。

**文件**：

- `Cute-agent-trigger/.../http/events/InternalEventSecurity.java`
- 调用方 `InternalEventController`、`GitHubWebhookAdapter`、`GenericWebhookAdapter`

**测试**：

- 新增 `InternalEventSecurityNonceTest`：不同来源同 nonce 互不影响；过期后可复用。

### WP-21：autogen 文件名与一次性修复事务（R28、R29）

**改法**：

1. `FileArtifactUploader.defaultAutogenFileName()` 的随机后缀从 4 位扩到 8 位，时间戳加毫秒。
2. `RepairHistoricalRuns`：每个 run 一个事务（`setAutoCommit(false)` + 成功 `commit` + 异常 `rollback`）；已存在投影时不再「跳过」，而是校验完整性后决定补写或跳过。

**文件**：

- `Cute-agent-domain/.../artifact/FileArtifactUploader.java`
- `db/repair/RepairHistoricalRuns.java`

**测试**：

- `FileArtifactUploaderTest` 补同秒批量不重名；
- `HistoricalRunRepairTest` 补「中途失败可回滚重跑」。

### WP-22：docread 死代码清理（R30）

**改法**：

1. 删除 `cute-tool/cute_tool/tool/docread/paths.py` 与 `service.py` 中未被 `RUNNERS` 使用的路径解析；
2. `util/file_paths.py` 的模块级 `mkdir` 改为惰性（首次使用时创建），避免 import 副作用；
3. 保留 `image_ocr` 所需的最小路径逻辑。

**文件**：

- `cute-tool/cute_tool/tool/docread/{paths,service}.py`
- `cute-tool/cute_tool/util/file_paths.py`

**测试**：

- 新增 `test_docread_import_no_side_effect.py`：import 后不创建 `~/.cute-docgen`。

### WP-23：OpenUI legacy 懒加载（R31）

**改法**：

1. `spec-legacy.json` 改为动态 `import()`，仅在 `resolveOpenUiLibrary` 判定官方不可解析时才加载。
2. `resolveOpenUiLibrary` 改成 async 或「先官方、失败后触发 legacy 二次渲染」，避免首屏同步加载。
3. 给 legacy 单独 chunk，并在 `vite` 配置里确认不被 preload。

**文件**：

- `ui/src/components/openui/openUiValidation.ts`
- `ui/src/components/openui/OpenUiMarkdown.tsx`
- `ui/vite.config.ts`（如需）

**测试**：

- `openUiValidation.test.ts` 补 legacy 延迟加载；
- `pnpm build` 后检查首屏 chunk 不含 `spec-legacy`。

### WP-24：剩余 Low 项（R19、R32、R33）

1. **code-mode 失败数**：`CodeModeFailureCollector` 增加 `totalCount`，`count()` 返回真实总数，`snapshot()` 仍只回 20 条；结果里同时给 `failed_calls` 与 `failures_truncated=true`。
2. **能力重试调度器**：改为 `pending.compute(capability, ...)`，在 compute 内先取消旧 future 再放新 future；或用 `synchronized` 包住 schedule+put。
3. **bsk 窗口**：`trackWindowCloseOutcome` 区分「字段缺失」与「空数组」：缺失才回退按 window 匹配，空数组表示「确实没有会话被停」，直接返回。

**文件**：

- `Cute-agent-infrastructure/.../codemode/CodeModeFailureCollector.java`
- `Cute-agent-domain/.../tool/codemode/CodeModeTool.java`
- `Cute-agent-app/.../config/cute/BoundedCapabilityRetryScheduler.java`
- `Cute-agent-trigger/.../browser/bsk/BskCliRelay.java`

**测试**：

- `CodeModeFailureCollectorTest` 补 25 条失败时 `count()==25`；
- 新增调度器并发测试；
- `BskCliRelayTest` 补空数组与缺字段两种响应。

## 4. 数据与迁移

| 迁移 | 内容 | 幂等策略 |
|---|---|---|
| `20261221_external_event_version_and_processing.sql` | 加 `version`、`superseded_by_event_id`，扩 `status` 注释 | Flyway 版本表 |
| `20261221_dialogue_run_instance_id.sql` | 加 `instance_id`、`heartbeat_at` | Flyway 版本表 |
| `20261221_session_title_source_backfill_fix.sql` | 修正历史 `first_input` 误判 | 只更新仍为 `first_input` 的行，可重复执行 |
| `20261221_migration_consolidation` | 目录合并，不改表结构 | baseline 一次性 |

**回滚**：

- 新列都可空或带默认值，回滚只需停用新代码，不需要删列；
- 标题回填修正保留原值到 `title_source_backup` 临时表，便于人工复核。

## 5. 实施步骤

### Phase 0：失败测试先行（0.5 天）

每个 WP 先补一个能稳定复现的测试，确认在当前代码上**红**，再开始改。优先顺序：

1. `RunBudgetWiringTest`
2. `ToolObservationBudgetTest`（中文/媒体）
3. `ExternalEventReplayIdempotencyTest`
4. `test_shell_cwd.py` / `test_shell_exit_code.py`
5. `ChannelBindingQrServiceTest`（激活异常）

验收：`git stash` 后测试红，恢复后测试绿。

### Phase 1：P0 止血（3 天）

- WP-01 RunBudget 挂载 + 树级预扣
- WP-02 字节计量 + 媒体总量
- WP-03 有界读取（document_fetch / WebHook / Shell buffer / Skill 同步）

验收：SC1–SC5 全部通过；`mvn -pl Cute-agent-domain -am test -DskipTests=false` 绿；`cd cute-tool && uv run pytest tests/test_web_fetcher.py tests/test_shell_buffer_ring.py` 绿。

### Phase 2：P1 终态与并发（3 天）

- WP-04 事件 CAS
- WP-05 cwd / 退出码
- WP-06 扫码顺序
- WP-07 WatchRegistry
- WP-08 看门狗实例身份
- WP-09 run_sql 命名
- WP-10 乐观命令
- WP-11 防抖最大等待
- WP-12 控制标记清洗

验收：SC6–SC15 通过；`mvn -pl Cute-agent-app test -DskipTests=false` 绿；`cd ui && pnpm test` 绿。

### Phase 3：P2 契约与迁移（3 天）

- WP-13 TaskStop 别名
- WP-14 replay 端点
- WP-15 ModelContent 降级
- WP-16 占位符
- WP-17 标题回填
- WP-19 MCP 名称
- WP-20 Nonce
- WP-21 autogen / 修复事务
- WP-22 docread 清理

验收：SC16–SC21 通过；旧端点/旧参数回归测试绿。

### Phase 4：迁移收敛（单独 PR，1 天 + 停机窗口）

- WP-18 Flyway 接入与目录合并

验收：SC20 通过；空库、存量库、重复执行三种场景均成功。

### Phase 5：P3 性能与清理（1.5 天）

- WP-23 OpenUI 懒加载
- WP-24 剩余 Low 项

验收：SC22 通过；`pnpm build` 首屏 chunk 不含 legacy spec。

### Phase 6：文档与收尾（0.5 天）

- 更新 `docs/reference/tool-observation-and-output-budget-contract.md`（字节语义、媒体总量）
- 更新 `docs/reference/tool-contract.md`（新增预算字段）
- 更新 `docs/reference/event-catalog.md`（`PROCESSING` / `SUPERSEDED`）
- 更新 `docs/architecture/runtime/subagent-spawn.md`（树级预算）
- 更新 `docs/reference/api-catalog.md`（replay 兼容期）
- 更新 `docs/reference/test-suite-map.md`（新增测试）
- 更新 `docs/architecture/known-drift.md`（若迁移目录调整）
- 运行 `scripts/check-docs.ps1`

## 6. 验证方式

### 6.1 命令

```powershell
# 后端
mvn -pl Cute-agent-domain -am test -DskipTests=false
mvn -pl Cute-agent-app test -DskipTests=false
mvn -pl Cute-agent-app test -Dtest='*BoundaryTest' -DskipTests=false

# cute-tool
cd cute-tool
uv run pytest tests/test_web_fetcher.py tests/test_shell_buffer_ring.py tests/test_shell_cwd.py tests/test_shell_exit_code.py tests/test_skill_sync_permissions.py -q

# 前端
cd ui
pnpm test
pnpm lint
pnpm build

# 文档
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

### 6.2 关键验收断言

- `RunBudgetWiringTest`：`assertSame(parent.getRunBudget(), child.getRunBudget())`。
- `ToolObservationBudgetTest`：30,000 个中文字符 → 返回 `<persisted-output>`，且文件字节数 ≥ 90,000。
- `ExternalEventReplayIdempotencyTest`：两个线程同时 `replayExternalEvent`，只有一个 `status != duplicate`。
- `test_shell_cwd.py`：`cwd="sub"` → `pwd` 输出以 `/sub` 结尾。
- `test_shell_exit_code.py`：kill 后 `response["exitCode"] is None`。
- `ChannelBindingQrServiceTest`：激活抛异常 → `task.status != PENDING`。
- `WorkspaceWatchRegistryConcurrencyTest`：无 `ConcurrentModificationException`。
- `RunSettlementWatchdogTest`：不同 `instanceId` 不互相写 `SERVER_RESTART`。
- `pendingCommandRegistry`：第 21 条加入后长度仍为 20。
- `LocalFsWorkspaceProviderWatchTest`：持续写入 3 秒至少一次 flush。

### 6.3 手工联调

1. 起后端 + cute-tool，发一个会触发子 Agent 的任务，确认 `RunBudget.snapshot()` 有值且父子共享。
2. 让工具返回 5MB 文本，确认模型收到信封、`workspace_read` 可续读。
3. `exec_command` 带 `cwd=src` 执行 `pwd`，确认目录正确。
4. 用 `kill -9` 杀掉 pipe 进程，确认工具卡显示「结果未知」。
5. 两个浏览器标签同时 retry 同一事件，确认只处理一次。

## 7. 文档影响

按 `docs/AGENT-DOC-ENTRY.md` 的影响面规则：

| 代码变化 | 文档动作 |
|---|---|
| 新增 run 预算配置 | `docs/reference/configuration-catalog.md`、`docs/architecture/runtime/subagent-spawn.md` |
| 预算改字节 + 媒体总量 | `docs/reference/tool-observation-and-output-budget-contract.md` |
| 事件新增 `PROCESSING`/`SUPERSEDED` | `docs/reference/event-catalog.md`、`docs/reference/data-dictionary.md` |
| 新增迁移与 Flyway | `docs/reference/database-schema.md`、`docs/architecture/known-drift.md` |
| replay 端点兼容期 | `docs/reference/api-catalog.md` |
| 新增测试 | `docs/reference/test-suite-map.md` |
| 用户可见变化（结果未知、发送中提示） | `docs/product/feature-matrix.md` |

注意：`docs/` 在 `.gitignore` 中，新增文档需 `git add -f`。

## 8. 风险与回滚

| 风险 | 影响 | 缓解 |
|---|---|---|
| RunBudget 默认开启误伤长任务 | 合法任务被提前收尾 | `enabled` 开关 + 保守默认值 + 先灰度一个环境 |
| cwd 真生效暴露旧提示词路径假设 | 部分技能开始报路径错 | 先改文档与工具描述，再开开关；错误文案给出正确用法 |
| Flyway 接入失败导致启动不了 | 服务不可用 | 单独 PR + 备份 + `baseline-on-migrate` 演练 |
| 事件状态机新增 `PROCESSING` | 旧代码读到未知状态 | 旧代码按 `default` 走「非终态」处理；看门狗兜底回收 |
| 标题回填修正改错历史数据 | 用户标题被误改 | 先写 `title_source_backup`，人工复核后再删 |
| Shell buffer 改环形影响 cursor | 前端续读错位 | `cursor` 改为窗口相对值，响应里带 `windowStart` |

**回滚原则**：所有新增列可空或带默认值；所有新行为有配置开关；迁移脚本只增不删。

## 9. 完成定义

满足以下全部条件才算完成：

1. SC1–SC22 全部有对应测试或手工证据。
2. Phase 0 的失败测试在修复后转绿，且能在 CI 稳定运行。
3. 迁移在空库、存量库、重复执行三种场景通过。
4. `scripts/check-docs.ps1` 输出 `failures: 0`、`broken links: 0`、`broken code anchors: 0`。
5. 最终回复按「代码变更 / 受影响文档 / 已更新文档 / 检查结果 / 自查结论」五段式给出。

## 10. 明确不做

- 不重写工具投影器体系。
- 不引入新的 MQ / 分布式锁（本批用 DB CAS + 实例身份解决）。
- 不改 `AgentContext` 的公开字段语义（只加 `runBudget` 的挂载点）。
- 不删除任何历史迁移文件，只做目录合并与 baseline。
