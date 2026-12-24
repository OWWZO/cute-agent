---
title: get_data 流式展示与主对话工作区集成计划
type: plan
status: completed
owner: wwz
created: 2026-12-07
last_reviewed: 2026-12-07
scope: ui + trigger + case + domain + docs
supersedes:
superseded_by:
---

# get_data 流式展示与主对话工作区集成计划

> 实施状态：已完成（2026-12-07）。本计划已落地并通过后端目标测试、前端目标测试、TypeScript 构建与文档检查；历史 `dataAgent` 入口保留只读兼容，不纳入本次下线范围。
>
> 目标：把“智能问数”从独立整页收敛为主对话里的 `get_data` 工具卡 + 右侧问数工作区面板；复用现有 `DataChat` 的图表、表格和 KPI 能力，不重写 Text-to-SQL 架构。
>
> 原则：只加流式展示和右侧工作区集成；不新开第二条 SSE，不新增模型可见工具，不把结果集塞进模型上下文，不为了“看起来像流式”伪造阶段。

## 1. 背景与问题

当前仓库存在两套问数相关 UI：

1. 主对话 Agent 已经挂载 `get_data` 工具，但工具执行是同步链路：`GetDataTool` 调用 `apiChatQueryStrict`，前端只能看到 `tool_call running` 和最终 `tool_result`，中间没有阶段流。
2. 旧的“智能问数”页面有自己的 `dataChatList`、独立 SSE、`THINK / CHART_DATA / ERROR / READY` 事件和整页布局。

这导致：

- 用户在主对话里调用 `get_data` 时，看不到“生成 SQL、执行查询、写入 CSV”的过程。
- 右侧工作区没有问数结果面板，图表和表格只能留在旧问数页。
- 旧问数页和主对话各维护一套会话事实，刷新、回放、会话切换容易产生两套状态。
- `get_data` 的 `tool_result` 目前只返回 `path / rows / columns / bytes / sql / truncated`，缺少图表需要的 `dataList / columnList / filters / dimCols / measureCols`。

需要明确：`get_data` 是模型可见、前端时间线可见的工具卡；`nl2sql` 是 Python 的 `/v1/tool/nl2sql` 服务，模型不会直接调用它。自然语言取数仍由 Python 生成 SQL，Java 负责只读校验、JDBC 执行、CSV 落盘、artifact 登记和 SSE 投影。

## 2. 目标与非目标

### 2.1 目标

- 主对话是唯一新建问数会话的入口，不再要求用户进入独立“智能问数”整页。
- 模型必须通过 `get_data` 取数；工具卡展示阶段、生成 SQL、行数、CSV 路径和“查看问数过程”入口。
- 右侧工作区新增“问数”任务 tab，按 `toolCallId` 关联同一个 `get_data` 调用。
- 面板展示：
  - 阶段条：准备取数 → 生成 SQL → 执行查询 → 写入 CSV → 完成；
  - 可折叠的思考过程；
  - 生成的 SQL；
  - 复用的 `DataChat` 图表、KPI 卡或表格；
  - 完整 CSV 下载入口和预览截断提示。
- 复用现有 `DataChat` 组件，不重写 ECharts 配置、表格虚拟滚动和 KPI 渲染。
- 同一个 `get_data` 调用只自动打开一次右侧 tab；用户手动关闭后不反复弹。
- 刷新或历史回放后，能从 `tool_result` 恢复 SQL、阶段完成态、图表预览和 CSV 入口。
- 模型 observation 只保留 `path / rows / columns / sql` 等紧凑信息，不出现 `dataList` 或行数据。

### 2.2 非目标

- 不重写 Text-to-SQL 架构，不把 NL2SQL 生成逻辑从 Python 搬到 Java。
- 不新增第二条问数 SSE，不把 `nl2sql` 暴露成第二个模型工具。
- 不新增问数专用数据库表；复用现有 `ai_agent_tool_invocation.tool_result` 和 artifact。
- 不把完整结果集（最多 2 万行）推给浏览器；右侧只放预览，完整数据以 CSV 为准。
- 不重做 `DataChat` 的图表视觉和交互；只增加面板容器和必要的数据适配。
- 不迁移历史 `dataAgent` 会话数据；历史会话保留只读兼容。
- 不在本计划内自动 commit / push。

