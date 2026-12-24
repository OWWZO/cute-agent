---
title: 问数语义层与 dry-plan 增强计划
type: plan
status: active
owner: wwz
created: 2026-12-09
last_reviewed: 2026-12-09
scope: Cute-agent / domain + infrastructure + app + docs
supersedes:
superseded_by:
---

# 问数语义层与 dry-plan 增强计划

> 2026-12-22 计划审计确认已完成，归档。

> 目标：在“4 个原子工具 + Agent 自己写 SQL”的骨架上，补齐三块与 WrenAI 差距最大的能力：
> **真 EXPLAIN 的 dry-plan**、**列值分布画像**、**指标字典与确定性展开**。
>
> 原则：不引入 MDL / wren-core / sqlglot，不做立方体（cube），不改 Agent 工具面，
> 不改执行内核与安全边界；所有新增能力都必须能被模型“看见并照抄”，而不是靠猜。

## 0. 一页结论

| 项 | 结论 |
| --- | --- |
| 工具面 | 仍是 4 个原子工具，不新增工具名 |
| `run_sql` | `dryRun=true` 从“静态校验”升级为“静态校验 + 真实 EXPLAIN”；支持 `metric:<code>` 占位符 |
| `get_model_schema` | 新增 `includeValues`（列值分布）与 `metrics`（指标字典） |
| 指标 | 新增 `chat_metric` 表；列级 `metric_formula` 继续保留并继续返回 |
| 值画像 | 默认按需采样（有界、只读、可失败降级）；ES 同步从“任意 1 万条”改为“按频次 top-N” |
| 成本 | 约 4～5 个工作日 |
| 不做 | MDL 全量编译、cube 预定义、行/列权限、Q→SQL 记忆 |

## 1. 背景与现状

### 1.1 已经有的地基

| 能力 | 现状 | 代码位置 |
| --- | --- | --- |
| 列级口径公式 | `chat_model_schema.metric_formula` / `aggregation` 已存在，并已作为 `formula` 返回 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/data/GetModelSchemaTool.java:200` |
| 默认过滤 / 同义词 / 时间字段 | 已存在并返回 | 同上 `:215` |
| 列值索引 | 保存模型时把列值写进 ES，召回链路在用 | `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/dataquery/elasticsearch/ElasticsearchColumnValueSyncAdapter.java:43` |
| JOIN 提示 | `chat_model_relation` 双向查询，已返回 `joinHints` | `GetModelSchemaTool.java:170` |
| 只读边界 | 只读 SELECT + 模型白名单 + 最多 3 表 + JOIN 白名单 | `DataAgentQueryServiceImpl.java:273` |
| dryRun | 只做静态校验，不连库 | `RunSqlTool.java:96` |

### 1.2 三个真实缺口

1. **dry-plan 是假的**：`dryRun` 不连库，列名拼错、函数不存在、JOIN 类型不匹配这类错误，
   要等真正执行才暴露，模型白烧一轮。
2. **值画像没被用起来**：`syncColumnValues` 用 `GROUP BY 列 LIMIT 10000`，
   既没有频次，也没有基数门禁；高基数列会往 ES 灌一万条垃圾，低基数列又没有“哪个值最常见”的信息；
   更关键的是，`get_model_schema` 完全不返回列值，模型只能靠 `few_shot` 手填字符串猜。
3. **口径只走到“字段级提示”**：`formula` 是给模型看的字符串，模型要自己拼；
   拼错、套两层聚合、漏掉默认过滤，都没有任何机制拦截。跨列指标（毛利率）无法表达。

## 2. 目标与非目标

### 2.1 目标

- `run_sql(dryRun=true)` 能返回数据库真实执行计划，并且不返回数据行。
- `get_model_schema(includeValues=true)` 能返回候选列的 top 值 + 频次，并明确标注是否截断。
- 指标可以按编码引用（`metric:<metricCode>`），由后端确定性展开为口径表达式；
  展开结果、命中指标、遗漏的默认过滤都以结构化字段回给模型。
- 所有新增能力在依赖缺失（无元数据库、无执行端口）时降级，不影响取数主链路。

### 2.2 非目标

- 不做 MDL 模型/字段/关系/指标/方言的完整编译链路。
- 不做 `query_cube` 式立方体，不新增“指标查询”工具名。
- 不做行/列权限、不做 Q→SQL 记忆、不做自动澄清。
- 不改变 `run_sql` 的只读、模型白名单、3 表上限、JOIN 白名单四条安全不变量。

## 3. Phase 1：dry-plan（真实执行计划）

### 3.1 端口与实现

```java
// DataQueryExecutionPort
/** 只执行 EXPLAIN，返回计划行；实现方必须保证不会真正取数。 */
SqlExecutionResult explain(String sql);
```

- `DataQueryExecutionAdapter` 实现：`query("explain " + sql, 50)`。
- 方言：MySQL / ClickHouse / H2 均支持 `EXPLAIN <select>`；PostgreSQL 用 `EXPLAIN <select>` 同样可用。
- **禁止** `EXPLAIN ANALYZE`：入口只拼接固定前缀，不接受调用方传入前缀。

### 3.2 领域服务

```java
// DataAgentQueryService
/** 先做静态校验，再执行 EXPLAIN；返回计划行，不返回数据。 */
SqlExecutionResult explainSql(String sql);
```

- 复用 `validateReadOnlySql`，保证“能 EXPLAIN 的 SQL 一定能通过 run_sql 的静态校验”。
- 执行异常时抛出 `IllegalArgumentException`，消息取 JDBC 原始错误（`Unknown column` 等），
  让模型拿到可修复的信号。

### 3.3 工具语义

`run_sql(dryRun=true)` 返回：

```json
{
  "status": "ok",
  "dryRun": true,
  "ok": true,
  "sql": "select ...",
  "expandedSql": "select sum(pay_amount - refund_amount) ...",
  "planRows": ["...估执行计划文本..."],
  "hint": "静态校验与执行计划均通过，未取数"
}
```

- `dryRun=false` 时行为不变。
- EXPLAIN 失败返回 `status=failure` + 数据库原文错误。
- 计划行最多返回 20 行 / 4000 字符，超出截断并标记。

### 3.4 测试

- 端口实现：断言 SQL 前缀是 `explain `，且 limit 固定。
- 领域服务：静态校验失败时不调用端口；端口失败时抛 `IllegalArgumentException` 且带原始消息。
- 工具：`dryRun=true` 走 `explainSql`，不调用 `runSql`；失败时 `status=failure`。

## 4. Phase 2：值画像

### 4.1 按需采样（给 Agent 看）

```java
// DataAgentQueryService
/**
 * 采样某列的值分布：按频次倒序，最多返回 limit+1 行用于判断是否截断。
 * 只读、有界；模型/列不存在时抛 IllegalArgumentException。
 */
