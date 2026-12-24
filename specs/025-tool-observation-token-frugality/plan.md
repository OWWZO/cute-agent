# 实现计划：工具观察值 Token 瘦身（账本双列 + zCode 投影层移植）

**Feature Branch**: `025-tool-observation-token-frugality`
**Spec**: [spec.md](./spec.md)
**Created**: 2026-10-22
**Revised**: 2026-10-22（v2：账本新增 `tool_result` 列）

---

## 0. 方案总纲

### 0.1 数据模型改动（v2 核心）

```
                    ┌──────────────────────────────────────────────┐
                    │         ToolResultPayload                     │
                    │   toolResult (完整 JSON)                     │
                    │   llmObservation (紧凑投影)                   │
                    └───────────┬──────────────┬───────────────────┘
                                │              │
              ┌─────────────────┘              └──────────────┐
              ↓                                               ↓
   ai_agent_tool_invocation.tool_result        ai_agent_tool_invocation.llm_oberserve
   （新增列，完整 JSON）                          （紧凑文本）
              │                                               │
              ├→ 历史回放 → 前端卡片/预览                     └→ working_memory → 下一轮 LLM
              └→ 实时 SSE（同源，走 outcome.getToolResult()）
```

`ToolResultPayload.ledgerObservation` 删除 —— 它唯一的职责是「绕过单列限制」，加列后变成死字段。

### 0.2 三层移植（zCode → Reactor）

| zCode 层 | 机制 | 本项目落点 |
|---|---|---|
| 投影层 | `ToolEntry.formatModelContent(output)` | 新增 `ToolObservationFormatter`，在 `ToolExecutionPipeline` 一处调用 |
| 预算层 | `resultBudget` + `<persisted-output>` 信封 | 新增 `ToolObservationBudget`，超限落盘到 `.reactor/observations/` |
| 语义层 | 空输出占位、截断后给可执行续读指令 | 替换 `ToolObservationSerializer.TRUNCATION_NOTICE`，各投影器自带续读提示 |

### 0.3 已确认的决策

1. **`max_observe` = `40000`**（dev/prod 同步）。保证 20k/30k 的 per-tool 预算不被 `buildFinalLlmObservation` 二次截断，`<persisted-output>` 信封保持完整。
2. **Phase 4 落盘位置 = 本地工作区** `{workspaceRoot}/.reactor/observations/{toolName}-{ts}.txt`。
3. **`host_cli` / `browser` 只做「省略默认值字段」**，不做完整投影。
4. **`workspace_read` 保留 `N | ` 行号前缀**，不采用 zCode 的 `\t`。
5. **`workspace_edit` 保留 `diff`**，它是模型确认改动内容的唯一依据。
6. **不修正 `llm_oberserve` 的历史拼写**。改列名要全量 SQL 迁移 + 影响 `db/migrations/20261016_background_agent_invocation_backfill.sql`，与本特性无关。

---

## Phase 0 — 账本加列（阻塞所有后续阶段）

### 0.1 迁移脚本

新文件：`db/migrations/20261022_tool_invocation_tool_result.sql`

```sql
-- 025 — 工具调用账本拆分 observation 与完整结果
-- 背景：llm_oberserve 单列同时承担「模型可见文本」与「前端回放 JSON」两份语义，
-- 导致 observation 无法瘦身。本迁移新增 tool_result 列，两者独立写入。
-- 注意库列名是历史上拼错的 llm_oberserve，SQL 里照写。

-- 步骤 1：核对列不存在（期望空结果）
SELECT COLUMN_NAME, COLUMN_TYPE
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = 'ai-agent-station'
  AND TABLE_NAME = 'ai_agent_tool_invocation'
  AND COLUMN_NAME = 'tool_result';

-- 步骤 2：加列（本地直接执行；生产加 ALGORITHM=INPLACE, LOCK=NONE）
ALTER TABLE ai_agent_tool_invocation
    ADD COLUMN tool_result MEDIUMTEXT NULL
    COMMENT '工具完整结果 JSON（历史回放/前端用）；llm_oberserve 存模型实际看到的文本'
    AFTER llm_oberserve;

-- 步骤 3：验证
SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE, COLUMN_COMMENT
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = 'ai-agent-station'
  AND TABLE_NAME = 'ai_agent_tool_invocation'
  AND COLUMN_NAME IN ('llm_oberserve', 'tool_result');

-- 回滚
-- ALTER TABLE ai_agent_tool_invocation DROP COLUMN tool_result;
```

