---
title: 取数原子工具与右侧问数面板
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-08
verified_commit:
scope: list_data_sources + recall_schema + get_model_schema + run_sql + data-query panel
source_zread:
supersedes:
superseded_by:
---

# 取数原子工具与右侧问数面板

> 文件名保留历史命名；`get_data` 已从工具面下线。当前取数由 4 个原子工具组成，
> 主对话 Agent 与 `data-query` 子 Agent 共用同一组工具名。

## 它解决什么问题

数据不直接塞进模型上下文：Agent 先看目录、召回模型、确认字段与 JOIN 条件，
再手写只读 SQL，由 Java 校验并执行，完整结果落成 CSV。

旧的 `get_data` 把“召回 → 生成 SQL → 执行 → 落盘”包成一条不可组合的 Workflow，
模型既看不到候选表，也无法在 SQL 出错后修正。原子工具化后，每一步都是模型可见、
可重试的工具调用。

## 当前系统怎么做

| 工具 | 职责 |
| --- | --- |
| `list_data_sources` | 分页列出可查询模型（编码、名称、描述、列数），用于召回漏表时兜底 |
| `recall_schema` | 按自然语言问题走 table_rag 双路召回，返回候选模型与字段 |
| `get_model_schema` | 按 `modelCode` 读取字段、口径与双向 `joinHints` |
| `run_sql` | 校验只读 / 模型白名单 / 表数 / JOIN 白名单，执行并把完整结果落成 CSV |

典型链路：

```text
recall_schema("上个月华东区销售额")
  → get_model_schema(["sales_detail"])
  → run_sql("SELECT region, SUM(pay_amount - refund_amount) ...")
```

跨表时从 `joinHints` 照抄连接条件；SQL 写错时 `run_sql` 返回结构化错误，
Agent 重新看字段后再次执行，每次调用都有独立工具卡。

## 前端展示

- 每次 `run_sql` 是一张独立工具卡；失败的调用只保留卡片与错误，不打开右侧面板。
- 成功的调用各开一个 `data-query` 面板，标题包含尝试序号与行数，例如
  `问数 · 尝试 2 · 10 行`。
- 同一轮最多自动打开 3 个问数面板；第一个抢焦点，后续只新增 tab。
- 阶段条从同一轮的工具调用记录推导：选择数据源 → 召回数据 → 查看表结构 →
  校验 SQL → 执行查询；没发生过的阶段不显示。
- 表格 / 图表 / KPI 继续复用 `DataChat`。`run_sql` 不返回维度度量元数据，
  前端按列类型推断：数值列作为度量，唯一非数值列作为维度；无法形成稳定轴时退回表格。
- CSV 是面板内下载产物，不是主视图；`run_sql` 固定打开任务 tab。

## 模块边界

- `Cute-agent-domain/.../runtime/tool/data/DataQueryToolNames.java`
- `Cute-agent-domain/.../runtime/tool/data/ListDataSourcesTool.java`
- `Cute-agent-domain/.../runtime/tool/data/RecallSchemaTool.java`
- `Cute-agent-domain/.../runtime/tool/data/GetModelSchemaTool.java`
- `Cute-agent-domain/.../runtime/tool/data/RunSqlTool.java`
- `Cute-agent-domain/.../agent/rag/DataAgentQueryServiceImpl.java`
- `Cute-agent-domain/.../agent/rag/Nl2SqlQueryService.java`
- `ui/src/components/ActionPanel/DataQueryPanel.tsx`
- `ui/src/components/ActionPanel/dataQueryModel.ts`
- `Cute-agent-app/src/main/resources/db/data.sql`

## 关键不变量

- 大结果集不进入模型上下文；`run_sql` 只回传列类型、最少预览行、行数和 `csvPath`。
- 预览上限 200 行 / 20,000 字符；完整数据以 CSV 为准。
- CSV 必须落在授权 workspace root。
- 每个 `run_sql` 使用自己的 `toolCallId` 关联卡片与面板，多次执行不能串数据。
- 失败的 `run_sql` 不能显示成功图表，也不能自动打开右侧面板。
- 未登记模型、未声明 JOIN、非只读 SQL 必须被拒绝。
- `dataAgent` 独立产品类型已下线；历史会话只读渲染，不再提供继续执行入口。
- retired tools 不能重新出现在白名单。

## 已知偏差

- `data-query` 子 Agent 与主 Agent 共用工具名，但子 Agent 还有自己的上下文预算限制。
- 单轮自动打开 3 个面板是前端上限；超出的结果只在时间线保留工具卡。
- `chat_model_relation` 目前人工维护；`joinHints` 质量取决于关系是否填全。

## 相关决策

- 放弃 `get_data` 内部 Workflow，改为 Agent 自己编排原子工具。
- `nl2sql` 保留代码但不再被 Java 调用；选表选列只走 `recall_schema`。
- 下线 `dataAgent` 独立页，主对话成为唯一问数入口。

## 证据基线

- 核对日期：2026-12-08
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/data/`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/DataAgentQueryServiceImpl.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/Nl2SqlQueryService.java`
  - `ui/src/components/ActionPanel/DataQueryPanel.tsx`
  - `ui/src/components/ActionPanel/dataQueryModel.ts`
- 保护测试：
  - `ListDataSourcesToolTest`、`RecallSchemaToolTest`、`GetModelSchemaToolTest`、`RunSqlToolTest`
  - `DataAgentQueryServiceRunSqlTest`、`Nl2SqlQueryServiceTest`
  - `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/dataquery/DataQueryGoldenCaseTest.java`
  - `ui/src/components/ActionPanel/dataQueryModel.test.ts`
  - `ui/src/components/ChatView/streamState.test.ts`
  - `ui/src/components/ChatView/workspaceTabSentinel.test.ts`
- 修改检查清单：
  - 是否把大数据集塞回模型上下文？
  - 是否绕过只读 / 模型白名单 / JOIN 白名单？
  - 是否让失败的 `run_sql` 打开了右侧面板？
  - 是否重新启用了 `get_data` 或 `dataAgent` 新建入口？
  - 是否同步工具目录与测试映射文档？
