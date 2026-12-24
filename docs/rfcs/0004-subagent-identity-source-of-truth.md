---
title: 子 Agent 身份的唯一真相源
type: decision
status: active
owner: wwz
created: 2026-11-30
last_reviewed: 2026-12-02
verified_commit: f532fcf3 + 032
scope: domain + case + trigger + ui + docs
source_zread:
supersedes:
superseded_by:
---

# 子 Agent 身份的唯一真相源

- ADR 编号：`0004`
- 决策状态：`accepted`
- 复审日期：`2026-11-30`

## 背景

子 Agent 身份曾经同时存在于四个地方：账本结构化列、父流 `subagent_start/end` 摘要帧、
子会话自己的 run 时间线、右侧 Agent tab 的打开快照。四个入口各读各的账，导致：

- 从子会话面板下钻孙 Agent 时显示「历史身份缺失」；
- 运行中刷新后父卡失去身份；
- 左侧子会话能看到提问和终答，但中间轨迹为空；
- 续跑被空 query 误判成同一轮，覆盖上一轮终答。

## 决策

1. **派发边在开始时落账本**：`ai_agent_tool_invocation.child_session_id` /
   `child_request_id` 在 child run 启动前写入，不等待 `tool_result`。
2. **身份是元组**：`(childSessionId, childRequestId, toolCallId, sourceSessionId)`
   整对选取，禁止跨来源拼字段。
3. **来源会话优先**：右侧 Agent tab 先按 `sourceSessionId` 读对应会话时间线，
   再回退主会话、兜底卡和打开快照。
4. **实时帧无隔离流也发**：`subagent_start/end` 不依赖子会话隔离流；
   Agent 终态 `tool_call` / `tool_result` 也携带同一对身份。
5. **空态五态化**：`READY` / `IDENTITY_PENDING` / `NO_CHILD_SESSION` /
   `IDENTITY_MISSING` / `NO_TRACE`，不再把所有缺失叫「历史身份缺失」。
6. **Run 边界显式化**：只认 `resume_` 前缀或 `runKind === "continuation"`；
   空 query 不再作为合并判据。
7. **终态单向锁**：`subagent_end` 写 `status/isFinal/subAgentPhase`；
   迟到 progress 不能复活运行态。

## 后果

- 旧数据不回填；旧会话继续用 observation JSON 兜底。
- 被拒绝的派发没有子会话，不伪造身份。
- 前台 SendMessage 是否新开 parent run 仍留作独立产品决策；本 ADR 只保证
  不覆盖上一轮终答。
- 右侧 Agent tab 打开时最多多读一个来源会话时间线，复用 `useConversationProjection` 缓存。

## 关联代码路径

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentRunner.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolCallEventEmitter.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ConversationHistoryReplayService.java`
- `Cute-agent-app/src/main/resources/db/migrations/20261130_tool_invocation_child_identity.sql`
- `ui/src/components/ChatView/index.tsx`
- `ui/src/utils/chat/agentPreviewIdentity.ts`
- `ui/src/components/Dialogue/AgentDetailPanel.tsx`
- `ui/src/conversation/render/buildTurnRenderUnits.ts`

## 关联计划

- `docs/plans/active/2026-11-30-subagent-identity-preview-and-run-boundary-root-fix-plan.md`

## 证据基线

- 代码基线：2026-11-30 工作区改动（未提交）
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentRunner.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolCallEventEmitter.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ConversationHistoryReplayService.java`
  - `ui/src/components/ChatView/index.tsx`（`AgentPreviewTab`）
  - `ui/src/utils/chat/agentPreviewIdentity.ts`
  - `ui/src/components/Dialogue/AgentDetailPanel.tsx`
  - `ui/src/conversation/render/buildTurnRenderUnits.ts`
- 保护测试：
  - `ui/src/utils/chat/agentPreviewIdentity.test.ts`
  - `ui/src/components/ChatView/AgentPreviewTab.test.tsx`
  - `ui/src/components/ChatView/SubAgentsPanel.test.tsx`
  - `ui/src/conversation/render/buildTurnRenderUnits.test.ts`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipelineSubAgentIdentityTest.java`

## 关联文档

- `docs/reference/agent-preview-identity-snapshot-contract.md`
- `docs/architecture/session-preview-contract.md`
- `docs/reference/database-schema.md`
- `docs/plans/active/2026-11-30-subagent-identity-preview-and-run-boundary-root-fix-plan.md`
