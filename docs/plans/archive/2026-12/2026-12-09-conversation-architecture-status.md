---
title: 会话数据层重构现状（032 Spec + ZCode 对齐计划）
type: plan
status: active
owner: wwz
created: 2026-12-09
last_reviewed: 2026-12-10
supersedes: plans/active/2026-12-02-032-spec-completeness-audit.md
scope: specs/032 + ui + case + domain + trigger + infrastructure + docs
---

# 会话数据层重构现状

> 2026-12-22 核查确认已完成/已被后续重构覆盖（文档状态未回填），归档。

## 结论

两套文档都没有“全部实现”：

- `specs/032-agent-conversation-projection/` 是正式 Spec，`tasks.md` 的 T001–T119
  仍是原始计划，复选框不代表当前状态。
- `docs/plans/active/2026-12-09-zcode-aligned-conversation-architecture-refactor-plan.md`
  是实际执行计划，Phase 0–7 只落地了一部分。

当前生产链路是“会话级简化版”：

```text
Execution Ledger（唯一业务事实）
        ↓
SessionProjection（服务端内存，按 session）
        ↓
ConversationRow（snapshot / delta / seq / logEpoch）
        ↓
useConversationProjection → ConversationTurnView / ConversationRowView
```

它没有实现 032 原本设想的 workspace 级单连接、命令 ACK、独立文件投影和完整
session state。032 里的“物化 row 表”和“workspace topic 连接”属于已裁剪方案，
不应再按“未完成”追认；其余缺口仍需逐项闭环。

## 口径

| 文档 | 作用 | 当前状态 |
|---|---|---|
| `specs/032-agent-conversation-projection/spec.md` | 正式验收规格（US1–US7、FR-001–FR-036） | 部分实现，未验收 |
| `specs/032-agent-conversation-projection/tasks.md` | 原始任务清单 | 仅作计划，0/119 不代表代码现状 |
| `2026-12-09-zcode-aligned-...-plan.md` | 本会话执行计划（Phase 0–7） | 部分实现 |
| 本文 | 唯一现状清单 | 以代码和测试为准 |

> **2026-12-10 口径收口**：`spec.md` 的 FR-020/021 已把“外部进程/外部编辑器变化”移出首版范围，
> FR-030 的“旧持久化帧只读兼容层”例外已按用户要求删除；`data-model.md` 与 `plan.md` 已标注
> `WorkspaceFileProjection`、workspace 单连接、物化 row 表、命令信封为已裁剪方案。
> resultMap 退役剩余项登记为 `tasks.md` T120–T128。

## 032 Spec 完成度

| 用户故事 | 状态 | 依据 |
|---|---|---|
| US1 每条执行轨迹只出现一次 | 已完成 | canonical 行成为主链；工具终态单向锁、终答唯一、轮次边界均有测试（`ui/src/conversation/render/*.test.tsx`、`ConversationRowMapperTest`、`TimelineItemProjectionTest`） |
| US2 刷新/断线/重启恢复一致 | 基本完成 | `conversationProjectionStore.ts` 只应用 `seq+1`、`logEpoch` 变化重建、跳号重取快照；HITL 由 `hitl` 行恢复。刷新恢复已按 renderer reload 语义收口（`2026-12-10-session-restore-control-authority-and-subagent-entry-plan.md`），缺“服务重启后逐 run 明确不可用原因” |
| US3 子 Agent 是独立会话 | 已完成 | `20261130_tool_invocation_child_identity.sql`、`SubAgentRunner#bindParentChildIdentity`、`AgentDetailPanel` 三层下钻与空态测试 |
| US4 所有 Agent 文件实时可见 | 基本完成 | 新增 workspace tree/stat/content 读取面，文件事实改为磁盘根 workspace；`workspace_file` 帧只做失效信号。外部编辑器 watcher、generation 按产品决定不做，验收口径为 Agent 写入 + 事件失效 + 重新读树 |
| US5 所有入口读取同一份会话 | 已完成 | 主会话、左侧树、右侧面板都走 `useConversationProjection`；跨标签页/窗口通过 BroadcastChannel 广播 `(logEpoch, seq)` 水位，落后方重取服务端完整快照，旧水位不覆盖新状态 |
| US6 命令、确认和轮次边界 | 已完成 | HITL 行与刷新恢复已完成；commandId、幂等、`pendingCommandRegistry`、`/api/agent/commands` 对账已落地；Inbox 队列已投影为 `state.queue`，支持取消/继续 |
| US7 长会话和历史回放 | 部分 | `tailRuns`、`hasOlder` + `loadOlder`、`VirtualizedTurnList`、live tail 分离已实现；500 行首屏指标、`scrollAnchor`、不可重建历史逐条原因未完成 |
| Polish 旧链退役 | 已完成 | `combineData` / `handleTaskData` / `projectChatWithTimelineSource` / `buildSessionTimelineChat` 已删除；生产代码不再读取 `multiAgent.tasks`；旧过程模型、`sessionTrace`、后台结算本地改树、run timeline SSE 与 `useRunTimeline` 均已删除 |