**不回填历史数据**：老会话 `tool_result` 为 NULL，读取侧 `defaultIfBlank(toolResult, llmObservation)` 兜底即可（见 0.4）。

### 0.2 PO / View / Record

| 文件 | 改动 |
|---|---|
| `ledger/entity/ToolInvocation.java` | 在 `llmObservation` 后加 `private String toolResult;`，注释写明「完整结果 JSON，前端回放用」 |
| `ledger/model/ToolInvocationView.java` | 同上 |
| `ledger/model/ToolInvocationFinishRecord.java` | 同上 |
| `ledger/model/ToolInvocationBatchStartRecord.java` | **不改**（插入时还没有结果） |

### 0.3 Mapper XML（`tool_invocation_ledger_mapper.xml`）

五处改动，缺一不可：

1. `ToolInvocationMap` resultMap：加 `<result column="tool_result" property="toolResult"/>`
2. `toolInvocationColumns` sql 片段：`llm_oberserve` 后加 `tool_result`
3. `ToolInvocationViewMap` resultMap：同上加一行
4. `insertToolInvocation`：列清单 + VALUES 各加 `tool_result` / `#{toolResult}`
5. `updateToolInvocationFinish`：`SET` 加 `tool_result = #{toolResult},`
6. `queryOrphanedRunningToolInvocations`：显式列 `t.llm_oberserve` 后加 `t.tool_result`
7. `queryRecentByToolName`：显式列 `t.llm_oberserve` 后加 `t.tool_result`

### 0.4 写入侧

| 文件 | 改动 |
|---|---|
| `ToolExecutionOutcome.java` | **删除** `ledgerObservation` 字段 |
| `ToolResultPayload.java` | **删除** `ledgerObservation` 字段 |
| `ToolExecutionPipeline.java:513` | 删除 `.ledgerObservation(payload.getLedgerObservation())`；`:271` 删除 `.setLedgerObservation(...)` |
| `ToolLedgerRecorder.java:144-145` | `observation` 直接取 `outcome.getLlmObservation()`（不再 `defaultIfBlank(ledgerObservation, ...)`）；`.toolResult(outcome.getToolResult())` 新增 |
| `AgentExecutionRecorderImpl.java:283` | `.toolResult(record.getToolResult())` |
| `BrowserTool.java:134` | 删除 `.ledgerObservation(JSON.toJSONString(redacted))` |
| `AgentBrowserTool.java:121` | 同上 |
| `BackgroundSubAgentExecutor.persistLedgerSettlement` | 补 `.toolResult(ToolObservationSerializer.serializeSuccess(data))`，`.llmObservation(...)` 保持原值 |
| `ExecutionLedgerQueryServiceImpl.java:526` | `.toolResult(invocation.getToolResult())` |

### 0.5 读取侧（历史回放，7 处）

**全部改为** `StringUtils.defaultIfBlank(invocation.getToolResult(), invocation.getLlmObservation())`：

| 文件 | 行 | 当前用法 |
|---|---|---|
| `DefaultToolInvocationProjector.java` | 30 | 当正文 |
| `AskUserQuestionToolInvocationProjector.java` | 43 | `readMap(...)` 解析 JSON |
| `RequestDesktopControlToolInvocationProjector.java` | 40 | `readMap(...)` 解析 JSON |
| `CodeInterpreterToolInvocationProjector.java` | 36 | 正文兜底 |
| `DataAnalysisToolInvocationProjector.java` | 36 | 正文兜底 |
| `ImageGenerationToolInvocationProjector.java` | 54 | 正文兜底 |
| `MultiModalToolInvocationProjector.java` | 36 | 正文兜底 |

