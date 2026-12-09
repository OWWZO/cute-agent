---
title: Canonical Timeline 事件信封
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: semanticRole visibility conclusionEligible producerToolCallId
source_zread:
supersedes:
superseded_by:
---

# Canonical Timeline 事件信封

## 它解决什么问题

本文定义决定“哪条 timeline 事件进入终答、哪条只是过程、哪条对前端可见”的字段契约。

## 适用范围

- ledger timeline item。
- run final event assembler。
- 前端 canonical event contract。
- 实时 timeline 流与历史回放。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/timeline/TimelineItemProjection.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/RunFinalEventAssembler.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/RunTimelineStreamService.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ConversationRowMapper.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/ledger/replay/ReplayProjectorFinalAnswerTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/TimelineItemMapperIntegrationTest.java`
  - `ui/src/conversation/render/ConversationTurnView.test.tsx`

## 字段 / 契约来源

- `semanticRole`：事件语义角色，例如过程、工具、结论等。
- `visibility`：是否对前端展示。
- `conclusionEligible`：是否可以进入终答区。
- `producerToolCallId`：事件来源工具调用 id，用于父子挂载和去重。

这些字段由后端 ledger/timeline 层投影，并直接收敛进 canonical 行；前端只按行渲染，
不再保留第二套字段解释层。

## 默认值与不变量

- 只有 `conclusionEligible` 的事件能进入最终答案区。
- 过程事件即使可见，也不能覆盖终答。
- `visibility` 控制展示，不改变账本事实。
- `producerToolCallId` 必须稳定，不能因 messageTime 变化而改变。
- 子 Agent 事件的终答资格要按父子关系判断，不能混入主 Agent 结论。
- 实时流和历史回放必须使用同一套字段解释。

## 修改检查清单

- 是否改变字段默认值？
- 是否影响终答选择？
- 是否影响子 Agent 事件归属？
- 是否同步前端解析与后端投影？
- 是否补实时/回放一致性测试？