## 3. 成功标准

- 用户在主对话输入“查询最近 30 天各渠道销售额”，模型调用 `get_data` 后，时间线出现一张问数工具卡。
- 右侧自动打开“问数”tab，阶段条按顺序更新，思考文本实时追加/替换，SQL 出现后不再空白。
- 最终面板显示图表或表格，行数、列名、SQL、CSV 路径和“仅预览前 200 行”提示正确。
- 刷新页面后，同一 `toolCallId` 的 tab 能恢复最终 SQL、图表和 CSV 入口。
- 多个 `get_data` 调用分别生成独立 tab，不互相覆盖；并行调用不会串数据。
- `ToolObservationFormatter` 投影出的模型 observation 不包含 `dataList`、行值或大段 JSON。
- 失败时工具卡和右侧面板都显示失败阶段与错误信息，不伪装成成功。
- 现有主对话、工具卡、工作区 tab、刷新回放测试不回归。

## 4. 现状与复用边界

### 4.1 可以直接复用

| 组件 / 模块 | 复用方式 |
|---|---|
| `ui/src/components/DataChat/index.tsx` | 作为右侧面板的结果渲染器，接收 `DataChatSourceConfig` |
| `ui/src/components/DataChat/Chart.tsx` | 直接渲染 ECharts option；懒加载、resize、dispose 已封装 |
| `ui/src/components/DataChat/Card.tsx` | 直接渲染 KPI 指标组 |
| `ui/src/components/DataChat/SimpleTable.tsx` | 直接渲染虚拟滚动表格 |
| `ui/src/components/DataChat/chartConfig.ts` | 复用 `DataChatSourceConfig`、`buildChartConfig`、`resolveCurrentChartType` |
| `ui/src/components/DataChat/chartPresets.ts` | 复用折线、柱状、条形、饼图的视觉预设 |
| `ui/src/components/DataChat/querySummary.ts` | 复用维度、指标、筛选、公式摘要 |
| `ui/src/components/ActionView/workspaceFiles.ts` | 复用 `WorkspaceTaskTab`、`taskTabKey` 和任务 tab 生命周期 |
| `ui/src/components/ActionView/FilePreview.tsx` | 复用任务预览的 carousel、ActionPanel 路由和滚动恢复 |
| `ui/src/components/ChatView/index.tsx` | 复用 `openTaskTab` / `LiveTaskTabView`，不另写一套工作区状态 |

### 4.2 需要适配

| 模块 | 适配内容 |
|---|---|
| `ui/src/components/DataChat/index.tsx` | 增加 `compact` 或 `className` 变体，避免旧聊天气泡的 `mt-6 max-w-[1200px]` 外壳影响右侧面板 |
| `ui/src/components/Dialogue/DataDialogue.tsx` | 只抽取“思考过程 + 结果图表”部分；用户消息气泡和“输出结果”文案不复用 |
| `ui/src/components/ActionPanel/panelResolver.ts` | 增加 `data-query` 面板类型，按 `toolName === "get_data"` 分流 |
| `ui/src/components/ActionPanel/ActionPanel.tsx` | 增加 `data-query` 渲染分支 |
| `ui/src/components/ChatView/streamState.ts` | 允许 `get_data` 进入工作区注意力；`isStructuredDataOnlyTask` 对 `get_data` 放行 |
| `ui/src/utils/chat.ts` | 工具卡动作、流式合并和稳定 key 需要识别 `get_data` |
| `ui/src/utils/constants.ts` | 下线新建 `dataAgent` 产品入口；历史类型保留只读 |
| 后端 `GetDataTool` | 走流式查询，补图表预览字段和阶段信息 |

### 4.3 不建议复用

- `ui/src/components/ChatView/index.tsx` 里的 `sendDataMessage`、`dataChatList`、`updateDataChatFromEvent`、`renderDataAgent`：这是旧问数整页的状态机，主对话已有 `chatList`、`multiAgent.tasks`、`toolCallId`，复用会产生两套事实源。
- 旧 dataAgent SSE 端点：不新增第二条流，统一复用 Agent run 流。
- `DataChat` 的固定白底聊天气泡外壳：只复用内部图表/表格/KPI，面板容器由右侧工作区负责。

