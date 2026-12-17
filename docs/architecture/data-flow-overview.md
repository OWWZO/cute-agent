---
title: 全局数据流总览
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: ui + trigger + case + domain + infrastructure + cute-tool
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 全局数据流总览

## 它解决什么问题

本文用一页回答“用户的一次输入如何穿过整个系统，最后变成可见结论和产物”。它是架构文档的
总目录，不替代各专题的字段级细节。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/GptQueryApplicationService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/execute/AgentExecuteStrategy.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/repository/ExecutionLedgerWriteRepository.java`
  - `ui/src/conversation/data/useConversationProjection.ts`
- 关键数据表 / 事件字段：`ai_agent_dialogue_session`、`ai_agent_dialogue_run`、
  `ai_agent_llm_invocation`、`ai_agent_tool_invocation`、`event_seq`、`timeline_seq`、`itemId`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SpringRuntimeBoundaryTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ReplayProjectorTest.java`
  - `ui/src/conversation/render/ConversationTurnView.test.tsx`
- 已知漂移：`docs/architecture/known-drift.md`

## 全局链路

```text
用户输入
  → POST 入站
  → Run 创建
  → AgentContext 装配
  → 工作记忆装载
  → LLM 调用
  → 工具执行
  → Python 工具服务
  → Ledger 写入
  → SSE 帧
  → Timeline 投影
  → 前端渲染
  → Artifact 交付
```

## 分段说明

| 段 | 负责模块 | 关键代码入口 | 关键数据 | 失败模式 | 相关文档 |
|---|---|---|---|---|---|
| 用户输入 → POST 入站 | `ui`、`trigger` | `ui/src/components/GeneralInput/index.tsx`、`Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java` | `query`、`sessionId`、`requestId` | 同一会话并发；请求繁忙 | [`request-flow.md`](request-flow.md) |
| POST 入站 → Run 创建 | `case`、`domain` | `GptQueryApplicationService.java`、`AgentExecuteStrategy.java` | `AgentExecutionCommand`、`runId` | 模型校验失败；run 未注册 | [`runtime/re-act-loop.md`](runtime/re-act-loop.md) |
| Run 创建 → AgentContext 装配 | `domain` | `PrepareAgentContextNode.java`、`PrepareAgentContextAssembly.java` | `AgentContext`、工具集合、printer | 上下文装配失败；旧动态上下文串轮 | [`runtime/README.md`](runtime/README.md) |
| AgentContext → 工作记忆装载 | `case`、`domain` | `WorkingMemoryHydration.java`、`WorkingMemoryProjector.java` | `working_memory_*`、`memoryScope` | 子会话误读父记忆；压缩污染事实 | [`runtime/working-memory-hydrate.md`](runtime/working-memory-hydrate.md) |
| 工作记忆 → LLM 调用 | `domain`、`infrastructure` | `ReactImplAgent.java`、`LLM.java`、`SpringAiChatCompletionAdapter.java` | `invocation_seq`、`provider_state_json` | 流中断；Responses 状态跨协议误用 | [`runtime/re-act-loop.md`](runtime/re-act-loop.md)、[`../reference/protocol-contracts.md`](../reference/protocol-contracts.md) |
| LLM → 工具执行 | `domain` | `ToolExecutionPipeline.java`、`ToolLedgerRecorder.java` | tool call、observation、artifact | 截断工具调用；HITL 让出；工具失败 | [`runtime/re-act-loop.md`](runtime/re-act-loop.md) |
| 工具执行 → Python 工具服务 | `domain`、`cute-tool` | `RemoteHttpPort`、`cute_tool/api/sandbox_routes.py` | 工具请求、沙箱结果、文件产物 | 超时；沙箱不可用；路径越界 | [`../reference/tools-and-subagents.md`](../reference/tools-and-subagents.md) |
| 工具事实 → Ledger 写入 | `domain`、`infrastructure` | `AgentExecutionRecorderImpl.java`、`ExecutionLedgerWriteRepository.java` | Session / Run / LLM / Tool / Artifact | 终态重复写入；事实表被投影覆盖 | [`runtime/ledger-write.md`](runtime/ledger-write.md)、[`data-model.md`](data-model.md) |
| Ledger / live 事件 → SSE 帧 | `case`、`trigger` | `AgentStreamProjection.java`、`AgentSessionStreamHub.java`、`SseEmitterAgentSessionStream.java` | `eventSeq`、`eventId`、`packageType` | 重复帧；断线游标越过可回放范围 | [`runtime/sse-stream.md`](runtime/sse-stream.md) |
| SSE 帧 → Timeline 投影 | `ui` | `ui/src/conversation/render/buildTurnRenderUnits.ts`、`ui/src/conversation/data/useConversationProjection.ts` | `rowId`、`seq`、`status`、`contentMode` | rowId 漂移；终态回退；live/replay 不一致 | [`timeline-render-contract.md`](timeline-render-contract.md) |
| Timeline → 前端渲染 | `ui` | `ui/src/components/ChatView/index.tsx`、`ui/src/components/Dialogue/` | timeline selector、HITL 卡片状态 | 刷新只恢复外观未恢复持久化状态 | [`../guides/runbooks/hitl-resume-failed.md`](../guides/runbooks/hitl-resume-failed.md) |
| 产物 → Artifact 交付 | `domain`、`infrastructure`、`ui` | `FileArtifactUploader.java`、文件预览组件 | artifact 路径、root / parent scope | 子 Agent 产物归属错误；文件未物化 | [`../reference/tools-and-subagents.md`](../reference/tools-and-subagents.md) |

## 关键不变量

1. POST 只提交任务，GET 只观察任务。
2. Ledger 是执行事实真相源；SSE 是观察流，不是事实源。
3. `eventSeq` 管传输续接，`timeline_seq` / `seq` 管时间线顺序，二者不能混用。
4. working memory 是下一轮 prompt 投影，不是历史回放本体。
5. 子 Agent 有独立会话与 run；Session Inbox 是后台结果事实源。
6. 前端身份只来自 `itemId`，不来自数组下标、时间戳或文本猜测。

## 排障顺序

1. 没有 SSE：先读 [`runtime/sse-stream.md`](runtime/sse-stream.md)，再读 [`../guides/runbooks/sse-no-events.md`](../guides/runbooks/sse-no-events.md)。
2. 回放缺事件：先读 [`runtime/ledger-write.md`](runtime/ledger-write.md)，再读 [`../guides/runbooks/replay-missing-events.md`](../guides/runbooks/replay-missing-events.md)。
3. HITL 续跑失败：先读 [`runtime/hitl-resume.md`](runtime/hitl-resume.md)，再读 [`../guides/runbooks/hitl-resume-failed.md`](../guides/runbooks/hitl-resume-failed.md)。
