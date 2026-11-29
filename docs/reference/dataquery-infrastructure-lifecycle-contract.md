---
title: DataQuery 基础设施生命周期与 SQL 解析契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: dataquery infrastructure and rag services
source_zread:
supersedes:
superseded_by:
---

# DataQuery 基础设施生命周期与 SQL 解析契约

## 适用范围

`docs/architecture/dataquery-rag.md` 说明 DataQuery 主链路。本文补齐 JDBC 连接池、列值索引、向量集合、embedding 健康检查和 SQL 结构化解析的实现级边界。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/dataquery/jdbc/connection/JdbcConnectionPools.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/service/ColumnValueSyncService.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/service/VectorIndexService.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/service/TextEmbeddingService.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/sql/SqlParserUtils.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/dataquery/initialization/DataAgentInitializationApplicationService.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/service/ChatModelInfoService.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/dataquery/provider/jdbc/JdbcDataMetaProvider.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/dataagent/DataQuerySqlParserTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/SqlParserUtilsTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/rag/sql/SqlParserUtilsSubqueryFromTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/rag/TextEmbeddingServiceNullTextTest.java`
  - `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/dataquery/embedding/HttpTextEmbeddingAdapterTest.java`
- 已知漂移：
  - `application-dev.yml` 可能存在但未跟踪，不作为稳定配置证据源。

## JDBC 连接池

`JdbcConnectionPools` 按配置 key 缓存连接池 wrapper：

- 配置未刷新时复用现有池。
- 配置刷新后创建新的 wrapper。
- 旧 wrapper 不立即关闭，而是 `retire()`，等 lease 归零再关闭，避免正在执行的查询被强制掐断。

## 列值索引

`ColumnValueSyncService` 在初始化和同步前检查 `columnValueIndexAdminPort.isAvailable()`：

- 不可用时不静默写空数据，初始化/重建抛明确异常。
- 同步路径在索引不可用或端口缺失时记录告警并跳过，避免主查询链路整体失败。

## 向量索引与 embedding

- `VectorIndexService` 保证创建的 collection 使用 cosine distance；接口没有显式 metric 参数，因此实现必须自己保证语义。
- `TextEmbeddingService.healthCheck()` 使用 30 秒 TTL 缓存，避免高频探针压垮外部服务。
- 单条文本为 null 时直接返回 null，防止 `List.of(null)` 在进入 try/catch 前抛 NPE。
- 批量向量化失败返回 null 并告警，由上层按能力降级处理。

## SQL 解析

`SqlParserUtils` 基于 Calcite 解析 MySQL / ClickHouse 方言：

- 方言影响解析配置，不改变统一 `SqlModel` 结构。
- JOIN、子查询、UNION、CTE 统一折叠为 FromTable 链。
- 无 FROM 的子查询（如 `SELECT 1`）按别名表返回，不能解引用 null。
- 解析结果按列、来源、过滤、分组、排序分段填充。

## 启动初始化编排

`DataAgentInitializationApplicationService.initialize()` 按固定顺序准备向量、列值索引、
模型元数据和 Skill registry：

- `forceRefresh=true` 时，Qdrant 或 ES 初始化失败会直接终止启动，不允许带残缺索引继续服务。
- `forceRefresh=false` 时，向量/ES 初始化失败只降级禁用对应能力，主启动流程继续。
- 模型元数据刷新会清理旧 metadata/schema；已有元数据且非强制刷新时跳过重建。
- `ChatModelInfoService` 把向量写入和列值同步放到 `afterCommit`，避免占着数据库连接做 embedding。
- Skill registry 初始化失败只记录错误，不阻断 DataQuery 主能力。

## 关键不变量补充

- 强制刷新是严格模式，非强制刷新是降级模式，两者不能混用。
- 外部索引同步必须发生在事务提交后。
- 模型元数据清理与重建必须成对，避免半新半旧的 schema。

## 关键不变量

- 连接池刷新必须等 lease 归零才能关闭旧池。
- 索引不可用要区分“初始化失败”和“同步跳过”。
- embedding 健康检查要有 TTL，null 文本要在入口处理。
- SQL -IR 转换不能依赖 Calcite AST 继续向下传播。

## 变更记录

- 2026-11-29：根据第 33 轮只读审计新增。