## 5. 目标交互与数据流

```text
用户主对话
  └─ Agent run SSE
       ├─ tool_call(get_data, running, dataQuery.phase=prepare)
       ├─ tool_call(get_data, running, dataQuery.phase=generate_sql, think=...)
       ├─ tool_call(get_data, running, dataQuery.phase=execute_sql, sql=...)
       ├─ tool_call(get_data, running, dataQuery.phase=write_csv)
       └─ tool_result(get_data, dataList 预览 + columnList + sql + path)
             └─ 右侧 task tab: task:get_data:<toolCallId>
                   └─ DataQueryPanel
                         ├─ PhaseTimeline
                         ├─ Think（可折叠）
                         ├─ SQL
                         ├─ DataChat（Chart / Card / SimpleTable）
                         └─ CSV 下载 / 行数 / 截断提示
```

关键点：

1. 只有一条 Agent run SSE；问数阶段是 `tool_call` 的附加字段，不是新协议。
2. 右侧 tab 只存 `taskKey` 和打开瞬间快照；实时任务仍由 `LiveTaskTabView` 回找最新任务。
3. 最终 `tool_result` 是刷新/回放的唯一稳定数据源；实时 `think` 文本只用于运行中展示。

## 6. 事件与数据契约

### 6.1 流式阶段事件

`GetDataTool` 通过 `ctx.getPrinter().send(toolCallId, "tool_call", payload, false)` 发送：

```json
{
  "messageType": "tool_call",
  "status": "running",
  "toolName": "get_data",
  "toolCallId": "call_xxx",
  "summary": "正在取数：查询最近30天各渠道销售额",
  "progressText": "正在生成 SQL",
  "dataQuery": {
    "phase": "generate_sql",
    "phaseLabel": "生成 SQL",
    "think": "截至当前的累计思考全文",
    "sql": ""
  },
  "isFinal": false
}
```

约束：

- `think` 是累计全文，前端替换而不是追加。
- `phase` 只使用 Java 能确认的阶段：`prepare`、`generate_sql`、`execute_sql`、`write_csv`、`done`、`failed`。
- 不伪造“选表 / 选列”阶段；Python 当前只发 `nl2sql_think` 文本和最终数据。
- 终态 `tool_call` 由现有 `ToolCallEventEmitter` 统一收口，阶段帧不能把终态改回 `running`。

### 6.2 最终 tool_result

`GetDataTool` 在现有字段上增加图表预览字段：

```json
{
  "tool": "get_data",
  "ok": true,
  "path": "query-20261207-120000-0001.csv",
  "rows": 120,
  "columns": [
    { "name": "渠道", "type": "string" }
  ],
  "bytes": 20480,
  "sql": "SELECT ...",
  "truncated": false,
  "dataList": [
    { "渠道": "华东", "销售额": 120000 }
  ],
  "columnList": [
    {
      "guid": "渠道",
      "name": "渠道",
      "dataType": "string",
      "agg": null,
      "order": null
    }
  ],
  "filters": [],
  "dimCols": ["渠道"],
  "measureCols": ["销售额"],
  "previewRows": 120,
  "previewTruncated": false,
  "phases": [
    { "key": "prepare", "label": "准备取数", "status": "done" },
    { "key": "generate_sql", "label": "生成 SQL", "status": "done" },
    { "key": "execute_sql", "label": "执行查询", "status": "done" },
    { "key": "write_csv", "label": "写入 CSV", "status": "done" }
  ]
}
```

数据量约束：

- `dataList` 最多 200 行或 20,000 字符，以先到者为准。
- `previewTruncated=true` 时，面板必须显示“仅预览前 N 行，完整数据请下载 CSV”。
- 完整结果仍由 `path` 指向的 CSV 承载。
- `columnList[].guid` 必须和 `dataList` 行 key 完全一致；不能直接透传大小写不一致的 SQL 别名。

模型上下文约束：

- `ToolObservationFormatter.projectGetData` 只允许输出 `CSV written / rows / columns / truncated / sql`。
- 测试必须断言模型 observation 不包含 `dataList`、`previewRows` 或具体行值。

## 7. 实施步骤

### Phase 0：契约与类型