List<Map<String, Object>> sampleColumnValues(String modelCode, String columnId, int limit);
```

SQL 形状（物理表名来自 `ChatModelInfo.content`，`type=sql` 时包成子查询）：

```sql
select <columnId> as c_value, count(*) as c_count
from <table-or-subquery>
where <columnId> is not null
group by <columnId>
order by c_count desc
limit <limit+1>
```

### 4.2 工具暴露

`get_model_schema` 新增参数 `includeValues`（默认 `false`）：

- 只在 `detail=full` 时生效，避免 brief 调用被拖慢。
- 候选列筛选顺序：
  1. `few_shot` 非空（人工已标注为枚举）；
  2. 列名命中 `status/type/level/channel/region/city/source/category/is_/flag`；
  3. `data_type` 属于字符串类。
- 跳过：时间字段、指标列、`analyze_suggest = -1`。
- 有界：每模型最多 3 列，单次调用最多 10 列；每列 `limit=10`。
- 单列采样失败只记 `valuesError`，不影响整次工具调用。

返回：

```json
{
  "values": [{ "value": "华东", "count": 1203 }],
  "valuesTruncated": true
}
```

### 4.3 ES 同步修正

把 `syncColumnValues` 的 SQL 从：

```sql
select c from t where c is not null group by c limit 10000
```

改为：

```sql
select c as value, count(*) as cnt
from t where c is not null
group by c
order by cnt desc
limit 2001
```

- 文档里增加 `count` 字段，供后续排序/展示。
- 超过 2000 个不同值时，只保留频次最高的 2000 个，避免高基数列把索引打爆。
- 不改变调用时机（仍是模型元数据保存后触发，且受 `sync_value_fields` 白名单约束）。

### 4.4 隐私与成本

- 默认只在 `sync_value_fields` 白名单列上同步，本次不扩大范围。
- 按需采样只发生在 Agent 显式请求 `includeValues=true` 时；
  单列一次 `GROUP BY`，最多 10 列。
- 采样失败（超时、权限）返回 `valuesError`，不重试、不阻塞。

## 5. Phase 3：指标字典与确定性展开

### 5.1 表结构

```sql
CREATE TABLE IF NOT EXISTS chat_metric (
  id bigint NOT NULL AUTO_INCREMENT,
  metric_code varchar(100) NOT NULL,
  display_name varchar(200) NOT NULL,
  synonyms varchar(500) DEFAULT NULL,
  model_code varchar(50) NOT NULL,
  formula varchar(1000) NOT NULL,
  aggregation varchar(20) DEFAULT NULL,
  unit varchar(20) DEFAULT NULL,
  time_column varchar(100) DEFAULT NULL,
  default_filter varchar(500) DEFAULT NULL,
  description varchar(500) DEFAULT NULL,
  status tinyint NOT NULL DEFAULT '1',
  PRIMARY KEY (id),
  UNIQUE KEY uk_chat_metric_code (metric_code),
  KEY idx_chat_metric_model (model_code, status)
);
```

与列级 `metric_formula` 的分工：

- 列级公式继续用于“这一列本身怎么算”（如 `sales_amount` 列 = `pay_amount - refund_amount`），
  `get_model_schema` 已返回。
- `chat_metric` 用于“跨列/可命名的业务指标”（如 `gross_margin`），允许引用同模型多个列。

### 5.2 领域契约

```java
// IChatMetricRepository
List<ChatMetric> listEnabledByModels(Collection<String> modelCodes);
List<ChatMetric> listEnabledByCodes(Collection<String> metricCodes);
```

`ChatMetric` 字段：`id / metricCode / displayName / synonyms / modelCode / formula /
aggregation / unit / timeColumn / defaultFilter / description`。

### 5.3 工具暴露

`get_model_schema` 每个模型增加 `metrics`：

```json
{
  "metrics": [
    {
      "code": "sales_amount",
      "name": "销售额",
      "formula": "pay_amount - refund_amount",
      "aggregation": "sum",
      "unit": "CNY",
      "defaultFilter": "status <> 'cancelled'",
      "timeColumn": "order_date"
    }
  ]
}
```

工具描述补一句：`指标可用 metric:<code> 引用，run_sql 会展开成口径公式`。

### 5.4 占位符展开

位置：`RunSqlTool` 执行前；展开后再走原有静态校验与执行。

```java
MetricPlaceholderExpander.expand(sql, metricsByCode)
  → ExpandedSql { sql, metricCodes, warnings }
