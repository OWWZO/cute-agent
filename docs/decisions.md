---
title: 轻量决策索引
type: decision
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: 全项目
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 轻量决策索引

> 这里是决策入口，不替代 `docs/rfcs/` 的长篇方案。每条决策必须有证据路径；被替代时写清替代者。

## 待验证提案

- 2026-12-23 [0005 · 平台目标架构](rfcs/0005-agent-platform-target-architecture.md) 讨论控制与执行分离、执行权和故障恢复。状态为 `proposed`。
- 2026-12-23 [0006 · 跨机共享工作区](rfcs/0006-shared-sandbox-workspace.md) 讨论文件服务和沙箱共享持久目录的条件及试验。状态为 `proposed`。
- 2026-12-23 [0007 · 分层工作区、算力池与版本化执行架构](rfcs/0007-layered-workspace-and-sandbox-architecture.md) 讨论本地临时盘、统一 Workspace Service、沙箱调度和快照提交。状态为 `proposed`。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/execute/AgentExecuteStrategy.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java`
  - `ui/src/conversation/render/buildTurnRenderUnits.ts`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/execute/WorkingMemoryHydration.java`
- 关键数据表 / 事件字段：`eventSeq`、`itemId`、`working_memory_*`、`ai_agent_dialogue_run`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ExecutionLedgerBoundaryTest.java`
  - `ui/src/conversation/render/ConversationTurnView.test.tsx`
  - `Cute-agent-case/src/test/java/org/wwz/ai/test/application/agent/execute/WorkingMemoryHydrationTest.java`
- 已知漂移：详细决策正文在 `docs/rfcs/`，本文只做索引。

- 2026-11-22 | Ledger | Execution Ledger 是执行事实真相源
  - 决定：Session / Run / LLM / Tool / Artifact / Timeline 以 Ledger 为中心。
  - 原因：刷新、回放、评测和终态判定都需要一致的持久化事实。
  - 排除：以 SSE 帧或前端 state 作为历史事实源。
  - 排除原因：传输帧会被压缩，前端 state 会随刷新丢失。
  - 证据：`docs/architecture/README.md`、`docs/architecture/timeline-render-contract.md`。
  - 状态：active。

- 2026-11-22 | Runtime | POST 提交通道与 GET SSE 观察通道解耦
  - 决定：POST 只返回 accepted / sessionId / requestId，GET 只观察。
  - 原因：刷新、多标签页、断线重连和后台结算不应重复触发 Agent。
  - 排除：在 POST 响应里直接流式返回业务事件。
  - 排除原因：无法可靠重连，也容易重复创建 run。
  - 证据：`docs/architecture/README.md` 第二节、zread `8-qing-qiu-liu-yu-sse-shi-jian-liu.md`。
  - 状态：active。

- 2026-11-22 | Timeline | `itemId` 是时间线身份，`eventSeq` 是传输游标
  - 决定：React 身份只来自 `itemId`；传输层用 `eventSeq` 去重和续接。
  - 原因：同一逻辑卡片会跨 live 与 replay 多次出现。
  - 排除：用数组下标、时间戳、query 数量作为 key。
  - 排除原因：刷新和并发更新后会错位。
  - 证据：`docs/architecture/timeline-render-contract.md`。
  - 状态：active。

- 2026-11-22 | Memory | working_memory 是 prompt 投影，不是历史回放
  - 决定：working_memory 表只服务下一轮 hydrate；回放读 Ledger。
  - 原因：压缩只替换上下文投影，不能改写事实。
  - 排除：从 working_memory 重建完整历史。
  - 排除原因：压缩会丢失原始事实和审计轨迹。
  - 证据：`docs/architecture/runtime/README.md` 1.5 节。
  - 状态：active。

- 2026-11-22 | Boundary | `SseEmitter` 只在 trigger
  - 决定：case 只面向协议无关的 `AgentSessionStream` 端口。
  - 原因：保留领域与应用层对传输实现的独立性。
  - 排除：在 case 或 domain 直接持有 SSE emitter。
  - 排除原因：传输生命周期会污染业务编排。
  - 证据：`SpringRuntimeBoundaryTest`、`docs/architecture/README.md`。
  - 状态：active。

- 2026-11-29 | Docs | zread 只做初稿生成器，不做文档真相源
  - 决定：zread 页面只用于发现模块和链路；正式文档写在 `docs/`，必须复核代码并填 `verified_commit`。
  - 原因：AI 生成内容会吸收 README 引导和旧快照，不能直接证明当前事实。
  - 排除：把旧 `.zread/wiki` 当维护入口；移植后的 `docs/zread/` 只作为一次性初稿归档。
  - 排除原因：文档漂移无法治理。
  - 证据：`docs/DOCUMENTATION.md`、`docs/architecture/known-drift.md`。
  - 状态：active。

- 2026-12-08 | DataQuery | 取数改为原子工具，Agent 成为 SQL 作者
  - 决定：下线 `get_data` 与 `dataAgent` 独立页；主对话与 `data-query` 子 Agent 共用
    `list_data_sources` / `recall_schema` / `get_model_schema` / `run_sql`。
  - 原因：固定 Workflow 无法补召回、无法在 SQL 写错后修复，模型也看不到目录。
  - 排除：继续保留 `get_data` 与原子工具并行的运行时开关。
  - 排除原因：双路径会让同一轮出现两套事实源，回滚应以 revert 为准。
  - 证据：`docs/plans/archive/2026-12/2026-12-08-atomic-data-query-tools-plan.md`、
    `docs/architecture/dataquery-and-get-data-landing.md`、
    `DataQueryGoldenCaseTest`。
  - 状态：active。

- 2026-12-09 | DataQuery | 语义层只做“指标片段替换”，不做 MDL 编译
  - 决定：新增 `chat_metric` 指标字典与 `metric:<code>` 占位符展开；
    `run_sql(dryRun=true)` 升级为真实 `EXPLAIN`；列值同步改为按频次 top-N，
    并通过 `get_model_schema(includeValues=true)` 按需暴露。
  - 原因：口径错误的根因是“指标定义不在元数据里”，不是 SQL 方言编译；
    MDL 全量编译（wren-core + sqlglot）是月级工程，当前几十张表规模不划算。
  - 排除：MDL 编译链路、cube 预定义、`EXPLAIN ANALYZE`（会真正执行查询）。
  - 排除原因：cost 与收益不匹配；安全边界不能被预检绕过。
  - 证据：`docs/plans/archive/2026-12/2026-12-09-dataquery-semantic-dryplan-plan.md`、
    `docs/architecture/dataquery-and-get-data-landing.md`、
    `MetricPlaceholderExpanderTest`、`DataQueryExecutionAdapterTest`。
  - 状态：active。
