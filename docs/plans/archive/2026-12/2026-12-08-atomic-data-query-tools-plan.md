---
title: 取数链路原子工具化改造计划
type: plan
status: active
owner: wwz
created: 2026-12-08
last_reviewed: 2026-12-08
scope: Cute-agent / domain + trigger + case + ui + cute-tool + docs
supersedes:
superseded_by:
---

# 取数链路原子工具化改造计划

> 2026-12-22 计划审计确认已完成，归档。

> 目标：把“一个 `get_data` 包住整条 Workflow”的取数形态，改成“4 个原子工具 + Agent 自己编排”。
> 同一套工具同时挂主对话 Agent 与 `data-query` 子 Agent；`get_data` 与 `dataAgent` 独立产品类型一起下线。
>
> 原则：不引入 MDL / wren-core，不新增第二条 SSE，不把结果集塞进模型上下文，
> 不保留 `get_data` 与原子工具并行的产品路径。

## 0. 一页结论

| 项 | 结论 |
| --- | --- |
| 目标形态 | `list_data_sources` / `recall_schema` / `get_model_schema` / `run_sql` |
| 挂载方式 | 一份工具名常量，主对话 Agent 与 `data-query` 子 Agent 各自引用 |
| `get_data` | 从工具面下线，类与测试删除 |
| `dataAgent` 独立页 | 前端入口、产品类型、独立 SSE、后端分支**同一次提交一起删除** |
| 历史 `dataAgent` 会话 | 只读渲染，不迁移、不删除 |
| 执行内核 | `Nl2SqlQueryService.queryData()` 保留，作为 `run_sql` 的实现 |
| Python | `table_rag` 保留（`recall_schema` 的实现）；`nl2sql` 保留代码但不再调用 |
| 前端 | 每次 `run_sql` 独立卡片与面板；阶段条从工具调用记录推导 |
| 工期 | 约 3 周 |

## 1. 背景与问题

### 1.1 当前形态

模型可见只有一个工具 `get_data`，内部是一条固定 Workflow：

```text
get_data(query)
  → DataAgentQueryServiceImpl.apiChatQueryStreaming
  → Python /v1/tool/table_rag        选表选列
  → Python /v1/tool/nl2sql           rewrite → think → 生成 SQL
  → Java 只读校验 + 表名重写 + JDBC 执行
  → 写 CSV + artifact
```

关键代码：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/GetDataTool.java:166`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/DataAgentQueryServiceImpl.java:215`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/Nl2SqlQueryService.java:197`
- `cute-tool/cute_tool/tool/table_rag/table_rag.py:507`
- `cute-tool/cute_tool/tool/nl2sql.py:275`

同时存在一个独立的 `dataAgent` 产品类型：它有自己的 SSE 路径、产品切换入口和工具装配分支，只挂 `get_data + code_execution`。

### 1.2 问题

| 编号 | 问题 | 现象 | 证据 |
| --- | --- | --- | --- |
| P1 | 单表限制 | 跨表问题直接答不了 | `cute-tool/cute_tool/prompt/nl2sql.yaml:118` 明确禁止 JOIN |
| P2 | 召回漏表不可补救 | `table_rag` 选错表后，模型看不到也改不了 | `DataAgentQueryServiceImpl.java:239` 召回为空时静默回退全量 schema |
| P3 | SQL 失败不可修复 | Workflow 出错即结束，模型只能看到一句错误 | `GetDataTool.java:221` 直接返回 `failResult` |
| P4 | 模型不知道有哪些数据源 | 没有目录工具，只能靠召回猜 | 工具面只有 `get_data` |
| P5 | 主/子 Agent 能力不一致 | `data-analyst` 子 Agent 只有 `get_data`，没有 SQL 能力 | `Cute-agent-app/src/main/resources/db/data.sql:9987` |
| P6 | 独立问数页与主链路割裂 | `dataAgent` 有独立 SSE、独立产品类型，能力却比主对话更窄 | `ui/src/components/ChatView/index.tsx:1522` |

### 1.3 为什么现在改

- 解析能力已经具备：`SqlParserUtils` 已能递归折叠 JOIN/子查询/UNION（`SqlParserUtils.java:281`）。
- 执行能力已经具备：`Nl2SqlQueryService.queryData()` 已包含只读校验、表名重写、字段解析、行数控制。
- 子 Agent 机制已经具备：`AgentDispatchTool`、`SubAgentDefinition`、`SubAgentRegistry` 均已上线。
- 缺的只是“把能力拆成模型可组合的工具”，不是新建运行时。

## 2. 目标与非目标

### 2.1 目标

1. 提供 4 个原子工具，覆盖“看目录、召回、看结构、执行”四件事。
2. 同一套工具名同时挂载到主对话 Agent 与 `data-query` 子 Agent。
3. `get_data` 从工具面下线，不再有内部固定 Workflow。
4. `dataAgent` 独立产品类型整体下线，前端入口与后端分支同一次提交删除。
5. 保留现有安全边界：只读、行数上限、超时、表名白名单、JOIN 白名单。
6. 前端每次 `run_sql` 独立展示，阶段条、SQL、图表、CSV 不退化。
7. 不把结果集写进模型上下文；模型只拿预览与摘要。

### 2.2 非目标

- 不做 MDL、`wren-core`、SQL 方言自动转换。
- 不做 cube / 指标 DSL。
- 不重写 Python 召回算法本身。
- 不做 Q→SQL 记忆（另立计划）。
- 不做行级 / 列级权限（另立计划）。
- 不迁移历史 `dataAgent` 会话数据，只做只读渲染兼容。
- 不保留 `get_data` 与原子工具并行的运行时开关；回滚靠 revert。

## 3. 架构设计

### 3.1 工具集与挂载

统一常量，避免主/子 Agent 两处各写一份字符串：

```java
// Cute-agent-domain/.../runtime/tool/data/DataQueryToolNames.java
public final class DataQueryToolNames {
    public static final String LIST_DATA_SOURCES = "list_data_sources";
    public static final String RECALL_SCHEMA = "recall_schema";
    public static final String GET_MODEL_SCHEMA = "get_model_schema";
    public static final String RUN_SQL = "run_sql";