```

规则：

1. 只识别引号外（`'`、`"`、`` ` ``）的 `metric:<code>`，避免误伤字符串字面量与注释。
2. 替换为 `(<formula>)`；多个占位符去重记录。
3. 未知编码：直接失败，返回“未登记的指标：xxx”，不猜、不忽略。
4. 展开后 SQL 若与原 SQL 相同，不写 `expandedSql` 字段。
5. 展开后检查每个指标的 `default_filter` 是否出现在 SQL 中（忽略大小写与空白），
   缺失时追加 `metricWarnings`（非阻塞）。
6. 指标所属 `model_code` 必须出现在 SQL 的模型集合里；不在时报错
   “指标 X 属于模型 Y，但 SQL 未使用该模型”。

### 5.5 测试

- 展开器纯函数测试：单位置、多位置、大小写、字符串字面量内不替换、未知编码、默认过滤告警。
- 工具测试：`metric:` 出现在 observation 的 `expandedSql` 与 `expandedMetrics` 中；
  未知指标返回 failure 且不调用 `runSql`。
- 仓储测试：按模型/编码查询（MyBatis 层用现有 H2 集成测试模式，若成本高则只做 mapper SQL 断言）。

## 6. 安全与不变量

| 不变量 | 保证方式 |
| --- | --- |
| 只读 | `validateReadOnlySql` 不变；EXPLAIN 只拼固定前缀，不接受外部前缀；禁止 ANALYZE |
| 不返回数据 | `explain` 只回计划行；`sampleColumnValues` 只回值 + 计数 |
| 有界 | EXPLAIN 20 行 / 4000 字符；值采样 10 列 × 10 值；ES 同步 2000 值 |
| 不猜 | 未登记指标直接失败；JOIN 仍必须命中白名单 |
| 可降级 | 指标仓储/执行端口缺失时，相关字段缺省，不影响原有 4 工具 |

## 7. 兼容与回滚

- `chat_metric` 是新增表，旧数据无影响；空表时 `metrics` 字段缺省。
- `dryRun` 语义从“静态校验”扩展为“静态校验 + EXPLAIN”，
  对现有调用方是兼容的（字段只增不减）。
- `syncColumnValues` 的 SQL 变化只影响索引内容，不影响召回接口契约。
- 回滚按 Phase 独立：每块都可单独 revert，不设运行时开关。