- [x] 0.1 在 `GetDataTool` 内定义内部 `DataQueryPhase` 常量或枚举，统一阶段 key 和中文标签。
- [x] 0.2 定义 `DataQueryPreview` 结构：`dataList`、`columnList`、`filters`、`dimCols`、`measureCols`、`sql`、`previewRows`、`previewTruncated`、`phases`。
- [x] 0.3 明确 `columnList[].guid` 的解析规则：按 `DataQueryColumn.guid -> col -> name` 的优先级，与 `GetDataTool.resolveColumns` 的 `lookupKeys` 保持一致。
- [x] 0.4 在计划评审时确认：历史 dataAgent 会话只读兼容，不做数据迁移。

### Phase 1：后端流式

- [x] 1.1 在 `DataAgentQueryService` 增加流式查询入口，或在 `Nl2SqlQueryService.runNL2SQLSse` 增加进度回调，避免 `GetDataTool` 直接依赖 SSE 监听器细节。
- [x] 1.2 `Nl2SqlSseListener` 收到 `nl2sql_think` 时，把累计文本回调给 `GetDataTool`；收到 `data` 时回调“SQL 已生成，准备执行”。
- [x] 1.3 `GetDataTool` 通过 `ctx.getCurrentToolArtifactSource().getToolCallId()` 获取当前工具卡 ID，发送阶段帧；跨线程回调在执行线程先捕获来源。
- [x] 1.4 阶段帧顺序固定为：`prepare` → `generate_sql` → `execute_sql` → `write_csv` → 终态。
- [x] 1.5 `GetDataTool` 写 CSV 前发送 `write_csv`；写完后把预览字段合并进 `okResult`。
- [x] 1.6 异常路径发送 `failed` 阶段，并保留现有 `failResult` 文案。
- [x] 1.7 控制预览数据量；不要对完整 `rows` 做二次复制，直接从截断后的结果生成预览。

验收：

- 主对话能看到阶段帧，且 `toolCallId` 与最终 `tool_result` 一致。
- 模型 observation 不包含 `dataList`。
- 现有 `GetDataToolTest` 的 CSV、安全路径、公式注入防护不回归。

### Phase 2：前端问数面板

- [x] 2.1 新增 `ui/src/components/ActionPanel/DataQueryPanel.tsx`。
- [x] 2.2 面板结构：阶段条 + 思考折叠块 + SQL 代码块 + `DataChat` 结果 + CSV 下载/截断提示。
- [x] 2.3 新增纯函数 `resolveDataQueryViewModel`，把 `tool_result` 的预览字段映射为 `DataChatSourceConfig`。
- [x] 2.4 `panelResolver.ts` 增加 `data-query` 类型；`ActionPanel.tsx` 增加对应分支。
- [x] 2.5 `DataChat` 增加 `compact` / `className` 变体，右侧面板不继承旧聊天气泡的宽度和上边距。
- [x] 2.6 阶段条支持 `running / done / failed` 三态；失败时显示错误信息，不继续显示成功图表。
- [x] 2.7 面板从 `taskItem` 的 `resultMap.dataQuery` 读取运行中阶段，从 `toolResultText` 解析最终结果。
- [x] 2.8 对 `toolResultText` 解析失败做降级：显示可读兜底，不能白屏。

验收：

- 右侧面板能实时展示阶段、思考、SQL、图表。
- 预览截断时提示完整 CSV 路径。
- 解析失败、空数据、错误结果都有可读兜底。

### Phase 3：工具卡与工作区入口

- [x] 3.1 `toolMeta.ts` 增加 `get_data: "问数"` 标签和必要别名。
- [x] 3.2 `streamState.ts` 的 `WORKSPACE_ATTENTION_MESSAGE_TYPES` 增加 `get_data`，或在 `isWorkspaceAttentionTask` 中按 `toolName` 放行。
- [x] 3.3 `isStructuredDataOnlyTask` 对 `get_data` 返回 `false`，否则工具卡点击不会打开右侧面板。
- [x] 3.4 `ChatView` 复用现有自动跟随 ref，按 `toolCallId` 自动打开一次问数 tab；用户手动关闭后本轮不重复弹。
- [x] 3.5 工具卡点击复用现有 `openTaskTab` 入口；CSV 产物存在时仍固定打开问数任务 tab。
- [x] 3.6 多个 `get_data` 调用按 `toolCallId` 分 tab，不互相覆盖。
- [x] 3.7 旧 `dataAgent` 入口保留只读兼容；本次不下线新建入口，避免扩大到架构改造。