> `SessionContextMemoryServiceImpl:169/307` 走的是 legacy `buildHistoryDialogue` 路径，语义是「模型历史上下文」，**保持读 `llmObservation`**，不改。

### 0.6 测试夹具

`ExecutionLedgerFixtureFactory.java` 四处同步：
- `:854` `updateToolInvocationFinish` 假实现：`existing.setToolResult(invocation.getToolResult())`
- `:928` `toToolView` 假实现：`.toolResult(item.getToolResult())`
- `:1288` `cloneTool`：`.toolResult(invocation.getToolResult())`

### 0.7 Phase 0 验证

1. **verify**: `mvn -pl Reactor-agent-app -am compile -DskipTests`
2. 新增 `ToolInvocationLedgerToolResultTest`（domain）：
   - 一次工具调用后，`queryRunDetail` 的 `ToolInvocationView.toolResult` 是完整 JSON
   - `llmObservation` 是紧凑文本
   - 两者不相等
3. **verify**: `mvn test -pl Reactor-agent-app -Dtest='ToolLlmObservationRuntimeTest+ToolExecutionPipelineLedgerTest+BackgroundAgentLedgerStatusTest+ExecutionLedgerQueryServiceTest+PlanSolveExecutionLedgerIntegrationTest+ReactExecutionLedgerIntegrationTest' -DskipTests=false`

> ⚠️ `ToolLlmObservationRuntimeTest` 断言「`llmObservation` == 账本 `getLlmObservation()`」，改后仍成立（两列独立写入，各自对应）。
> `PlanSolveExecutionLedgerIntegrationTest:75` 同理。

---

## Phase 1 — 投影层骨架（不改任何工具行为）

### 1.1 新增 `ToolObservationFormatter`

新文件：`Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolObservationFormatter.java`

```java
/**
 * 工具结果投影：把结构化 llmData 压成主智能体可见的紧凑文本。
 * 对齐 zCode 的 ToolEntry.formatModelContent —— 模型只拿它需要的，UI / 账本仍拿完整 JSON。
 * 未注册的工具、失败结果、ok=false、缺键、异常一律返回 null，由调用方回落 JSON。
 */
public final class ToolObservationFormatter {

    private static final Map<String, Function<Object, String>> PROJECTORS = Map.ofEntries(
            Map.entry("workspace_read",  ToolObservationFormatter::projectRead),
            Map.entry("workspace_grep",  ToolObservationFormatter::projectGrep),
            Map.entry("workspace_glob",  ToolObservationFormatter::projectGlob),
            Map.entry("workspace_list",  ToolObservationFormatter::projectList),
            Map.entry("workspace_edit",  ToolObservationFormatter::projectEdit),
            Map.entry("workspace_write", ToolObservationFormatter::projectWrite),
            Map.entry(TaskToolNames.TASK_OUTPUT, ToolObservationFormatter::projectTaskOutput),
            Map.entry(SessionSearchTool.TOOL_NAME, ToolObservationFormatter::projectSessionSearch)
    );

    public static String format(String toolName, Object llmData) { ... }
}
```

`format` 判定顺序（任一不满足即 `null`）：

1. `toolName` 未注册 → `null`
2. `llmData` 不是 `Map` → `null`
3. `map.get("ok")` 显式 `false` → `null`（softFail 走 JSON，保留语义）
4. 投影体内部缺关键键 / 类型不符 → `null`
5. 任何异常 → `null`

> 工具名读常量（`TaskToolNames.TASK_OUTPUT`、`SessionSearchTool.TOOL_NAME`），不要硬编码字符串。

### 1.2 改造 `ToolExecutionPipeline.normalizeToolResultPayload`

