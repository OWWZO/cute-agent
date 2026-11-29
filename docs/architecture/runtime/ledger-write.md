---
title: 执行账本写入链路
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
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

## 代码证据表

| 结论 | 代码入口 | 证据说明 |
|---|---|---|
| 领域写入聚合 | `AgentExecutionRecorderImpl.java` | 统一处理 run / llm / tool / artifact 事实写入 |
| 运行收口 | `ExecutionLedgerRunSupport.java` | `finishRun()` 在终态时汇总 session 计数与状态 |
| 端口隔离 | `IExecutionLedgerWriteRepository.java` | domain 只依赖端口，不依赖 Mapper |
| 基础设施实现 | `ExecutionLedgerWriteRepository.java` | 端口到 MyBatis / MySQL 的适配 |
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

## 保护测试

- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentExecutionRecorderLlmInvocationGuardTest.java`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ExecutionLedgerBoundaryTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/llm/LlmInvocationLedgerTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/ConversationHistoryReplayServiceRunCapTest.java`

## 排障入口

- 回放缺事件：读 [`../../guides/runbooks/replay-missing-events.md`](../../guides/runbooks/replay-missing-events.md)。
- 字段来源：读 [`../../reference/data-dictionary.md`](../../reference/data-dictionary.md)。
- 设计取舍：读 [`../../rfcs/0001-execution-ledger-as-source-of-truth.md`](../../rfcs/0001-execution-ledger-as-source-of-truth.md)。

## 关键不变量

1. Ledger 是执行事实真相源。
2. 终态写入必须幂等；重复更新不能改变已完成事实。
3. Timeline 终态以账本确认结果为准。
4. 工作记忆写入是投影，不改写 Ledger 事实。

## 相关文档

- `docs/architecture/data-model.md`
- `docs/reference/data-dictionary.md`
- `docs/rfcs/0001-execution-ledger-as-source-of-truth.md`
