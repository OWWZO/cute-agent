---
title: 数据查询与 RAG 架构
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: dataquery + rag + qdrant + elasticsearch + jdbc
source_zread:
supersedes:
superseded_by:
---

# 数据查询与 RAG 架构

## 它解决什么问题

本文说明项目里的“数据 Agent”不是普通聊天接口，而是一条从自然语言到 schema 召回、SQL 生成、只读执行、向量召回、SSE 事件输出的完整链路。

## 当前系统怎么做

入口是 `DataAgentController`，提供模型列表、schema 查询、向量召回、ES 列值召回、NL2SQL 构造、SQL 预览、普通 chat 和 SSE chat。应用层由 `DataAgentApplicationService` 编排，领域层由 `DataAgentQueryServiceImpl`、`Nl2SqlQueryService`、`TableRagService`、`VectorService`、`SchemaRecallService` 等组件承担。

基础设施层有四条外部能力：

- JDBC：连接 MySQL / ClickHouse / H2，读取 catalog 和执行查询。
- Qdrant：向量召回，承担 schema / 文档向量的存取。
- Elasticsearch / OpenSearch 兼容接口：列值召回。
- HTTP embedding：把文本转成向量。

## 模块边界

- `Cute-agent-trigger/.../http/dataagent/`：HTTP / SSE 入口与 VO、mapper。
- `Cute-agent-case/.../application/agent/dataquery/`：用例编排、command/result、请求映射。
- `Cute-agent-domain/.../agent/rag/`：schema、NL2SQL、SQL 只读守卫、向量和 embedding 领域服务。
- `Cute-agent-infrastructure/.../dataquery/`：JDBC、Qdrant、ES、embedding 的外部适配。

## 主调用链

1. 前端或外部调用 `DataAgentController.chatQuery` / `apiChatQuery` / `testQuery`。
2. `DataAgentRequestMapper` 把 VO 转成 `DataAgentChatCommand` / `DataQueryCommand`。
3. `DataAgentApplicationService` 调用领域服务。
4. 领域服务先召回 schema 或列值，把候选信息送给模型生成 SQL 或查询计划。
5. `SqlReadOnlyGuard` 检查 SQL 是否只读，避免写操作进入执行路径。
6. `JdbcDataProvider` 执行 SQL，`JdbcDialect` 负责分页、fetchSize、最大行数和超时约束。
7. 结果经 `DataQueryMapper` 和 `DataAgentResponseMapper` 回给 HTTP/SSE。

向量召回路径则从 `VectorRecallRequestVO` 开始，经 `ColumnSchemaRecallCommand` 到 `QdrantVectorAdapter`；列值召回路径经 `ColumnValueRecallCommand` 到 `ElasticsearchColumnValueAdapter`。

## 数据流 / 状态流

核心数据对象包括：

- `DataQuerySchema` / `DataQueryTable` / `DataQueryTableColumn`：外部库 schema。
- `Nl2SqlQuery` / `Nl2SqlResult`：自然语言到 SQL 的中间结构。
- `SqlExecutionResult` / `DataQueryResult`：执行结果。
- `VectorSearchRequest` / `VectorSearchHit` / `VectorSchemaPayload`：向量召回请求与载荷。
- `DataQueryStreamEvent`：SSE 阶段事件。

稳定配置口径以 `application.yml`、`application-prod.yml`、配置类和环境变量为准；`application-dev.yml` 本地可能存在但未跟踪，不作为稳定证据源。`data-agent` 段包含 ES、Qdrant、embedding 等外部地址。配置错误通常表现为能力降级，而不是主 Agent 不可用。

## 关键不变量

- SQL 必须只读；写操作不能进入 data agent 执行链。
- 不同 JDBC dialect 必须遵守统一的行数、超时、分页和 fetchSize 上限。
- schema 召回、列值召回、向量召回都是辅助信息，不应直接等同于可信最终答案。
- 外部 ES / Qdrant / embedding 不可用时，应降级并保留错误边界，不能污染主对话链路。
- VO / command / result 的 mapper 是契约边界，新增字段必须同时补映射测试。

## 已知偏差

- `docs/Elasticsearch-配置说明.md` 是专项配置说明，不应覆盖本文中的领域边界。
- `DataAgent` 相关代码里有 legacy boundary 测试，说明这块存在历史路径兼容；不要在未核对测试前直接删除旧入口。
- Qdrant 与 ES 配置中含有外部地址示例，部署时必须以环境变量或实际配置文件为准。

## 相关决策

- 数据查询保留独立领域包 `rag`，不并入主 Agent 运行时。
- JDBC 方言与 catalog 都通过 loader/factory 扩展，避免在上层服务里写死数据库类型。
- 能力不可用时优先降级，而不是让主对话整体失败。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/dataagent/DataAgentController.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/dataquery/DataAgentApplicationService.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/DataAgentQueryServiceImpl.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/SqlReadOnlyGuard.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/dataquery/vector/QdrantVectorAdapter.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/dataquery/elasticsearch/ElasticsearchColumnValueAdapter.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/dataquery/provider/jdbc/JdbcDataProvider.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/dataagent/DataAgentApplicationServiceTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/dataagent/DataQuerySqlParserTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/rag/Nl2SqlQueryServiceTest.java`
  - `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/dataquery/jdbc/dialect/JdbcDialectStatementLimitsTest.java`
- 修改检查清单：
  - 是否影响 SQL 只读判断？
  - 是否影响 JDBC 方言上限或分页语义？
  - 是否影响 schema / 列值 / 向量三类召回的边界？
  - 是否同步更新 VO、command、result 映射测试？
  - 外部能力不可用时是否仍然可降级？