    public static final List<String> ALL = List.of(
            LIST_DATA_SOURCES, RECALL_SCHEMA, GET_MODEL_SCHEMA, RUN_SQL);
}
```

两处引用：

1. 主对话 Agent：`AgentToolCollectionFactory` 把 `DataQueryToolNames.ALL` 加入工具集合。
2. 子 Agent：`data-query` 定义的 `allowed_tools_json` 使用同一组名字。

`dataAgent` 分支不再存在；所有问数都走主对话 Agent 或 `data-query` 子 Agent。

### 3.2 工具职责

| 工具 | 职责 | 不做什么 |
| --- | --- | --- |
| `list_data_sources` | 返回可查询模型目录（编码、名称、描述、字段数），分页 | 不返回字段明细、不返回全量 |
| `recall_schema` | 按自然语言问题召回相关模型与字段 | 不生成 SQL |
| `get_model_schema` | 按 modelCode 取定义、口径，并给出可直接照抄的 JOIN 条件 | 不执行查询、不推断未登记的关系 |
| `run_sql` | 校验 + 执行 + 落盘 + artifact | 不生成 SQL |

### 3.3 主 Agent 与子 Agent 的分工

- 默认：主对话 Agent 自己完成取数。
- 仅在以下信号出现时派发 `data-query` 子 Agent：
  - 用户要求后台执行或并行处理；
  - 主上下文已经很长，需要隔离 schema；
  - 任务需要多轮探索且不希望占用主对话时间线。
- 不按“简单/复杂”分流。是否跨表由 Agent 自己判断，不由代码分流。

### 3.4 执行内核复用

`run_sql` 不新写执行链路，复用 `Nl2SqlQueryService.queryData()`：

```java
Nl2SqlResult result = new Nl2SqlResult();
result.setData(List.of(new Nl2SqlResult.GeneratedQuery(question, sql)));
queryData(nl2SqlQuery, result, progress);
```

只读校验、表名重写、字段元数据解析、行数控制全部自动继承。

### 3.5 必须先修的执行内核问题

`queryData` 目前假设一条 SQL 只有一张表：

```java
// Nl2SqlQueryService.java:206
String modelCode = sqlModel.getFromTable().getTableName();
```

需要改成沿 `FromTable.rightTable` 链展开，收集所有模型：

1. 展开 FROM/JOIN 链，得到全部模型编码。
2. 合并所有模型的 `schemaList` 为 `columnsById`。
3. 逐个重写模型编码为物理表名，按模型名长度倒序，避免 `order` 改坏 `order_detail`。
4. `type=sql` 的模型别名从固定 `t` 改为 `t_<modelCode>`，避免多表别名冲突。
5. 同名字段冲突：优先用 `columnId` 作 key；若 `columnId` 不全局唯一，改用 `别名.列名`。

### 3.6 安全边界

`run_sql` 必须按顺序通过：

```text
1. 只读校验        SqlParserUtils.isSelectSql
2. 模型白名单      SQL 中出现的每个模型必须在 chat_model_info 已登记
3. JOIN 白名单     每个 join 条件必须命中 chat_model_relation
4. 表数量上限      最多 3 张
5. 行数上限        maxRows，默认取服务端配置
6. 超时            由执行端口控制
7. 取消传播        取消时调用 Statement.cancel()，返回 cancelled
8. 落盘沙箱        outputPath 必须在会话工作区内
```

说明：

- “数据源里存在”解释为 **已登记到 `chat_model_info` 的模型**，不是物理库里的任意表。
- 物理表名仍从 `model.content`（`type=table`）或子查询（`type=sql`）取得。
- 同一会话的数据工具串行执行，避免一轮内并发打爆数据库。

### 3.7 观察契约

`run_sql` 返回给模型的内容必须保持紧凑：

```json
{
  "status": "ok",
  "columns": [{ "name": "name", "type": "varchar" }],
  "rows": [{ "name": "康青", "total": 209650 }],
  "rowCount": 10,
  "truncated": false,
  "csvPath": "data/data-query-20261208-153000.csv",
  "sql": "SELECT ..."
}
```

- `rows` 只放预览：最多 200 行 / 20,000 字符。
- 完整结果只落 CSV，不进入模型上下文。
- 成功且 `rowCount > 0` 时默认落盘；`dryRun=true` 不落盘。
- 错误返回 `{ status, error: { code, message, hint }, sql }`。
- 取消返回 `{ status: "cancelled", sql }`。

### 3.8 前端展示规则

- 每次 `run_sql` 是一张独立工具卡。
- 失败的 `run_sql` 不开右侧面板，只保留卡片与结构化错误。
- 成功的 `run_sql` 各开一个面板，标题包含尝试序号与行数，例如 `问数 · 尝试 2 · 10 行`。
- 本轮第一个成功面板自动打开；后续成功只新增 tab，不抢焦点。
- 单轮最多保留 3 个数据面板，超出的只在时间线保留卡片。
- 阶段条从工具调用记录推导：

  | 工具 | 阶段标签 |
  | --- | --- |
  | `list_data_sources` | 选择数据源 |
  | `recall_schema` | 召回数据 |
  | `get_model_schema` | 查看表结构 |
  | `run_sql(dryRun=true)` | 校验 SQL |
  | `run_sql` | 执行查询 |

### 3.9 目录与结构工具的数据来源

| 工具 | 读取 | 复用与新增 |
| --- | --- | --- |
| `list_data_sources` | `chat_model_info`（`yn=1`）+ `count(chat_model_schema)` | 复用 `IChatModelMetadataRepository`，新增分页查询方法 |
| `get_model_schema` | `chat_model_info` / `chat_model_schema` / `chat_model_relation` | 复用 `ChatModelSchemaMapper` 批量查询；关系表 Phase 0 新建 |

两点必须说清楚：

1. `chat_model_info` 没有数据源字段，v1 只有一个物理数据源。工具名 `list_data_sources` 按已定方案保留，但它返回的是**可查询模型目录**；每条带 `dataSourceCode`（当前固定为默认值），为将来多数据源留位，不改工具名。
2. `chat_model_schema` 已有 `synonyms`（同义词）、`few_shot`（枚举值）、`analyze_suggest`（分析维度建议），这三个直接复用，不重复造字段。Phase 0 只补口径相关的 4 个字段。

### 3.10 一次取数的典型工具序列

单表（3 次调用）：

```text
recall_schema("上个月华东区销售额")
  → get_model_schema(["sales_detail"])
  → run_sql("SELECT region, SUM(pay_amount - refund_amount) ...")