**位置**：`:493`，调用点 `:256`、`:591`

签名加 `toolName`：

```java
private ToolResultPayload normalizeToolResultPayload(String toolName, Object rawResult) {
```

`rawResult instanceof ToolResultPayload` 分支：

```java
boolean failed = Boolean.TRUE.equals(payload.getFailed());
String toolResult = StringUtils.defaultString(payload.getToolResult());
String llmObservation = payload.getLlmObservation();

if (StringUtils.isBlank(llmObservation)) {
    String compact = failed ? null : ToolObservationFormatter.format(toolName, payload.getLlmData());
    if (compact != null) {
        llmObservation = compact;
    } else if (payload.getLlmData() != null || failed) {
        llmObservation = ToolObservationSerializer.serializePayload(payload);
    } else {
        llmObservation = toolResult;
    }
}
if (StringUtils.isBlank(toolResult)) {
    // 完整结果落 tool_result 列：优先结构化 JSON，绝不落到紧凑文本。
    toolResult = ToolObservationSerializer.serializePayload(payload);
}
```

`ledgerObservation` 相关的三行（builder 里的 `.ledgerObservation(...)`）全部删除。

### 1.3 `struct_parse` 的 tool 名补偿

**位置**：`BaseAgent.java:647-658` `writeToolObservationToMemory`

该路径把 observation 直接拼进 assistant content，没有 `tool_use_id` 绑定，投影后 JSON 里的 `tool` 字段没了，必须补前缀：

```java
if ("struct_parse".equals(llm.getFunctionCallType())) {
    String content = getMemory().getLastMessage().getContent();
    String toolName = command.getFunction() == null ? "tool" : command.getFunction().getName();
    getMemory().getLastMessage().setContent(
            content + "\n 工具执行结果为:\n[" + toolName + "] " + observation);
    return observation;
}
```

只影响 `struct_parse`（当前 yml 未启用该模式），`function_call` 路径完全不变。

### 1.4 Phase 1 验证

1. 新增 `ToolObservationFormatterTest`：未注册 / `ok=false` / 非 Map / 已注册四类
   - **verify**: `mvn test -pl Reactor-agent-domain -Dtest=ToolObservationFormatterTest -DskipTests=false`
2. **verify**: `mvn -pl Reactor-agent-domain -am compile -DskipTests`
3. 现有回归（此时尚无工具注册投影，行为应完全不变）
   - **verify**: `mvn test -pl Reactor-agent-app -Dtest='ToolLlmObservationRuntimeTest+ToolObservationSerializerTest+ToolExecutionPipelineLedgerTest+BackgroundAgentLedgerStatusTest' -DskipTests=false`

---

## Phase 2 — workspace 工具投影

全部改动集中在 `ToolObservationFormatter` 内部，**不碰任何工具的 `execute()`**。

### 2.1 `workspace_read`

格式（**保留 `N | ` 前缀**）：

```
1 | public class Demo {
2 |     private static final String NAME = "demo";
3 | }
[file has 120 lines; shown 1-3]
```

| 输入 | 输出 |
|---|---|
| `type == "file_unchanged"` | 原样返回 `WorkspaceReadTool.FILE_UNCHANGED_STUB` |
| `type == "image"` | `null`（回落 JSON；元数据本身很短，模型需要知道是图片） |
| `type == "text"` + `content` 非空 | 正文 |
| 正文为空 | `(file is empty)` |
| `totalLines > endLine` | 末尾追加 `[file has {totalLines} lines; shown {startLine}-{endLine}]` |
| `truncated == true` | 末尾追加 `[truncated at line {endLine}; call workspace_read with start_line={endLine + 1} to continue]` |

**为什么保留 `N | `**：`WorkspaceEditTool.getDescription()` 与 `:111` 的失败消息都明确要求「不要包含行号前缀（形如 `12 | `）」。zCode 用 `\t` 是它自己的约定。

### 2.2 `workspace_grep`