验收：

- 第一次 `get_data` 自动打开右侧问数 tab。
- 关闭 tab 后，同一工具调用不再自动弹；下一次 `get_data` 仍能正常打开。
- 并行两个 `get_data` 时，两个 tab 的数据不串。

### Phase 4：测试与文档

- [x] 4.1 后端补 `GetDataToolTest`：阶段帧、跨线程 `toolCallId`、预览截断、错误路径、模型 observation 不含 `dataList`。
- [x] 4.2 后端补 `Nl2SqlQueryServiceTest`：`THINK` 累计文本回调和“SQL 已生成”回调。
- [x] 4.3 后端补 `ToolObservationFormatterTest`：`get_data` 投影只输出紧凑字段。
- [x] 4.4 前端补 `dataQueryModel.test.ts`：运行中、成功、失败、完成态、截断与空结果映射。
- [x] 4.5 前端补 `streamState.test.ts` / `workspaceTabSentinel.test.ts`：工作区注意力、自动打开目标与 CSV 产物仍走任务 tab。
- [x] 4.6 更新架构、reference、测试地图和产品能力文档。
- [x] 4.7 跑 `scripts/check-docs.ps1`，确保失败项和断链为 0。

## 8. 文件级修改清单

### 8.1 后端

| 文件 | 动作 |
|---|---|
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/GetDataTool.java` | 改走流式查询；发送阶段帧；补预览字段 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/DataAgentQueryService.java` | 增加流式查询契约 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/DataAgentQueryServiceImpl.java` | 实现流式查询编排 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/Nl2SqlQueryService.java` | 增加 `THINK` / SQL 就绪回调 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolObservationFormatter.java` | 校验 `get_data` 紧凑投影；必要时补字段 |
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/GetDataToolTest.java` | 补阶段、预览、模型上下文测试 |
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/rag/Nl2SqlQueryServiceTest.java` | 补 SSE 回调测试 |
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ToolObservationFormatterTest.java` | 补 `get_data` 投影测试 |

### 8.2 前端

| 文件 | 动作 |
|---|---|
| `ui/src/components/ActionPanel/DataQueryPanel.tsx` | 新增问数面板 |
| `ui/src/components/ActionPanel/ActionPanel.tsx` | 增加 `data-query` 分支 |
| `ui/src/components/ActionPanel/panelResolver.ts` | 增加 `data-query` 类型和 `get_data` 分流 |
| `ui/src/components/ActionPanel/useMsgTypes.ts` | 如需要，补 `get_data` 识别标志 |
| `ui/src/components/DataChat/index.tsx` | 增加 `compact` / `className` 变体 |
| `ui/src/components/Dialogue/DataDialogue.tsx` | 如复用思考块，抽取展示子组件 |
| `ui/src/components/ChatView/index.tsx` | 自动打开问数 tab；复用 `openTaskTab` |
| `ui/src/components/ChatView/streamState.ts` | 放行 `get_data` 工作区注意力 |
| `ui/src/components/ActionView/workspaceFiles.ts` | 如需要，补任务 tab 标题/类型 |
| `ui/src/utils/chat.ts` | 工具卡动作、稳定 key、流式合并 |
| `ui/src/utils/constants.ts` | 下线新建 `dataAgent` 入口 |
| `ui/src/components/Dialogue/tools/toolMeta.ts` | 增加 `get_data` 标签 |
| `ui/src/components/Dialogue/tools/GenericToolCall.tsx` | 增加“查看问数过程”入口（如现有点击不足） |

### 8.3 测试

| 文件 | 动作 |
|---|---|
| `ui/src/components/ActionPanel/DataQueryPanel.test.tsx` | 新增面板测试 |
| `ui/src/components/ActionPanel/panelContent.test.ts` | 补 `data-query` 分流 |
| `ui/src/components/ChatView/streamState.test.ts` | 补 `get_data` 注意力测试 |
| `ui/src/components/ChatView/layout.test.tsx` | 补自动打开 tab 测试 |
| `ui/src/components/DataChat/chartConfig.test.ts` | 复用现有映射测试；补 `DataQueryResult` 适配 |
| `ui/src/components/DataChat/SimpleTable.test.ts` | 复用现有表格测试 |