```

跨表（4 次调用，`joinHints` 生效的地方）：

```text
recall_schema("每个客户的销售额")
  → get_model_schema(["sales_detail", "customer"])
  → 从 joinHints 取 "sales_detail.customer_id = customer.id"
  → run_sql("SELECT c.name, SUM(s.pay_amount) ... JOIN customer c ON ...")
```

召回漏了（5 次调用，目录工具兜底）：

```text
recall_schema("客户复购")  → models: []
  → list_data_sources(query="客户")
  → get_model_schema(["customer", "order"])
  → run_sql(...)
```

SQL 写错（6 次调用，Agent 自修复）：

```text
run_sql(...)  → failed: UNKNOWN_COLUMN
  → get_model_schema(["sales_detail"], detail="brief")  核对列名
  → run_sql(...)  → ok
```

## 4. 工具契约

### 4.1 `list_data_sources`

工具描述（直接进模型 prompt）：

> 列出可查询的数据模型目录。只返回模型名、描述和列数，不返回列名。
> 模型较多时用 `page` 翻页；不确定用哪张表时先用 `query` 过滤。
> 这个工具只回答“有哪些数据”，不返回字段细节。

参数：

```json
{
  "type": "object",
  "properties": {
    "query": { "type": "string", "description": "可选，按名称或描述过滤" },
    "page": { "type": "integer", "minimum": 1, "default": 1 },
    "pageSize": { "type": "integer", "minimum": 1, "maximum": 50, "default": 20 },
    "includeColumns": { "type": "boolean", "default": false }
  }
}
```

模型数量会持续增长，因此目录工具从一开始就按“分页 + 投影”设计，不返回全量：

- 默认只返回 `modelCode` / `modelName` / `description` / `columnCount` 四个字段。
- `includeColumns=false` 时不带列名，避免几十张表的列一次性撑爆上下文。
- 需要看列时走 `get_model_schema`，一次最多 8 个模型。

返回：

```json
{
  "total": 42,
  "page": 1,
  "pageSize": 20,
  "hasMore": true,
  "dataSources": [
    {
      "dataSourceCode": "default",
      "modelCode": "sales_detail",
      "modelName": "销售明细",
      "description": "按订单行记录的销售流水",
      "columnCount": 28,
      "columns": []
    }
  ],
  "hint": "结果为空时用 query 换关键词，或直接调 recall_schema"
}
```

- `columns` 在 `includeColumns=false` 时恒为空数组，字段保留是为了契约稳定。
- `dataSourceCode` v1 固定为 `default`，前端与模型都不需要感知。

实现：复用 `IChatModelMetadataRepository`，新增分页查询；不复用 `DataAgentQueryService.queryAllModelsWithSchema()` 的全量加载。

### 4.2 `recall_schema`

参数：

```json
{
  "type": "object",
  "required": ["question"],
  "properties": {
    "question": { "type": "string" },
    "limit": { "type": "integer", "minimum": 1, "maximum": 20, "default": 8 }
  }
}
```

返回：

```json
{
  "models": [
    {
      "modelCode": "orders",
      "modelName": "订单明细",
      "score": 0.82,
      "columns": [
        { "id": "amount", "name": "销售额", "type": "decimal" }
      ]
    }
  ],
  "hint": "召回为空时提示改用 list_data_sources 或换关键词"
}
```

实现：包装 `TableRagService`，复用现有双路召回；召回为空时返回 `models: []`，**不回退全量 schema**。

### 4.3 `get_model_schema`

参数：

```json
{
  "type": "object",
  "required": ["modelCodes"],
  "properties": {
    "modelCodes": {
      "type": "array",
      "items": { "type": "string" },
      "minItems": 1,
      "maxItems": 8
    },
    "detail": {
      "type": "string",
      "enum": ["brief", "full"],
      "default": "brief"
    },
    "includeRelations": { "type": "boolean", "default": true }
  }
}
```

`detail=brief` 只返回列名、类型、口径标记与 `joinHints`；`detail=full` 才返回列描述、枚举值等长文本。默认走 `brief`，防止一次读 8 张表的完整描述。

工具描述（直接进模型 prompt）：

> 按 modelCode 取模型定义：字段、类型、口径公式、默认过滤，以及 `joinHints`。
> `joinHints` 是可直接照抄的 JOIN 条件；照抄时请把模型名替换成你实际使用的表别名。
> 一次最多查 8 个模型；不确定字段名时先用 `detail="brief"`，确认后再取 `full`。

返回：

```json
{
  "models": [
    {
      "modelCode": "orders",
      "modelName": "订单明细",
      "columns": [
        {
          "id": "amount",
          "name": "销售额",
          "type": "decimal",
          "metric": true,
          "formula": "pay_amount - refund_amount"
        },
        {
          "id": "order_date",
          "name": "下单日期",
          "type": "date",
          "timeField": true
        }
      ],
      "relations": [
        {
          "to": "customers",
          "on": "orders.customer_id = customers.id",
          "type": "many_to_one"
        }
      ],
      "joinHints": [
        "orders.customer_id = customers.id  -- 下单客户，多对一",
        "orders.billing_customer_id = customers.id  -- 结算客户，多对一"
      ],
      "defaultFilters": ["status <> 'cancelled'"]
    }
  ]
}
```

`joinHints` 的生成规则：

1. 从 `chat_model_relation` 双向查：既查 `from_model in (modelCodes)`，也查 `to_model in (modelCodes)`，保证从任意一侧出发都能看到。
2. 每条形如 `<左模型>.<左列> = <右模型>.<右列>  -- <description>，<join_type 中文>`，模型只需替换成自己的别名。
3. 同一对模型存在多条关系时全部列出，靠 `description` 区分，不擅自选一条。
4. 单个模型最多返回 10 条，超出按 `description` 非空优先截断，并在返回中给 `hint: "关系已截断，请用 get_model_schema 缩小范围"`。

实现：读 `chat_model_info` / `chat_model_schema` / `chat_model_relation`，按 `modelCode` 精确取。

### 4.4 `run_sql`

参数：

```json
{
  "type": "object",
  "required": ["sql"],
  "properties": {
    "sql": { "type": "string" },
    "dryRun": { "type": "boolean", "default": false },
    "outputPath": { "type": "string" },
    "maxRows": { "type": "integer", "minimum": 1 }
  }
}
```

返回：

```json
{
  "status": "ok",
  "columns": [],
  "rows": [],
  "rowCount": 10,
  "truncated": false,
  "csvPath": "data/data-query-20261208-153000.csv",
  "sql": "SELECT ..."
}
```

失败：

```json
{
  "status": "failed",
  "error": {
    "code": "UNKNOWN_COLUMN",
    "message": "Unknown column 'refund_amount'",
    "hint": "可用列：pay_amount, refund_amt"
  },
  "sql": "SELECT ..."
}
```

取消：

```json
{ "status": "cancelled", "sql": "SELECT ..." }
```

`dryRun=true` 时只做静态校验（Calcite 语法 + 模型/字段/JOIN 白名单），不连库；数据源配置允许时可额外走 `EXPLAIN`，默认关闭。

## 5. 实施步骤

### Phase 0：前置数据（1～2 天）

1. 新增 `chat_model_relation` 表（`from_model` / `from_column` / `to_model` / `to_column` / `join_type` / `description` / `enabled`），`description` 非空，`from_model` 与 `to_model` 各建索引供 `joinHints` 双向查询。
2. `chat_model_schema` 增加口径字段：`metric_formula`、`aggregation`、`default_filter`、`is_time_field`。
3. 同步 `schema.sql` 与迁移脚本。
4. 关系数据先由手工 SQL 维护，至少录入现有演示库的一条真实关系，供 `joinHints` 联调。
5. 新增 `ChatModelRelationPO` / `Mapper` / `Repository`，提供“按模型集合双向查关系”。

验收：能插入一条 `orders.customer_id = customers.id` 并在 `get_model_schema` 中读到。

### Phase 1：`list_data_sources`（2～3 天）

1. 新增 `DataQueryToolNames`。
2. 在 `IChatModelMetadataRepository` / `ChatModelMetadataRepository` 增加分页查询（`query` / `page` / `pageSize`），返回总数。
3. 新增 `ListDataSourcesTool`，投影 4 个字段，`includeColumns=true` 时才带列名。
4. 注册到 `AgentToolCollectionFactory`。
5. 单测：空列表、过滤、分页边界、`includeColumns` 投影、`hasMore`。

验收：主 Agent 能回答“你们能查哪些数据”。

### Phase 2：`recall_schema`（3～5 天）

1. 新增 `RecallSchemaTool`，经 `DataAgentQueryService.recallModels` 调用 table_rag，
   复用 `recallFromTableRag` 的默认字段合并，不复制召回语义。
2. 全量回退保留到 Phase 5，与 `get_data` 同一次下线；中间版本不制造回退窗口。
3. 单测：命中、空结果、异常降级、按得分排序。

验收：给定问题能返回候选模型与字段；召回为空时工具返回空列表与提示，不静默加载全库。

### Phase 3：`get_model_schema`（3～5 天）

1. 新增 `GetModelSchemaTool`，读模型、字段、关系、口径。
2. 支持 `detail` 裁剪与 `includeRelations`。
3. 从 `chat_model_relation` 双向生成 `joinHints`，同一对模型多条关系全部输出。
4. `joinHints` 单模型上限 10 条，超出按 `description` 非空优先截断并返回 hint。
5. 单测：单模型、多模型、反向关系、多条关系歧义、`brief`/`full` 裁剪、缺失模型。

验收：能拿到字段、口径与可直接照抄的 `joinHints`，模型不需要猜连接列。

### Phase 4：`run_sql`（5～7 天）

1. 先修 `Nl2SqlQueryService.queryData()` 的多模型假设（见 3.5）。
2. 新增 `RunSqlTool`，构造 `Nl2SqlResult` 复用 `queryData`。
3. 接入只读、模型白名单、JOIN 白名单、行数、超时、取消、落盘。
4. 抽出 `outputPath` 沙箱校验为共享 helper。
5. 同一会话数据工具串行化。
6. 单测：成功、只读拒绝、未登记模型、未声明 JOIN、超限、dryRun、取消。

验收：模型手写单表与双表 SQL 均可执行；未登记模型与未声明 JOIN 被拒绝。

### Phase 5：挂载切换与删除 `get_data`（2～3 天）

1. `AgentToolCollectionFactory`：主对话分支挂 4 个新工具，移除 `get_data`。
2. 新增 `data-query` 子 Agent 定义，`allowed_tools_json` 引用同一组名字。
3. 删除 `GetDataTool`、`GetDataToolTest`。
4. `ToolObservationFormatter` 的 `get_data` 分支改为 `run_sql`。
5. 同步 `SubAgentDefinitionToolNameContractTest`。
6. Python `nl2sql` 保留代码，不再被调用。

验收：代码中不再有 `get_data` 工具引用；契约测试通过。

### Phase 6：下线 `dataAgent`（2～3 天，前后端同一次提交）

1. 前端：删除产品类型 `dataAgent`、产品切换入口、独立 SSE 路径与相关测试。
2. 后端：删除 `AgentToolCollectionFactory` 的 `outputStyle = "dataAgent"` 分支。
3. 历史会话：保留只读渲染分支，允许打开与展示旧消息，不提供继续执行。
4. 清理 `PRODUCT_TYPE_DATA_AGENT`、`homeState`、`useConversationStream` 中的相关分支。

验收：主对话是唯一问数入口；历史 `dataAgent` 会话可打开但不可新建、不可继续执行。

### Phase 7：前端视图模型（5～7 天）

1. `resolveDataQueryViewModel` 改为从工具调用记录推导阶段（见 3.8）。
2. 右侧面板按 `run_sql` 的 `toolCallId` 独立展示。
3. 实现失败不开面板、首个成功自动打开、单轮最多 3 个面板。
4. 删除对 `dataQuery.phases` 的依赖；保留 `DataChat` 图表/表格/KPI。
5. 把约 10 处硬编码 `"get_data"` 逐个替换为 `"run_sql"` 或集合判断。
6. 更新 `DataQueryPanel.tsx` 与 `dataQueryModel.ts` 单测。

验收：主对话能看到多张独立问数卡与面板；图表、表格、CSV 下载正常。

### Phase 8：评测、回归与文档（3～5 天）

1. 建 20 条金标准，使用 H2（MySQL 模式）+ 固定种子数据：
   - 5 条单表聚合
   - 5 条双表 JOIN
   - 3 条三表 JOIN
   - 3 条 SQL 写错后修复
   - 2 条召回为空
   - 2 条口径（默认过滤、时间字段）
2. 判定标准：SQL 形状匹配 + 结果集精确匹配。
3. 增加 `chat_model_relation` 与 `chat_model_schema` 的一致性校验：关系里引用的模型与列必须存在，否则用例失败。
4. 更新文档（见第 8 节）。
5. 跑完整后端与前端目标测试。

## 6. 验证方式

### 6.1 单元测试

| 工具 | 用例 |
| --- | --- |
| `list_data_sources` | 空、过滤、分页边界、`includeColumns` 投影 |
| `recall_schema` | 命中、空、异常、无全量回退 |
| `get_model_schema` | 单模型、多模型、反向关系、多条关系歧义、`brief`/`full`、缺失 |
| `run_sql` | 成功、只读拒绝、未登记模型、未声明 JOIN、超限、dryRun、取消、串行 |

### 6.2 集成场景

| 场景 | 期望 |
| --- | --- |
| 单表聚合 | 一次 `recall_schema` + `get_model_schema` + `run_sql` 成功 |
| 双表 JOIN | 生成 `orders JOIN customers`，结果正确 |
| 召回为空后走目录 | `list_data_sources(query=...)` 找到目标模型并完成查询 |
| `joinHints` 照抄 | 模型按 hint 生成 JOIN，`run_sql` 通过白名单校验 |
| 未声明 JOIN | `run_sql` 返回 `UNDECLARED_JOIN` |
| SQL 写错 | 返回结构化错误，第二次修正后成功 |
| 召回为空 | 返回空候选与 hint，不加载全库 |
| 取消 | 查询中断，返回 `cancelled` |

### 6.3 回归检查

```powershell
rg -n "get_data" --glob "!**/target/**" --glob "!**/node_modules/**" .
rg -n "dataAgent" --glob "!**/target/**" --glob "!**/node_modules/**" .
pnpm --dir ui exec tsc -b
pnpm --dir ui test
mvn -pl Cute-agent-infrastructure -am test "-Dtest=DataQueryGoldenCaseTest" "-Dskip.tests=false" "-DskipITs"
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