```
src/Foo.java:7:    public void handle() {
src/Bar.java:14:    public void handle() {
```

零命中 → `No matches found`；`truncated` → 末尾 `[truncated; narrow the pattern or path]`。
单条命中结构开销从 ~37 字符降到 0。

### 2.3 `workspace_glob`

```
src/components/Foo.tsx
src/components/Bar.tsx
```

零结果 → `No files matched`；`truncated` → `[truncated; use a more specific pattern]`。

### 2.4 `workspace_list`

```
DIR  src/components
FILE src/App.tsx
```

`bytes` 整体丢弃。空目录 → `(empty directory)`；`truncated` → `[truncated; list a subdirectory or reduce max_depth]`。

### 2.5 `workspace_edit`

```
The file src/Main.java has been updated successfully. (1 replacement)

--- a/src/Main.java
+++ b/src/Main.java
@@ -1,7 +1,7 @@
 a
-b
+c
```

去掉 `tool` / `ok` / `path` / `replacements` / `charsBefore` / `charsAfter`。**`diff` 必须保留**。`diff` 缺失时只输出第一行。

### 2.6 `workspace_write`

```
File written successfully: src/a.ts
```

去掉 `message`（中文文案，UI 专用）/ `chars`。

### 2.7 Phase 2 验证

1. 新增 `WorkspaceToolObservationProjectionTest`：逐工具断言紧凑格式 + 断言不含 `"tool":`、`"charsBefore"`、`"charsAfter"`、`"bytes"`、`"numLines"`、`"totalLines"`（read 的 `[file has N lines]` 除外）；断言 grep 每行匹配 `^.+:\d+:.+$`；断言 read 以 `^1 \| ` 开头
   - **verify**: `mvn test -pl Reactor-agent-domain -Dtest=WorkspaceToolObservationProjectionTest -DskipTests=false`
2. 工具单测（断言 `getLlmData()`，投影不碰 llmData）
   - **verify**: `mvn test -pl Reactor-agent-app -Dtest='WorkspaceEditToolTest+WorkspaceReadDedupTest+WorkspaceReadToolRelativePathTest+WorkspaceReadStateCrossTurnTest+WorkspaceWriteSyncTest' -DskipTests=false`
3. 前端零改动
   - **verify**: `cd ui && pnpm test` 全绿
4. 端到端手工：读文件 → 预览 + 历史回放；编辑文件 → diff 卡片；SSE `tool_result` 帧仍是 JSON

---

## Phase 3 — 其余工具清理

| 项 | 位置 | 处理 |
|---|---|---|
| `TaskOutput` 重复字段 | `TaskOutputTool.java:125-126` | 删 `fields.put("result", ...)` |
| `TaskOutput` 投影 | 新增 projector | `{message}` + `{output}` / `{error}`，去掉 `task_type`/`totalToolUseCount`/`totalDurationMs`/`endedAtMs`/`agentId`/`agentType` |
| `session_search` 入参回显 | `SessionSearchTool.java:128-135` | 投影只输出 `result` 正文 |
| `code_*` 固定 hint | `CodeInterpreterTool.java:293`、`CodeExecutionTool.java:142` | 从 `llmData` 删除，移入 `getDescription()` |
| `host_cli` / `browser` | 新增 projector | observation 只给 `stdout`/`stderr`；`exit_code`/`timed_out`/`truncated`/`duration_ms` 仅在非默认值时输出 |
| 全局 `tool` 字段 | `ToolResultPayload.java:191-199` | **不动** `llmData`；投影天然不含；JSON 通道保留 |

### Phase 3 验证

1. **verify**: `mvn test -pl Reactor-agent-app -Dtest='TaskOutputToolTest+SessionSearchToolTest+CodeInterpreterToolTest+CodeExecutionToolTest+HostCliToolTest+DeepSearchLlmObservationTest' -DskipTests=false`
2. `TaskOutputToolTest` 补断言：`llmData` 不含 `result` 键
3. 手工跑一次子 Agent 派发 → `TaskOutput` → 确认输出只出现一次

