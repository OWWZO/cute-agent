---
title: 执行账本写入链路
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-15
verified_commit: working-tree
scope: domain + infrastructure + db
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 执行账本写入链路

## 它解决什么问题

说明运行事实如何写入 Ledger，并保证刷新、回放、评测看到的是同一份事实。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/ExecutionLedgerRunSupport.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/IExecutionLedgerWriteRepository.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/repository/ExecutionLedgerWriteRepository.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ConversationHistoryReplayService.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/timeline/TimelineItemProjection.java`
- 关键数据表 / 事件字段：`ai_agent_dialogue_session`、`ai_agent_dialogue_run`、
  `ai_agent_llm_invocation`、`ai_agent_tool_invocation`、`ai_agent_artifact`、`event_seq`、`timeline_seq`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentExecutionRecorderLlmInvocationGuardTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ExecutionLedgerBoundaryTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/llm/LlmInvocationLedgerTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/ConversationHistoryReplayServiceRunCapTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/AgentExecutionRecorderCreateRunTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentExecutionRunIdentityMySqlIntegrationTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentRunIdentitySessionProjectionRegressionTest.java`
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/query/GptQueryApplicationServiceTest.java`
- 已知漂移：工作记忆与 timeline item 是投影，不能改写 Ledger 执行事实。

## 结论

Ledger 是执行事实真相源。写入路径必须经过 domain Repository 端口，terminal 写入必须幂等；
回放与 Timeline 只能投影 Ledger，不能反向成为事实源。

## 当前系统怎么做

```text
AgentExecutionRecorder
  → IExecutionLedgerWriteRepository
  → ExecutionLedgerWriteRepository
  → MyBatis Mapper
  → MySQL
```

写入对象包括 Session、Run、LLM Invocation、Tool Invocation、Artifact 和 Timeline Item。

### 读写仓储职责

- `IExecutionLedgerReadRepository` 独占按 `requestId` 查 run、按 `runId` 查 LLM / tool / artifact 的查询端口；`ExecutionLedgerReadRepository` 直接转发到相同 DAO。
- `AgentExecutionRecorderImpl`、`WorkingMemoryReplayService` 和 `DefaultRunSettlementService` 的上述读取都走读端口；写端口负责相应更新、插入，并保留不同语义的查询和锁定能力。
- 按 `runId` 查 run 仍由写仓储提供，工作记忆回放沿用该调用；分页和撤销行锁仍按各自原有契约执行。
- Recorder 的幂等创建与读端口共用 DAO 和当前事务，已存在 run 的会话归属校验与终态写入流程不变。

### Run 身份创建与交接

- 普通用户轮次由准入阶段（`GptQueryApplicationService.persistAcceptedRun()`）作为唯一创建者创建 run，
  拿到非空 `runId` 后写入 `AgentExecutionCommand.ledgerRunId` 交给派发阶段；
- 派发阶段 `ExecutionLedgerRunSupport.initializeRun()` 只校验并绑定 `ledgerRunId`
  （校验 `requestId` / `sessionId` 归属），不再重复创建，也不重复累加 `run_count`；
  没有预建身份的入口（后台唤醒、子 Agent 等）才由当前入口创建一次；
- 两个入口都要求拿到非空 `runId`：创建失败或身份不匹配时明确失败，
  不再激活空 `runId` 继续执行；
- 仓储层 `AgentExecutionRecorderImpl.createRun()` 保留确定性幂等兜底：
  先按 `requestId` 回查，已存在且同会话直接复用、跨会话拒绝；
  不存在才普通 `insertRun`，只有确认本次新建成功才调用一次 `upsertSessionOnRunStart()`；
  插入后拿不到主键时回查，仍拿不到则明确失败并补偿；
- 准入已建 run 但派发前失败（调度失败、executor busy、启动前异常、后台唤醒失败）时，
  按已知 `runId` 收口为失败/停止，不留下永久 `RUNNING`。

## 代码证据表

| 结论 | 代码入口 | 证据说明 |
|---|---|---|
| 领域写入聚合 | `AgentExecutionRecorderImpl.java` | 统一处理 run / llm / tool / artifact 事实写入 |
| 运行收口 | `ExecutionLedgerRunSupport.java` | `finishRun()` 在终态时汇总 session 计数与状态 |
| 端口隔离 | `IExecutionLedgerReadRepository.java` / `IExecutionLedgerWriteRepository.java` | domain 只依赖端口；四类查询只在读端口声明 |
| 基础设施实现 | `ExecutionLedgerReadRepository.java` / `ExecutionLedgerWriteRepository.java` | 读写端口分别适配 MyBatis / MySQL，查询不在写实现重复声明 |
| 历史回放 | `ConversationHistoryReplayService.java` | 从 Ledger 读取事实生成历史视图 |
| Timeline 投影 | `TimelineItemProjection.java` | 把执行事实投影成时间线 item |

## 主流程图

```text
AgentExecutionRecorderImpl
  → IExecutionLedgerWriteRepository
  → ExecutionLedgerWriteRepository
  → MyBatis Mapper
  → MySQL