通过标准：无 `get_data` 工具引用；`dataAgent` 只剩历史只读渲染兼容；前端构建通过；目标测试全绿；文档检查 0 failures。

## 7. 风险与回滚

| 风险 | 影响 | 缓解 |
| --- | --- | --- |
| 模型不写 SQL 或写错 | 取数失败率上升 | 工具描述给示例；`run_sql` 返回结构化错误与 hint |
| 多模型字段冲突 | 列元数据错乱 | 先验证 `columnId` 唯一性；否则用 `别名.列名` |
| 上下文膨胀 | 成本与延迟上升 | 预览限 200 行 / 20k 字符；schema 按需取 |
| JOIN 滥用 | 慢查询 | 表数上限 3；JOIN 白名单；超时；串行 |
| `joinHints` 与物理表漂移 | 表改名或删列后提示仍指向旧列，模型照抄即报错 | Phase 8 增加一致性校验：`chat_model_relation` 的列必须存在于 `chat_model_schema`，缺失时启动日志告警 |
| `joinHints` 多条路径歧义 | 同一对模型存在多条关系，模型选错导致行数翻倍 | 强制 `description` 非空；`joinHints` 全部列出不自动选择；`run_sql` 仍按 JOIN 白名单校验 |
| 一手删 `dataAgent` 漏改分支 | 旧会话白屏 | Phase 6 前后端同一次提交；历史只读渲染单测 |
| 前端硬编码漏改 | 面板不出现 | 用 `rg` 全量扫描 `get_data`；逐个替换后跑全量前端测试 |