### 已裁剪的 032 方案

- 物化展示行表（`ai_agent_conversation_row`）：未建表，采用服务端内存
  `SessionProjection`；用户已确认 A 方案（不建表）。
- workspace 单连接 + topic 订阅（conversation / files / taskIndex）：
  当前是 per-session rows SSE；没有 `WorkspaceStreamController`、
  `workspaceConnectionRegistry`。
- 命令信封与 ACK 端点（`WorkspaceCommandController`）：未落地。
- 独立 `WorkspaceFileProjection` / watcher / generation：未落地。

这些项目不再作为“补作业”项；若要恢复，需要单独立项，而不是在现有链路上加兼容层。

## ZCode 对齐计划完成度

| Phase | 状态 | 依据 |
|---|---|---|
| Phase 0 基线与护栏 | 已完成 | 有投影耗时日志、连接诊断、live/cold diff 与 Micrometer 指标 |
| Phase 1 连接收口 | 已完成 | `ui/src/conversation/data/sessionConnection.ts` 按 session 引用计数共享唯一 rows SSE；`useConversationProjection` 只 acquire/release；多面板连接上限风险已消除 |
| Phase 2 完整快照 | 基本完成 | `ConversationSnapshot.state` 已含 control / pendingInteractions / subagents / plan / queue；实时 `updateState` 整体替换；HITL dock、停止收口、计划已优先读 state。`queue` 已从 `ai_agent_session_inbox` 投影，前端展示排队/接入中/已暂停并支持取消/继续/编辑；子 Agent 名册明细仍读行 payload |
| Phase 3 行事实与顺序 | 已完成 | 工具身份回填、停止终态、orderKey/rowId 已做；`dialogue_run.turn_id` 已迁移回填，live/cold parity 与真实 HITL 续跑验收通过 |
| Phase 4 命令 ACK 与乐观层 | 已完成 | `ai_agent_dialogue_run.client_command_id`、重复提交返回原 requestId、`/api/agent/commands` 对账、前端 `pendingCommandRegistry` 均已落地；真实接口验证同一 commandId 只产生一个 run |
| Phase 5 文件与 workspace 事实 | 部分完成 | workspace tree/stat/content 读取面（`WorkspaceStore` 端口 + `LocalFsWorkspaceStore`）、无 token 内容预览、前端 `useSessionWorkspaceFiles` 切换到磁盘事实、子会话共享根 workspace 已完成；`turnHeader.fileChanges` 与独立 `fileTreeStore` 未做 |
| Phase 6 渲染零推断 | 6.1/6.2/6.3 已完成 | `turnHeader` 已带 `state / endedAt / activeMs / workSegments / runOutcome`；停止帧显式带 `runStatus=stopped`，工具卡缺身份有明确提示，前端不再按文案猜结论 |
| Phase 7 旧链退役 | 已完成 | `combineData` 等已删；`chat.tasks` 仅是 canonical 行只读适配，生产代码不再读取 `multiAgent.tasks`；`follow_idle` 客户端热重连已退役；`RunTimelineStreamController` / `RunTimelineStreamService` / `RunTimelineQueryService` / `useRunTimeline` / `mergeTimelineItems` 已删除 |