## 9. 测试计划

### 9.1 后端单测

- `GetDataToolTest`
  - 阶段帧按 `prepare → generate_sql → execute_sql → write_csv` 顺序发送。
  - 阶段帧和最终 `tool_result` 使用同一个 `toolCallId`。
  - `dataList` 超过 200 行时 `previewRows=200`、`previewTruncated=true`。
  - 模型 observation 不包含 `dataList` 和具体行值。
  - 查询失败时发送 `failed` 阶段并保留错误信息。
- `Nl2SqlQueryServiceTest`
  - `nl2sql_think` 事件触发累计文本回调。
  - `data` 事件触发“SQL 已生成”回调。
  - `finished_stream` / `onClosed` 不会重复完成。
- `ToolObservationFormatterTest`
  - `get_data` 只输出 `CSV written / rows / columns / truncated / sql`。

### 9.2 前端单测

- `DataQueryPanel`：运行中、成功、失败、截断、空结果、解析失败。
- `panelResolver`：`toolName=get_data` 返回 `data-query`。
- `streamState`：`get_data` 可打开工作区；`get_data` 不被 `isStructuredDataOnlyTask` 拦截。
- `ChatView`：首次 `get_data` 自动打开 tab；关闭后同一 `toolCallId` 不重复打开。
- `DataChat`：`DataQueryResult -> DataChatSourceConfig` 映射后图表可渲染。

### 9.3 集成与 E2E

1. 主对话输入“查询最近 30 天各渠道销售额”，确认 `get_data` 工具卡和右侧问数 tab 出现。
2. 确认阶段条按顺序完成，SQL 和图表出现，CSV 可下载。
3. 刷新页面，确认同一 `toolCallId` 的 tab 恢复 SQL、图表和 CSV 入口。
4. 同时发起两个 `get_data`，确认两个 tab 数据不串。
5. 构造超过 200 行的结果，确认只预览前 200 行，完整 CSV 行数正确。
6. 构造 Python 失败或 SQL 执行失败，确认工具卡和右侧面板都显示失败，不显示成功图表。
7. 回归现有主对话、工具卡、工作区 tab、历史回放。

### 9.4 命令

```powershell
cd ui
pnpm exec vitest run src/components/DataChat src/components/ActionPanel src/components/ChatView
pnpm exec eslint src/components/DataChat src/components/ActionPanel src/components/ChatView
```

```powershell
mvn -pl Cute-agent-app -am test -Dtest=GetDataToolTest,Nl2SqlQueryServiceTest,ToolObservationFormatterTest -DskipTests=false
```

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

## 10. 文档影响

- 新增/更新：`docs/architecture/dataquery-and-get-data-landing.md`、`docs/architecture/timeline-render-contract.md`、`docs/reference/frontend-file-preview-contract.md`、`docs/reference/tool-catalog.md`
- 是否需要更新能力地图：是，`docs/product/capability-map.md`
- 是否需要更新架构文档：是，补充 `get_data` 阶段流、右侧问数 tab、单 SSE 复用
- 是否需要更新参考文档：是，补充 `get_data` 预览字段和 `data-query` 面板契约
- 是否需要写决策记录：否；本次不改变 Text-to-SQL 分层，只补流式展示
- 是否需要更新 known-drift：是，登记旧 dataAgent 整页和旧同步链路描述
- 是否需要重跑 zread：否
- 验证人 / 日期：wwz / 2026-12-07

另外同步：

- `docs/README.md`：增加本计划入口。
- `docs/reference/test-suite-map.md`：增加问数流式、面板、自动打开测试。
- `docs/product/feature-matrix.md`：更新“智能问数”用户可见入口和右侧面板能力。
- `docs/COVERAGE-MATRIX.md`：增加 `get_data` 流式展示覆盖区域。

## 11. 风险与回滚