回滚方式：按 Phase 提交，回滚 = revert 对应提交；不设运行时双路径开关。

## 8. 文档影响

- 新增/更新：`docs/reference/tool-catalog.md`、`docs/architecture/runtime/` 取数链路说明、`docs/reference/test-suite-map.md`
- 是否需要更新能力地图：是（取数能力从单工具变为 4 原子工具；`dataAgent` 独立页下线）
- 是否需要更新架构文档：是（工具挂载、前端阶段推导、`dataAgent` 下线）
- 是否需要更新参考文档：是（工具契约、表结构、事件）
- 是否需要写决策记录：是（ADR：放弃内部 Workflow，改为 Agent 写 SQL；下线 `dataAgent`）
- 是否需要更新 known-drift：是（`get_data` / `dataAgent` 历史描述标记为已退役）
- 是否需要重跑 zread：否
- 验证人 / 日期：wwz / 2026-12-08

## 9. 结论与遗留项

### 9.1 结论

- 取数能力从“一个不可组合的工具”变成“4 个可组合的原子工具”。
- 主对话 Agent 与 `data-query` 子 Agent 共用同一套工具名，行为一致。
- `get_data` 与 `dataAgent` 独立页一起下线，主对话成为唯一问数入口。
- 执行内核与安全边界保持不变，模型成为 SQL 的作者。