MySQL Ledger
  → ConversationHistoryReplayService
  → ReplayProjector
  → TimelineItemProjection
  → 前端历史 / 评测
```

## 状态机

| run status | 数值语义 | 写入条件 | 幂等要求 |
|---|---|---|---|
| `RUNNING` | 进行中 | run 初始化 | 可被终态覆盖 |
| `SUCCESS` | 成功 | 正常 close | 终态不可回退 |
| `FAILED` | 失败 | 异常路径 | 终态不可回退 |
| `STOPPED` | 用户停止 | 取消优先 | 终态不可回退 |
| `WAITING_INPUT` | 等待人工 | HITL 让出 | 后续跑以新 run 续接 |

## 数据表 / 事件字段

- `ai_agent_dialogue_session.event_seq`：会话级 SSE 高水位。
- `ai_agent_dialogue_session.timeline_seq`：时间线顺序高水位。
- `ai_agent_llm_invocation.invocation_seq` / `retry_attempt` / `failure_stage`：LLM 调用与诊断。
- `ai_agent_tool_invocation.tool_call_id`：工具事实关联键。
- `ai_agent_artifact`：产物事实；子 Agent 产物按 root / parent scope 归属。

## 关键分支

1. `updateRunFinish` 返回 0：说明已是终态，不再累加 session 计数。
2. 正常 close 前先 `markTurnClosed()`：避免后台子 Agent 误关父流。
3. live SSE 与 replay 冲突：以 Ledger 为准。
4. working memory 写入：只影响下一轮 prompt，不改写历史事实。

## 失败模式

| 失败模式 | 表现 | 处理 |
|---|---|---|
| 终态重复写入 | session 计数翻倍 | 检查终态守卫 |
| 领域绕过端口 | 测试边界失败 | 检查 `SpringRuntimeBoundaryTest` |
| 回放缺工具输出 | 历史卡片不完整 | 检查 tool output 分表与 replay 投影 |
| 隐藏状态泄漏 | requestState 出现在公开历史 | 检查 replay hidden state 测试 |
| run 创建后拿不到 `runId` 仍继续执行 | 主 run 无 LLM/工具账本明细，终态不收口 | 创建者必须交出非空 `runId`；派发只绑定不重建；仓储回查失败明确失败 |
| 同一 `requestId` 重复计数 | `session.run_count` 大于实际 run 行数 | 只有确认新建成功才调用 `upsertSessionOnRunStart()`；重复调用复用且不计数 |

## 保护测试

- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentExecutionRecorderLlmInvocationGuardTest.java`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ExecutionLedgerBoundaryTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/llm/LlmInvocationLedgerTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/ConversationHistoryReplayServiceRunCapTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/AgentExecutionRecorderCreateRunTest.java`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentExecutionRunIdentityMySqlIntegrationTest.java`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentRunIdentitySessionProjectionRegressionTest.java`

## 排障入口

- 回放缺事件：读 [`../../guides/runbooks/replay-missing-events.md`](../../guides/runbooks/replay-missing-events.md)。
- 字段来源：读 [`../../reference/data-dictionary.md`](../../reference/data-dictionary.md)。
- 设计取舍：读 [`../../rfcs/0001-execution-ledger-as-source-of-truth.md`](../../rfcs/0001-execution-ledger-as-source-of-truth.md)。

## 关键不变量

1. Ledger 是执行事实真相源。
2. 终态写入必须幂等；重复更新不能改变已完成事实。
3. Timeline 终态以账本确认结果为准。
4. 工作记忆写入是投影，不改写 Ledger 事实。
5. 一个 run 只有一个创建者；后续环节只绑定交来的 `ledgerRunId`，不重建。
6. 只有确认新建 run 成功才增加 `session.run_count`；重复 `requestId` 幂等复用不重复计数。
7. 创建或派发失败必须收口为终态，禁止留下永久 `RUNNING` 的僵尸轮。

## 相关文档

- `docs/architecture/data-model.md`
- `docs/reference/data-dictionary.md`
- `docs/rfcs/0001-execution-ledger-as-source-of-truth.md`