## 已完成且可验收

- Execution Ledger → 内存 `SessionProjection` → typed `ConversationRow` 的 snapshot/delta 主链。
- 主会话、左侧会话树、右侧 Agent 面板、子会话预览统一消费 canonical 行。
- 子 Agent 独立会话：稳定 `childSessionId/childRequestId`、派发时写入、递归下钻。
- 工具行：终态单向锁、迟到帧不回退、真实工具名回填、缺身份 fail-closed。
- 停止终态：`STOPPED` 不被 `SUCCESS` 覆盖，停止文案落库。
- 终答唯一与轮次边界：中间回复不被提升到底部，续跑不替换上一轮终答。
- `loading` 收口只认账本 run 终态，不再在工具轮空窗误判结束（2026-12-09 修复）。
- OpenUI 正文统一入口、校验分级、安全帧与有界修复（2026-12-09 修复）。
- 会话行连接收口（2026-12-09）：同一 session 的多个入口共享一条 rows SSE，
  最后一个消费者释放后 keep-warm 5 秒；`resync`/wake 触发的重启也收口在连接层。
  服务端心跳每 10 秒一次；客户端连续 30 秒收不到任何帧（含心跳）时主动重开并
  重取完整快照，覆盖代理层吞掉上游断连后的半开连接。
- 会话完整快照（2026-12-09）：`ConversationSessionState` 从同一份行集合归约
  control / pendingInteractions / subagents / plan；快照携带全量 state，
  实时只在状态真正变化时发 `updateState`，HITL dock 与停止收口已切换到 state。
- 跨标签页收敛（2026-12-09）：`conversationProjectionSync.ts` 以独立 `clientId`
  广播 `(sessionId, logEpoch, seq)`，不传行内容；`sessionConnection` 仅在本地
  确实落后时重取完整快照（200ms 追帧窗口、同会话 1 秒最多一次）。
  旧标签页的迟到广播被忽略，多标签页最终收敛到同一份服务端事实。
- 121 真实验收缺陷（2026-12-09）：控制帧 `resultMap: null` 不再被 Zod 丢弃；
  轮次时长改由 `turnHeader.activeMs` 下发，实时与刷新后的“已工作 X”口径一致。
- 渲染零推断 6.1（2026-12-09）：`turnHeader` 增加
  `state / endedAt / activeMs / workSegments`；冷回放从整轮 runs 汇总，
  实时在 run 收口时收敛、续跑开始时重新打开；前端 `status` 只读
  `turnHeader.state`，工具组只在轮次 RUNNING 时显示运行态。
- 渲染零推断 6.2/6.3（2026-12-09）：`turnHeader` 增加 `runOutcome`；
  停止 `result` 帧显式带 `runStatus=stopped`，STOPPED 账本里的缺终答文案
  会被规范停止摘要替换；前端 stopped / incomplete 使用独立状态提示，
  缺 `toolName` 的工具卡显示“工具身份缺失（toolCallId=…）”。
- 轮次身份落库（2026-12-09）：`ai_agent_dialogue_run.turn_id` 迁移完成；
  主 run 写自身 `request_id`，AskUser / PlanApproval / DesktopControl 续跑继承源 run；
  前端分组、任务复盘、分页补齐都改为显式 `turnId` 优先。
- live/cold parity（2026-12-09）：`ConversationProjectionParityTest` 固定终答、工具身份、
  子 Agent 身份和行状态；真实 HITL 会话
  `session-1796804192114-7227` 验证续跑 run 与源 run 共享同一 `turn_id`，
  刷新后不重复用户输入和终答。