### 9.2 遗留项

| 项 | 说明 | 建议 |
| --- | --- | --- |
| Q→SQL 记忆 | 本次不做 | 另立计划，复用 Qdrant |
| 行/列权限 | 本次不做 | 另立计划，在 `run_sql` 前加策略 |
| 评测集扩充 | 本次 20 条 | 上线后按失败样本补到 50 条 |
| 语义层完整度 | Phase 0 只补 4 个字段 | 后续按指标数量扩展 |
| `nl2sql` 删除 | 保留一个版本 | 下个版本删除 Java 调用与 Python 端点 |
| 历史 `dataAgent` 只读兼容 | 保留一个版本 | 下个版本删除渲染分支 |
| 关系表人工维护 | `joinHints` 的质量完全取决于 `chat_model_relation` 是否填全 | 上线后按 `UNDECLARED_JOIN` 错误反查补录；后续可考虑从数据库外键自动导入 |
| 关系一致性启动校验 | 本版未实现；`chat_model_relation` 引用的列若已从 `chat_model_schema` 删除，`joinHints` 会失真 | 下个版本增加启动告警：逐条校验模型与列存在，缺失时打 warn 不阻塞启动 |
| Statement 级取消 | 执行端口无 cancel 句柄，取消只能等 JDBC 超时 | 下个版本给 `DataQueryExecutionPort` 增加可取消句柄 |
| 同会话数据工具串行 | 本版未加 Semaphore；一轮内并发 `run_sql` 可能同时打库 | 下个版本按 sessionId 串行化 `run_sql` |
| 金标准“空召回” | H2 用例覆盖的是空结果；真正的召回为空由 `RecallSchemaToolTest` / `DataAgentQueryServiceNullSafetyTest` 覆盖 | 后续补一条端到端链路用例（table_rag 返回空 → 目录兜底 → `run_sql`） |

