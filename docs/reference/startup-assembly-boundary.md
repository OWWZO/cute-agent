---
title: 启动期装配边界与初始化顺序
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: app startup bootstrap, data agent init, run reconcile and LTM wiring
source_zread:
supersedes:
superseded_by:
---

# 启动期装配边界与初始化顺序

## 它解决什么问题

启动期决定“启动后哪些能力真的可用”和“哪些部署模式安全”。H2 初始化、DataAgent embedding 维度、孤儿运行对账和 LTM 运行时绑定分散在不同配置类里，本文把它们收口成一页参考。

## 适用范围

- `DataAgentInitRunner` 的 `CommandLineRunner` 顺序。
- H2 schema / data 初始化。
- 启动后孤儿运行对账。
- LTM flush / review 配置、绑定与解绑。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-app/src/main/java/org/wwz/ai/config/cute/startup/H2SchemaBootstrap.java`
  - `Cute-agent-app/src/main/java/org/wwz/ai/config/cute/DataAgentInitRunner.java`
  - `Cute-agent-app/src/main/java/org/wwz/ai/config/BackgroundRunReconcileConfiguration.java`
  - `Cute-agent-app/src/main/java/org/wwz/ai/config/cute/LtmAutoConfiguration.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/dataagent/DataAgentInitRunnerRefreshTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/dataagent/DataAgentInitializationApplicationServiceTest.java`

## H2 与 DataAgent 初始化

`DataAgentInitRunner implements CommandLineRunner`，先调用 `H2SchemaBootstrap.initializeIfConfigured()`，再调用 `DataAgentInitializationApplicationService.initialize(dimension)`。

H2 初始化只在 `jdbcDataSourceProperties.type` 等于 `h2` 时执行：

- 执行 classpath `db/schema.sql`。
- 尝试执行 `db/data.sql`；失败或文件缺失时 warn 并跳过，不阻断启动。
- schema 失败记录 error，但不抛出。

embedding 维度来自环境变量 `TEXT_EMBEDDING_DIMENSION`：

- 空白或非整数时回退 `1024` 并 warn。
- 合法整数直接传给初始化用例。

## 启动对账

`BackgroundRunReconcileConfiguration` 监听 `ApplicationReadyEvent`，只跑一次。缺省 `autobots.autoagent.background.reconcile-on-start=false`，因为时间窗判据可能误杀本进程刚创建的活 run。

参数：

- `reconcile-on-start`：缺省 false。
- `reconcile-grace-ms`：缺省 `60000`，只扫 started_at 早于“启动时刻 - 宽限窗”的行。
- `reconcile-batch-size`：缺省 `500`。

多实例 / 滚动发布必须保持关闭：新实例启动对账会把老实例正在跑的任务误判成孤儿。对账失败只记日志，不阻断启动。

## LTM 装配

`LtmAutoConfiguration` 在 `memory.ltm.enabled=true`（缺省）时装配。

- `@PostConstruct applyRuntimeConfig`：配置 MemoryFlushService、BackgroundReviewService，并通过 `LtmServices.bind(...)` 暴露运行时定位，避免 `CuteRuntimeDependencies` 过早快照到 null。
- flush 配置包含 enabled、minTurns、materialMaxMessages、materialMaxCharsPerMsg、timeoutSeconds，maxSteps 固定 5。
- background review 配置包含 enabled、nudgeInterval、timeoutSeconds，maxSteps 固定 6。
- `@PreDestroy releaseRuntimeConfig` 调用 `LtmServices.unbind()`，避免测试 / 多上下文场景旧服务被静态定位器继续引用。
- CuratedMemoryStore 优先选 `MyBatisCuratedMemoryStore`；没有 DAO 时降级到 `InMemoryCuratedMemoryStore` 并 warn“memory tool success will NOT write MySQL”。
- LtmManager 默认包含 BuiltinMemoryProvider；provider 为 holographic 或 openviking 时再追加对应 provider。

## 关键不变量

- H2 初始化只在 H2 类型下发生，data.sql 可选。
- embedding 维度非法必须安全回退。
- 启动对账默认关闭，多实例禁止开启。
- LTM 必须显式 bind / unbind，避免静态定位器悬挂。
- 缺少 DAO 时 LTM 只能被视为内存态，不能宣称写入 MySQL。

## 修改检查清单

- 是否改变 CommandLineRunner 顺序？
- 是否改变 H2 执行脚本或失败处理？
- 是否改变 embedding 回退值？
- 是否改变对账默认开关或宽限窗？
- 是否改变 LTM bind / unbind 或 store 选择？

## 相关文档

- `docs/architecture/ledger-reconciliation.md`
- `docs/architecture/memory-system.md`
- `docs/architecture/ltm-curated-memory-and-forks.md`
- `docs/dev-ops/ubuntu/README.md`