- 旧任务树读取退役（2026-12-09）：删除 `AgentStepTimeline`、旧过程模型
  `agentProcessModel`、`sessionTrace`、`backgroundSettlement`；`streamState`、
  `hitlDockModel`、`planComposerModel`、`workspaceFiles`、`taskIdentity`、
  `agentRuntimeProjector`、`agentPreviewIdentity`、`markdownArtifacts`、
  `conversationHistory` 不再读取 `multiAgent.tasks`。
- 命令 ACK（2026-12-09）：`ai_agent_dialogue_run.client_command_id` 落库并加
  `(session_id, client_command_id)` 唯一键；同一 commandId 重复提交返回原
  requestId（`duplicate=true`）；`/api/agent/commands` 支持运行中与落库后对账；
  前端 `pendingCommandRegistry` 在刷新后对账，不自动重放。
- workspace 文件事实（2026-12-09）：新增文件树、stat、无 token 内容端点；
  读取面已抽成 `WorkspaceStore` 端口（本地实现 `LocalFsWorkspaceStore`，
  远端实现按需再加）；
  `useSessionWorkspaceFiles` 不再读会话产物索引，改为读根 workspace；
  真实 Ego 验收新会话写入文件后左侧列表出现、第一次点击可预览、刷新后一致；
  文件面板保持打开时 Agent 写出 `phase5-event2.md` 后列表无需手动刷新即出现；
  子会话读取到同一根 workspace。

## 未完成清单

> **2026-12-11 更新**：FR-037 / FR-038 已完成 —— 行 payload 改为按 kind 判别的
> 封闭 schema（后端 `ConversationRowPayload`，前端判别联合），协议主版本升到 2.0。
> 详见 `2026-12-11-wire-payload-typed-contract-plan.md`。

### P0

无。Phase 3.1 已完成。

### P1

1. **resultMap 信封退役已完成（T120–T128）**：实时打印器、handler、回放投影器、
   后台控制帧和文件事件都不再写 `resultMap`；专用卡改用显式 `stage`。
   生产代码 `put("resultMap")` 为 0 命中；读取端也已删除旧信封链，旧账本不再兼容。
2. **逐 run 不可用原因已完成（FR-029）**：终态 run 没有任何可回放时间线项时，
   `SessionProjectionService` 会补一条 `run.replay.unavailable` 系统提示行。
3. **队列展示已完成**：`ConversationSessionState.queue` 从 Inbox 投影，
   前端输入区上方显示“排队中 / 正在接入 / 已暂停”，支持取消、继续与编辑；
   Inbox 写操作通过 `SessionInboxChangedEvent` 推 `updateState`，不做轮询。

明确不做：

- `turnHeader.fileChanges`：账本没有可靠的本轮文件变更事实。
- 外部编辑器 watcher / generation：按产品决定不做；US4 以 Agent 写入 + 事件失效
  + 重新读树为验收口径。

### P2

2. 协议版本守卫已完成：主版本不同时客户端拒绝落 store 并停止自动重连，
   服务端在 rows / rows/stream 握手阶段直接拒绝；未知 kind 继续降级 `systemNotice`。
3. 长会话验收：500 行首屏 2 秒、分页不重复、scroll anchor。
4. 真实 E2E 矩阵：刷新、断线、服务重启、三层子 Agent、多入口、多标签页。

### FR-033 诊断

- `GET /api/agent/diagnostics/sessions/{sessionId}`：logEpoch、seq、rowCount、
  live sinks、最后收帧时间、队列计数、重复 rowId 等不一致项。
- `GET /api/agent/diagnostics/sessions/{sessionId}/diff?tailRuns=8`：live / cold
  逐行比较 `kind / status / orderKey / payloadHash`；仅管理员或开发环境可用。
- 前端 `getSessionConnectionDiagnostics()` 只读导出连接租约状态。
- Micrometer 指标：rows 流打开、活投影重同步、协议主版本不匹配、冷回放重复
  rowId；case 层只发遥测事件，app 层写 `MeterRegistry`。