## 10. 实施进度

| Phase | 状态 | 已落地 |
| --- | --- | --- |
| 0 | 已完成 | `chat_model_schema` 4 个口径字段；`chat_model_relation` 表与迁移 `20261208_data_query_atomic_tools.sql`；`ChatModelRelationPO` / `ChatModelRelationMapper` / `ChatModelRelationRepository`；元数据读写映射已带上口径字段 |
| 1 | 已完成 | `DataQueryToolNames`；`ListDataSourcesTool`（分页、投影、`hasMore`、空结果 hint）；主对话工具集合已挂载；`ListDataSourcesToolTest`、`ChatModelCatalogRepositoryTest` |
| 2 | 已完成 | `RecallSchemaTool`；`DataAgentQueryService.recallModels`（table_rag + 默认字段合并，无全量回退）；`DataQuerySchema.score`；`RecallSchemaToolTest`、`DataAgentQueryServiceNullSafetyTest` 补充用例 |
| 3 | 已完成 | `GetModelSchemaTool`；`IChatModelMetadataRepository.listDistinctModels(Collection)`；`detail=brief/full`；双向 `joinHints`（单模型 10 条上限）；`GetModelSchemaToolTest` |
| 4 | 已完成 | `Nl2SqlQueryService` 多模型重写（按编码长度倒序、子查询别名按模型区分、别名/裸列解析、歧义不猜）；`DataAgentQueryService.runSql` / `validateSql`；`RunSqlTool`（CSV、artifact、dryRun、行数上限）；`DataAgentQueryServiceRunSqlTest`、`RunSqlToolTest`、`Nl2SqlQueryServiceTest` 多表用例 |
| 5 | 已完成 | `GetDataTool` / `GetDataToolTest` 删除；主对话与 `data-query` 子 Agent 共用 4 个工具名；`ToolObservationFormatter` 改为 `run_sql` 紧凑投影；`application-prod/eval.yml` 默认工具列表同步 |
| 6 | 已完成 | 前端删除 `dataAgent` 产品类型、入口、`outputStyle`、独立 SSE 与 `parseDataChatEvent`；历史 `dataAgent` 会话保留只读渲染，不再渲染输入框；后端 `outputStyle` 分支与请求映射删除 |
| 7 | 已完成 | `resolveDataQueryViewModel` 改为按同一轮工具调用推导阶段与尝试序号；每次 `run_sql` 独立面板；失败与 dry-run 不开面板；首个成功抢焦点、后续只新增 tab；单轮上限 3 个；按列类型推断图表轴；`DataQueryPanel` / `dataQueryModel` / `streamState` / `workspaceTabSentinel` 测试同步 |
| 8 | 已完成 | `DataQueryGoldenCaseTest`：H2 MySQL 模式 + 固定种子数据，20 条金标准场景（5 单表、5 双表、3 三表、3 修复对、2 空结果、2 口径/时间），同时校验 SQL 形状与结果集 |