## 8. 文档影响

- 新增/更新：`docs/reference/tool-catalog.md`（`run_sql` / `get_model_schema` 参数与返回）、
  `docs/architecture/dataquery-and-get-data-landing.md`（dry-plan、值画像、指标展开）、
  `docs/reference/database-schema.md`（`chat_metric`）、
  `docs/reference/test-suite-map.md`（新增测试）。
- 能力地图：是（问数从“能查”升级为“口径可控、可预检”）。
- 决策记录：是（ADR：为什么只做指标片段替换，不做 MDL 编译）。

## 9. 验收标准

1. `run_sql(dryRun=true)` 在列名错误时返回数据库原始错误，且不产生 CSV。
2. `get_model_schema(detail=full, includeValues=true)` 返回 ≤10 列、每列 ≤10 个值，
   截断时 `valuesTruncated=true`；单列失败不影响其他列。
3. `metric:sales_amount` 能被展开为 `(pay_amount - refund_amount)`；
   字符串 `'metric:sales_amount'` 不被替换；未知指标直接失败。
4. 上述行为都有单测；`mvn -q -pl Cute-agent-domain -am test` 与
   `mvn -q -pl Cute-agent-infrastructure -am test` 全绿。
5. `scripts\check-docs.ps1` 输出 `failures: 0`、`broken links: 0`。

## 10. 实施进度

| Phase | 状态 | 已落地 |
| --- | --- | --- |
| 1 dry-plan | 已完成 | `DataQueryExecutionPort.explain`（固定 `explain ` 前缀、50 行上限）；`DataAgentQueryService.explainSql` 先静态校验再用 JDBC 原始错误抛 `IllegalArgumentException`；`RunSqlTool` 的 `dryRun` 返回 `planRows`（20 行 / 4,000 字符）与 `planTruncated`；`DataQueryExecutionAdapterTest`、`DataAgentQueryServiceRunSqlTest`、`RunSqlToolTest` 保护 |
| 2 值画像 | 已完成 | `DataAgentQueryService.sampleColumnValues`（`group by` + `order by count desc` + `limit limit+1`，20 值硬顶）；`get_model_schema` 新增 `includeValues`，只采样枚举倾向列（每列 10 值、每模型 3 列、单次 10 列），单列失败降级 `valuesError`；ES 同步改为按频次 top-2000 并写入 `count` |
| 3 指标字典 | 已完成 | `chat_metric` 表 + `ChatMetric` / `ChatMetricPO` / `ChatMetricMapper` / `ChatMetricRepository`；`get_model_schema` 返回 `metrics`；`MetricPlaceholderExpander` 引号感知展开 `metric:<code>`，未知指标与跨模型引用直接失败，缺默认过滤给 `metricWarnings`；`RunSqlTool` 回传 `expandedSql` / `expandedMetrics` |

实现备注：

- 展开发生在 `RunSqlTool`，执行内核（`Nl2SqlQueryService.queryData`）未改动：
  展开后的 SQL 仍走原有模型白名单、3 表上限、JOIN 白名单与表名重写。
- 指标查询失败（元数据库不可用）时降级为“不展开 + `metricWarnings`”，
  不让问数主链路因为指标字典不可用而整体失败；未知指标仍然硬失败。
- 值采样的 `limit` 在服务端被夹到 1～20；工具侧再按“多取一行判断截断”处理。
- ES 同步的 SQL 从 `LIMIT 10000` 改为 `ORDER BY cnt DESC LIMIT 2000`，
  高基数列不再灌入任意值；文档额外带 `count` 供后续排序。
- 新增 `chat_metric` 的迁移 `db/migrations/20261209_chat_metric.sql`；
  空表时 `metrics` 字段缺省，旧行为不变。
- 迁移已在本地运行库 `ai-agent-station` 执行并核对：`chat_metric` 12 列、唯一键
  `uk_chat_metric_code`、索引 `idx_chat_metric_model` 均存在，初始 0 行。
- `ChatMetricMapper` 使用 camelCase 别名，不依赖 `map-underscore-to-camel-case` 配置；
  `ChatMetricRepositoryTest` 覆盖空集合短路、PO→领域映射与空结果。
- 追加：`ChatMetricAdminController` 提供最小管理面
  （列表查询、新增、更新、按 id 删除，路由前缀 api/v1/admin/chat-metrics）；
  编码格式、重复编码、模型归属、聚合方式与状态由
  `ChatMetricAdminApplicationService` 校验，写入直接生效（工具每次读库，无缓存）。