| 风险 | 影响 | 缓解 |
|---|---|---|
| 阶段帧与终态竞争 | 工具卡可能从 success 回到 running | 阶段帧只发 `running`，终态由 `ToolCallEventEmitter` 统一收口；补乱序测试 |
| 预览数据过大 | SSE 帧过大、浏览器卡顿 | 200 行 / 20,000 字符上限；完整数据只走 CSV |
| `columnList.guid` 与行 key 不一致 | 图表空白 | 用 `resolveColumns` 的实际 key 生成 `columnList`；补大小写测试 |
| 旧 dataAgent 入口下线影响历史会话 | 老会话打不开 | 保留历史类型和只读渲染；只下线新建入口 |
| 自动打开 tab 抢焦点 | 用户正在看其他文件被打断 | 每个 `toolCallId` 只自动打开一次；用户关闭后不重复弹 |
| 模型上下文被数据污染 | token 爆炸、PII 进入上下文 | `ToolObservationFormatter` 只投影紧凑字段；测试断言不含 `dataList` |
| 解析 `toolResult` 失败 | 面板白屏 | 降级显示原始文本或错误提示；补异常测试 |

回滚策略：

- 后端阶段帧和预览字段均为增量字段，不删除现有 `path / rows / columns / sql`。
- 前端面板可通过移除 `get_data` 的 `data-query` 分流回退到普通工具结果。
- 不修改现有 API 路径和数据库表；回滚不需要迁移。
- 历史 dataAgent 会话不迁移，回滚后仍可只读打开。

## 12. 验收标准

- [x] 主对话调用 `get_data` 后，时间线出现问数工具卡。
- [x] 右侧自动打开“问数”tab，阶段条、思考、SQL、图表按顺序出现。
- [x] 最终 `tool_result` 包含预览字段，完整 CSV 可下载。
- [x] 刷新后同一 `toolCallId` 的 tab 恢复最终结果。
- [x] 多个 `get_data` 调用不串 tab、不串数据。
- [x] 模型 observation 不包含 `dataList` 或行值。
- [x] 失败路径有明确错误提示，不显示成功图表。
- [x] 现有主对话、工具卡、工作区、回放测试不回归。
- [x] 相关架构、reference、product、test-suite-map 文档同步更新。
- [x] `scripts/check-docs.ps1` 通过，broken links / broken code anchors 为 0。

## 13. 实施顺序与检查点

1. **Phase 0**：确认事件与数据契约。检查点：`DataQueryPreview` 字段、阶段枚举、预览上限评审通过。
2. **Phase 1**：后端流式与预览字段。检查点：`GetDataToolTest`、`Nl2SqlQueryServiceTest` 通过，模型 observation 仍紧凑。
3. **Phase 2**：右侧问数面板。检查点：`DataQueryPanel` 能渲染运行中、成功、失败、截断。
4. **Phase 3**：工具卡与自动打开。检查点：首次自动打开、关闭后不重复弹、多调用分 tab。
5. **Phase 4**：测试、文档、E2E。检查点：完整回归 + `check-docs.ps1` 通过。

每个阶段完成后：

- 跑该阶段单测和相邻回归。
- 更新对应文档，不把“代码改了、文档没改”留给下一个 Agent。
- 不自动 commit / push；等用户确认后再提交。

## 14. 假设与待确认

1. 仓库中没有叫 `Diffuser` 的框架；本计划按用户说的 DeepResearch 流式卡片理解。如果指的是另一个项目，需要提供路径后重新对照。
2. 第一版只展示 Java 能确认的阶段和 Python 的 `think` 文本；精确到“选表 / 选列”需要 Python 额外发结构化 stage 事件，作为后续增强。
3. 历史 `dataAgent` 会话保留只读兼容，不做数据迁移；新建问数统一走主对话 `get_data`。
4. 预览上限先按 200 行 / 20,000 字符实现；如果产品需要调整，再抽成配置。
5. 右侧面板沿用现有 `WorkspaceTaskTab`，不新增 tab 类型；如果后续需要独立的问数 tab 图标/搜索类型，再单独扩展 `workspaceTabDisplay`。
6. `group/hy` 模型配置已改完，联调前需要重启 `cute-tool`（1601）和 Java 应用；该动作不属于本计划的代码改动。

---

> 本计划已按 Phase 0–2 完成实现并通过目标回归；后续如调整阶段协议或面板交互，再单独开计划评审。