实现备注：

- 目录查询在 `ChatModelInfoMapper` 内用 `MAX(id) GROUP BY code` 取每个模型最新一条，字段数用相关子查询统计，避免全量加载。
- 关系查询用 `enabled = 1 AND (from_model IN ... OR to_model IN ...)` 双向命中，为 Phase 3 的 `joinHints` 预留。
- `recall_schema` 不复制召回语义：`DataAgentQueryServiceImpl` 拆出 `recallFromTableRag`（召回 + 默认字段合并），
  `recallModelSchema` 在其上保留全量回退，`recallModels` 直接返回空列表。
- 全量回退与 `get_data` 一起在 Phase 5 删除，避免中间版本召回为空时无字段可用。
- `joinHints` 的 `defaultFilters` 从列级 `default_filter` 去重收集；同一关系只输出一次，
  单模型超过 10 条时截断并返回提示。
- `run_sql` 的 JOIN 白名单优先做列级匹配（`conditionIdentifiers` 可用时）；
  Calcite 条件退化为序号形式时，至少要求模型对已登记。
- 本期未实现 Statement 级取消与同会话数据工具串行：执行端口没有 cancel 句柄，
  需要改 `DataQueryExecutionPort` 契约，单独立项；当前依赖 Run 级取消 + 查询超时兜底。