---

## Phase 4 — 预算层（`<persisted-output>` 信封）

### 4.1 落盘位置

```
{workspaceRoot}/.reactor/observations/{toolName}-{timestamp}.txt
```

理由：零网络开销、不污染 artifact 列表、模型可直接用 `workspace_read` 续读。`PlanArtifactStore` 已有 `.reactor/plan.md` 先例。

新增 `ToolObservationBudget`（`runtime/tool/` 包内）：

```java
/** 单工具 observation 预算：超限落盘并返回可续读信封。 */
final class ToolObservationBudget {
    static final int GREP_GLOB_CAP = 20_000;      // 对齐 zCode 的 MAX_GREP_MODEL_BYTES
    static final int READ_CAP = 30_000;
    static final int PREVIEW_CHARS = 2_000;       // 对齐 zCode 的 PERSISTED_OUTPUT_PREVIEW_CHARS

    static String apply(AgentContext context, String toolName, String observation) { ... }
}
```

### 4.2 信封格式

```
<persisted-output>
Output too large (128 KB). Full output saved to: .reactor/observations/workspace_grep-1730000000.txt

Preview (first 2 KB):
...
</persisted-output>
```

- 落盘失败（工作区未启用 / IO 异常）→ 退回现有的 `TRUNCATION_NOTICE` 截断，绝不丢内容
- 只有 `workspace_read/grep/glob/list` 有独立预算；其余工具沿用 `DEFAULT_LLM_TOOL_STRING_CAP = 96_000`

### 4.3 接入点

`normalizeToolResultPayload` 里，投影产出后立即过预算：

```java
if (compact != null) {
    llmObservation = ToolObservationBudget.apply(agent.getContext(), toolName, compact);
}
```

### 4.4 语义层

`ToolObservationSerializer.TRUNCATION_NOTICE`（`:30`）改为：

```java
public static final String TRUNCATION_NOTICE =
    "\n...[output truncated at the context cap. Narrow the query, or read the file in smaller "
        + "windows with workspace_read(start_line, line_count)]...";
```

### 4.5 与 Phase 5 的约束

```
max_observe (40000) ≥ max(per-tool cap) (30000) + 余量
```

### 4.6 Phase 4 验证

1. 新增 `ToolObservationBudgetTest`：40 KB grep → 含 `<persisted-output>` + `.reactor/observations/` + 长度 ≤ cap；落盘文件内容 == 完整投影；工作区未启用 → 退回截断
   - **verify**: `mvn test -pl Reactor-agent-domain -Dtest=ToolObservationBudgetTest -DskipTests=false`
2. 手工：大仓库 grep → 信封 → `workspace_read` 读回落盘文件成功

---

## Phase 5 — 修复 `maxObserve` 死配置

### 5.1 问题

- `ReactImplAgent.java:42` 声明 `private Integer maxObserve;`，`:191-194` 返回它
- **全项目没有任何赋值点**
- `ReactorConfig.java:133-134` 的 `@Value("${autobots.autoagent.executor.max_observe:10000}")` 与 dev/prod yml 的 `max_observe: 10000` 均无人读取

**实际后果**：`buildFinalLlmObservation` 的截断永远跳过，只有 `DEFAULT_LLM_TOOL_STRING_CAP = 96_000` 兜底 —— **配了 10k，实际 96k**。

### 5.2 修法

`ReactImplAgent` 构造器里，`AgentBootstrap.configure(...)` 之后补一行：

```java
this.maxObserve = NumberUtils.toInt(config.getMaxObserve(), 0);
```

`AgentBootstrap.configure` 已 `return config`，零额外改动。

`application-dev.yml:211` / `application-prod.yml:193`：`max_observe: 10000` → `40000`。

### 5.3 验证