## 验收结果与剩余欠账

### 已完成

- `ConversationColdReplayTest`、`ProjectionResumeDeciderTest` 已补齐并通过；
  `ProjectionResumeDecider` 是生产类，已接回 `SessionProjectionService.querySnapshot()`。
- 长会话：516 行会话 API 冷构建 304ms、热快照 192ms；前端点击到首批虚拟行
  约 912ms（满足 2 秒），虚拟化只挂载约 2 行。
- 分页：同一会话三页 126 / 88 / 89 行，合计 303 行、`overlap=0`，每页 52–75ms。
- 顶部加载更早记录：已改为按真实 DOM 锚点逐帧校正，不再用估算索引定位；
  真实浏览器复验 `markerDeltaPx=0`。
- 刷新：子会话的提示词、执行轨迹、终答均在，`历史身份缺失` 不再出现。
- 后端重启：重启后页面数据与轨迹保持，重新打开会话可正常冷回放。
- 三层子 Agent：主会话 → 子会话 → 孙会话真实跑通；主会话卡片、左侧子会话
  入口、右侧面板内再点孙 Agent 卡片三条路径都能打开完整提示词、轨迹和终答。
- HITL：运行中刷新后问题仍在，回答后问题卡与 run 一起收口。
- HITL 实时状态：`ask_user_question / plan_approval / desktop_control` 的让步帧
  现在带 `runStatus=waiting_input`，实时不再误显示“本轮已结束但没有最终说明”。
- OpenUI：真实会话可渲染完整看板；`/openui-demo` 模拟流式 400ms 出现首个
  渲染节点，文本持续增长到 1200ms 完整、2000ms 收口。
- 多入口、连接收口、跨标签页收敛此前已做真实浏览器验收，本轮未回退。

### 剩余欠账

- `specs/032/tasks.md` 仍是 0/119；本文是当前状态，不再逐项回填旧复选框。
- 服务重启后“逐 run 明确不可用原因”未做；当前表现是保留最后一份可用快照。
- 500 行首屏的 scroll anchor 已达标，但逐 run 的“不可用原因”提示仍未做。

## 证据基线

- 核对日期：2026-12-09
- 主要代码入口：
  - `ui/src/conversation/data/useConversationProjection.ts`
  - `ui/src/conversation/data/sessionConnection.ts`
  - `ui/src/conversation/data/conversationProjectionStore.ts`
  - `ui/src/conversation/render/buildTurnRenderUnits.ts`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationSessionState.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationSnapshot.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjection.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationTurnIdResolver.java`
  - `Cute-agent-app/src/main/resources/db/migrations/20261209_dialogue_run_turn_id.sql`
- 真实验收会话：`session-1796804192114-7227`（源 run `1796804196295-2091`，
  续跑 run `resume_3182e2a7380244d7b94bc973bc007b4f`，两者 `turn_id` 相同）。
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationLiveProjector.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/timeline/TimelineItemProjection.java`
- 保护测试：
  - `ui/src/conversation/data/conversationProjectionStore.test.ts`
  - `ui/src/conversation/data/sessionConnection.test.ts`
  - `ui/src/conversation/protocol/delta.test.ts`
  - `ui/src/components/ChatView/hitlDockFromRows.test.ts`
  - `ui/src/conversation/render/buildTurnRenderUnits.test.ts`
  - `ui/src/conversation/render/ConversationTurnView.test.tsx`
  - `ui/src/components/ChatView/VirtualizedTurnList.test.ts`
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/SessionProjectionTest.java`
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/ConversationRowMapperTest.java`
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/ConversationLiveProjectorTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/application/ConversationColdReplayTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/application/ProjectionResumeDeciderTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/stream/AgentSessionPrinterSubAgentFinishTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/ledger/timeline/TimelineItemProjectionTest.java`