1. 新增测试：`maxObserve = 10000` 时 20k 字符 observation 被截到 10k
   - **verify**: `mvn test -pl Reactor-agent-app -Dtest=ToolLlmObservationRuntimeTest -DskipTests=false`
2. **必须与 Phase 0-4 分开验证**：先记录 Phase 0-4 完成后的基线 token，再开 Phase 5

---

## 前端影响评估

**结论：零改动。**

| 前端代码 | 读什么 | 是否受影响 |
|---|---|---|
| `toolPreviewSource.ts:118` `extractReadResult` | SSE `toolResult` → `JSON.parse` | 否 |
| `toolTaskAdapter.ts:186` `resolveTaskToolPatch` | SSE `toolResult` → `JSON.parse` → `record.diff` | 否 |
| `toolTaskAdapter.ts` `resolveTaskToolOutput` | `resolveTaskToolResultText` | 否 |
| `toolMeta.ts:57-61` | 工具名 → 图标映射 | 否 |

历史回放：Phase 0.5 把 7 个 projector 切到 `toolResult` 列（带 `llmObservation` 兜底），前端收到的仍是 JSON。

---

## 风险与回滚

| 风险 | 影响 | 缓解 |
|---|---|---|
| 加列后 mapper 漏改 | 查询结果 `toolResult` 恒为 null → 回放退化成紧凑文本 | Phase 0 清单逐项核对（7 处 XML 改动）+ 集成测试 |
| 历史行 `tool_result` 为 NULL | 老会话预览空 | 所有读取点强制 `defaultIfBlank(toolResult, llmObservation)` |
| 回放投影器漏改 | 该工具历史回放拿到紧凑文本 | Phase 0.5 的 7 处表格逐一勾选；`DefaultToolInvocationProjector` 覆盖未知工具 |
| 投影器读错键名 | 模型拿到 `null` → 回落 JSON，无损坏 | `format` 全程 `try/catch` 返回 `null` |
| 模型编辑时误带行号 | `workspace_edit` 失败率上升 | 保留 `N | ` 前缀 |
| `struct_parse` 丢工具名 | 模型不知道结果归属 | Phase 1.3 补 `[toolName]` 前缀 |
| 后台任务 ACK 被投影 | 子 Agent 状态判断失效 | `AgentDispatchTool` / `SendMessage` **不注册投影** |
| `.reactor/observations/` 出现在 `workspace_list` | 轻微噪声 | 可接受；如需过滤后续单独改 `WorkspaceListTool`（**不在本次范围**） |

**回滚**：
- Phase 0 可 `DROP COLUMN` 回滚（旧代码不读该列，加列本身对旧代码无影响，可先上线列再上线代码）
- Phase 1-4 集中在 2 个新类 + `normalizeToolResultPayload` 一个方法 + 注册表，删类还原即可
- Phase 5 是单行赋值 + yml 数值

---

## 任务清单（执行顺序）

### Phase 0 — 账本加列（阻塞）
- [ ] T001 新增 `db/migrations/20261022_tool_invocation_tool_result.sql`（加列 + 核对 + 回滚）
- [ ] T002 `Reactor-agent-app/src/main/resources/db/schema.sql:318` 后加 `tool_result` 列定义
- [ ] T003 `ToolInvocation.java` 加 `toolResult` 字段
- [ ] T004 `ToolInvocationView.java` 加 `toolResult` 字段
- [ ] T005 `ToolInvocationFinishRecord.java` 加 `toolResult` 字段
- [ ] T006 `tool_invocation_ledger_mapper.xml` 七处改动（2 个 resultMap、columns 片段、insert、update、2 个显式列 SELECT）
- [ ] T007 `AgentExecutionRecorderImpl.java:283` 透传 `.toolResult(...)`
- [ ] T008 `ToolLedgerRecorder.java:144-145` 改为双列独立写入
- [ ] T009 `ExecutionLedgerQueryServiceImpl.java:526` 映射 `.toolResult(...)`
- [ ] T010 删除 `ToolExecutionOutcome.ledgerObservation` + `ToolResultPayload.ledgerObservation` + `ToolExecutionPipeline` 两处 `.setLedgerObservation/.ledgerObservation`
- [ ] T011 `BrowserTool.java:134`、`AgentBrowserTool.java:121` 删 `.ledgerObservation(...)`
- [ ] T012 `BackgroundSubAgentExecutor.persistLedgerSettlement` 补 `.toolResult(...)`
- [ ] T013 7 个回放 projector 改读 `defaultIfBlank(toolResult, llmObservation)`
- [ ] T014 `ExecutionLedgerFixtureFactory.java` 三处同步（`:854`、`:928`、`:1288`）
- [ ] T015 新增 `ToolInvocationLedgerToolResultTest`（两列内容不同、各自可解析）

### Phase 1 — 投影层骨架
- [ ] T016 新增 `ToolObservationFormatter.java`（注册表 + 5 步安全降级）
- [ ] T017 改 `normalizeToolResultPayload` 签名 + 投影分流（`:493`、`:256`、`:591`）
- [ ] T018 `BaseAgent.writeToolObservationToMemory` 补 `struct_parse` 的 `[toolName]` 前缀
- [ ] T019 新增 `ToolObservationFormatterTest`
- [ ] T020 回归：`ToolLlmObservationRuntimeTest` / `ToolObservationSerializerTest` / `ToolExecutionPipelineLedgerTest`

### Phase 2 — workspace 投影
- [ ] T021 实现 `projectRead`
- [ ] T022 实现 `projectGrep`
- [ ] T023 实现 `projectGlob`
- [ ] T024 实现 `projectList`
- [ ] T025 实现 `projectEdit`
- [ ] T026 实现 `projectWrite`
- [ ] T027 新增 `WorkspaceToolObservationProjectionTest`
- [ ] T028 回归：`Workspace*Test` 五个 + `ui` 的 `pnpm test`
- [ ] T029 端到端手工验证（实时预览 + 历史回放 + diff 卡片）

### Phase 3 — 其余工具
- [ ] T030 删 `TaskOutputTool.java:126` 重复 `result`
- [ ] T031 实现 `projectTaskOutput` + `projectSessionSearch`
- [ ] T032 删 `CodeInterpreterTool.java:293` / `CodeExecutionTool.java:142` 的 `hint`，移入 `getDescription()`
- [ ] T033 实现 `host_cli` / `browser` 投影
- [ ] T034 `TaskOutputToolTest` 补「不含 `result` 键」断言
- [ ] T035 回归：`TaskOutputToolTest` / `SessionSearchToolTest` / `Code*Test` / `HostCliToolTest` / `DeepSearchLlmObservationTest`

### Phase 4 — 预算层
- [ ] T036 新增 `ToolObservationBudget`
- [ ] T037 接入 `normalizeToolResultPayload`
- [ ] T038 改写 `TRUNCATION_NOTICE`
- [ ] T039 新增 `ToolObservationBudgetTest`
- [ ] T040 手工验证：大 grep → 信封 → `workspace_read` 续读

### Phase 5 — maxObserve
- [ ] T041 `ReactImplAgent` 构造器补 `this.maxObserve = NumberUtils.toInt(config.getMaxObserve(), 0)`
- [ ] T042 `max_observe` 10000 → 40000（dev/prod yml）
- [ ] T043 新增截断测试；单独一轮验证

---

## 收益预期

| 阶段 | 混合一轮 observation | 累计降幅 |
|---|---|---|
| 现状 | 9856 | — |
| Phase 2 完成 | ~6100 | ~38% |
| Phase 3 完成 | ~5900 | ~40% |
| Phase 4（仅超长场景） | 峰值 96k → 20k | 极端场景 -79% |

账本容量：`tool_result` 存完整 JSON，比现状（`llm_oberserve` 存 JSON）**不增加**总写入量；Phase 2 之后 `llm_oberserve` 反而大幅变小。
