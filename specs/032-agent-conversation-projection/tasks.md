# Tasks: Agent Conversation Projection

**Input**: Design documents from `specs/032-agent-conversation-projection/`

**Prerequisites**: `plan.md`, `spec.md`, `research.md`, `data-model.md`, `contracts/`, `quickstart.md`

**Tests**: 本 feature 明确要求 live/cold parity、入口 e2e 和失败 fixture，因此包含测试任务。

> **2026-12-02 符合度审计**：本清单尚未完成，不能按“032 已全部实现”验收。
> 当前代码已有 projection 基座和部分主链接线，但 typed 时间线直渲染、旧展示链退役、
> taskIndex / queue / plan / 命令错误码、历史身份回填和端到端刷新验收仍有缺口。
> 第二轮已补终答同文收敛、游标分页越界、HITL 载荷类型和真实库身份证据，但主链
> 仍是 `buildProjectionChatList -> Dialogue` 适配，任务状态不因此提前勾选。
> 审计证据与剩余 P0/P1 见
> `docs/plans/active/2026-12-02-032-spec-completeness-audit.md`。
>
> **2026-12-02 止血修复**：执行轨迹重复、终答被替换、刷新正文回退、空流重连
> 这 4 条已在旧链路上单独修复，记录见
> `docs/plans/active/2026-12-02-timeline-conclusion-reconnect-hotfix.md`。
> 它们不勾选本清单中的 032 任务，也不改变 032 的验收口径。
>
> **2026-12-09 现状**：本清单仍是原始计划，复选框不代表当前实现状态。
> 当前真实状态、已完成/已裁剪/未完成项见
> `docs/plans/active/2026-12-09-conversation-architecture-status.md`。
> 12-02 审计里的 workspace 级 stream/command 方案后来已回撤，不能按该审计继续验收；
> 物化 row 表也已明确改为服务端内存投影。

## Format: `[ID] [P?] [Story] Description`

- **[P]**: 可并行（不同文件、无未完成依赖）
- **[Story]**: 所属用户故事（US1–US7）
- 每个任务都包含精确文件路径

## Path Conventions

- 后端模块：`Cute-agent-domain/`、`Cute-agent-case/`、`Cute-agent-trigger/`、`Cute-agent-infrastructure/`、`Cute-agent-app/`
- 前端：`ui/src/`
- 规格与契约：`specs/032-agent-conversation-projection/`

---

## Phase 1: Setup

**Purpose**: 冻结协议、建立 fixture 骨架，不改变生产行为。

- [ ] T001 冻结 wire 契约并校对 `specs/032-agent-conversation-projection/contracts/conversation-protocol-v1.md`
- [ ] T002 [P] 建立 row schema golden 与未知 kind/未知字段样例 `specs/032-agent-conversation-projection/contracts/conversation-rows-v1.schema.json`
- [ ] T003 [P] 新增 TypeScript 协议类型骨架 `ui/src/conversation/protocol/rows.ts`
- [ ] T004 [P] 新增 delta/snapshot 类型骨架 `ui/src/conversation/protocol/delta.ts`、`ui/src/conversation/protocol/snapshot.ts`
- [ ] T005 [P] 新增协议校验与版本拒绝骨架 `ui/src/conversation/protocol/validation.ts`
- [ ] T006 [P] 新增 `ConversationRow` wire JSON 字段常量与 golden 样例骨架 `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationRowWireContract.java`
- [ ] T007 [P] 新增 live/cold 失败 fixture 目录与样例 `Cute-agent-app/src/test/resources/conversation-projection/fixtures/`
- [ ] T008 [P] 新增 feature flag 配置骨架 `ui/src/conversation/data/featureFlags.ts`
- [ ] T009 [P] 新增协议 golden 校验脚本 `scripts/check-conversation-protocol.ps1`

**Checkpoint**: 协议、fixture、类型骨架可评审，生产 UI 未改变。

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: 所有用户故事共享的 projection、transport、身份和文件投影基座。

**⚠️ CRITICAL**: 本阶段完成前不开始用户故事实现。

- [ ] T010 实现唯一 wire `ConversationRow` 模型、字段映射与 `TimelineItemView` 映射（引用 `data-model.md` `ConversationRow.protocolVersion`、`ConversationRow.rowId`、`ConversationRow.entityId`、`ConversationRow.sessionId`、`ConversationRow.runId`、`ConversationRow.turnId`、`ConversationRow.assistantResponseId`、`ConversationRow.kind`、`ConversationRow.status`、`ConversationRow.orderKey`、`ConversationRow.parentRowId`、`ConversationRow.createdAt`、`ConversationRow.updatedAt`、`ConversationRow.payload`）`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/ConversationRow.java`
- [ ] T011 实现 row 身份规则（assistant/tool/artifact/subagent/plan/hitl/notice/turn/user）`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/ConversationRowIdentity.java`
- [ ] T012 实现 `SessionProjection` 核心状态（引用 `data-model.md` `SessionProjection.sessionId`、`SessionProjection.workspaceId`、`SessionProjection.logEpoch`、`SessionProjection.seq`、`SessionProjection.rows`、`SessionProjection.order`、`SessionProjection.turnIndex`、`SessionProjection.state`、`SessionProjection.deltaWindow`、`SessionProjection.leases`）`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjection.java`
- [ ] T013 实现 snapshot/delta 生成与 `logEpoch`/`seq`/`watermark`（引用 `data-model.md` `ConversationSnapshot.logEpoch`、`ConversationSnapshot.seq`、`ConversationSnapshot.watermark`、`ConversationSnapshot.status`、`ConversationSnapshot.rows`、`ConversationSnapshot.hasOlder`、`ConversationSnapshot.state`）`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationSnapshotBuilder.java`
- [ ] T014 实现五类 delta 操作与连续水位校验（引用 `data-model.md` `ConversationDelta.upsertRow`、`ConversationDelta.appendText`、`ConversationDelta.updateStatus`、`ConversationDelta.removeRow`、`ConversationDelta.snapshotRequired`）`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationDeltaApplier.java`
- [ ] T015 实现 session projection 注册表与 lease/evict `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationProjectionRegistry.java`
- [ ] T016 实现 workspace SSE 连接与 topic 订阅 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/WorkspaceStreamController.java`
- [ ] T017 实现服务端 resume/snapshot 裁决 `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ProjectionResumeDecider.java`
- [ ] T018 实现命令信封、`SessionState`、服务端 `userInput` 行、只读 `plan` 行与 ACK 端点（引用 `data-model.md` `CommandEnvelope.commandId`、`CommandEnvelope.clientCommandId`、`CommandEnvelope.type`、`CommandEnvelope.sessionId`、`CommandEnvelope.payload`；`Acknowledgement.commandId`、`Acknowledgement.accepted`、`Acknowledgement.rowId`、`Acknowledgement.errorCode`、`Acknowledgement.state`；`SessionState.pendingInteractions`、`SessionState.todoPlan`、`SessionState.queue`、`SessionState.runStatus`、`SessionState.lastError`）`Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/WorkspaceCommandController.java`、`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionStateView.java`、`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/UserInputProjector.java`、`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/PlanProjector.java`
- [ ] T019 实现命令幂等与 pending registry `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/CommandAcknowledgementService.java`
- [ ] T020 验证已存在的子会话身份迁移与列类型，确认无需额外索引（引用 `data-model.md` `SubagentLink.child_session_id`、`SubagentLink.child_request_id`）`Cute-agent-app/src/main/resources/db/migrations/20261130_tool_invocation_child_identity.sql`
- [ ] T021 验证 schema.sql 与实体/mapper/view 已消费子会话身份字段 `Cute-agent-app/src/main/resources/db/schema.sql`、`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/entity/ToolInvocation.java`
- [ ] T022 验证派发开始时幂等写入 `child_session_id` / `child_request_id`，补运行中回归测试 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentRunner.java`
- [ ] T023 实现 `WorkspaceFileProjection` 与 `WorkspaceTaskProjection` 基座（引用 `data-model.md` `WorkspaceFileProjection.workspaceId`、`WorkspaceFileProjection.generation`、`WorkspaceFileProjection.seq`、`WorkspaceFileProjection.entries`、`WorkspaceFileProjection.lastFullScanAt`；`WorkspaceTaskProjection.taskId`、`WorkspaceTaskProjection.title`、`WorkspaceTaskProjection.status`、`WorkspaceTaskProjection.sessionId`、`WorkspaceTaskProjection.updatedAt`）`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/workspace/WorkspaceFileProjection.java`、`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/workspace/WorkspaceTaskProjection.java`
- [ ] T024 实现文件 watcher 与 generation 递增 `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/gateway/WorkspaceFileWatcher.java`
- [ ] T025 实现前端 workspace 单连接 registry `ui/src/workspace/connection/workspaceConnectionRegistry.ts`
- [ ] T026 实现前端 `ConversationProjectionStore`（snapshot 替换、delta 连续、gap 重订阅）`ui/src/conversation/data/conversationProjectionStore.ts`
- [ ] T027 实现前端订阅与 topic 路由 `ui/src/conversation/data/conversationSubscription.ts`
- [ ] T028 实现协议版本守卫与未知 kind fallback（引用 `data-model.md` `ConversationRow.kind`）`ui/src/conversation/render/ConversationRowView.tsx`
- [ ] T029 实现 projection/transport 指标 `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ProjectionMetrics.java`、`ui/src/conversation/data/projectionDiagnostics.ts`

**Checkpoint**: 共享基座就绪；US1–US7 可并行开发。

---

## Phase 3: User Story 1 - 每条执行轨迹只出现一次 (Priority: P1) 🎯 MVP

**Goal**: 同一轮中的助手正文、工具、子 Agent 和终答各自只出现一次，顺序稳定。

**Independent Test**: 执行多轮输出 + 并行工具 + 后台任务 + 子 Agent 的任务，在运行中、完成后、刷新后检查重复。

### Tests for User Story 1

- [ ] T030 [P] [US1] 新增重复助手正文失败 fixture `ui/src/conversation/data/conversationProjectionStore.test.ts`
- [ ] T031 [P] [US1] 新增工具完成态回退失败 fixture `ui/src/conversation/render/ConversationRowView.test.tsx`
- [ ] T032 [P] [US1] 新增终答被下一轮替换失败 fixture `Cute-agent-app/src/test/java/org/wwz/ai/test/application/ConversationProjectionParityTest.java`

### Implementation for User Story 1

- [ ] T033 [US1] 实现助手段 `assistantText` 单 row append 与 `reasoning` 同 response 投影 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/AssistantTextProjector.java`、`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/ReasoningProjector.java`
- [ ] T034 [US1] 实现工具行终态单向锁与 `artifact` 投影 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/ToolCallProjector.java`、`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/ArtifactProjector.java`
- [ ] T035 [US1] 实现 turnHeader、systemNotice 与 run/turn 边界 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/TurnProjector.java`、`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/SystemNoticeProjector.java`
- [ ] T036 [US1] 实现稳定 orderKey 分配 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/ConversationOrderAllocator.java`
- [ ] T037 [US1] 实现后端 live/cold 同源归约入口 `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java`
- [ ] T038 [US1] 实现前端 `buildTurnRenderUnits` 纯分组 `ui/src/conversation/render/buildTurnRenderUnits.ts`
- [ ] T039 [US1] 实现 `ConversationTimeline` 与 10 种 kind 的叶子 row 渲染 `ui/src/conversation/render/ConversationTimeline.tsx`
- [ ] T040 [US1] 修正完成工具组的扫光状态来源，确保 `group.active=false` 后不再挂 `thinking-shimmer` `ui/src/components/Dialogue/AgentStepTimeline.tsx`、`ui/src/components/Dialogue/agentProcessModel.ts`
- [ ] T041 [US1] 调整轮次边界间距与 turn header `ui/src/conversation/render/ConversationTimeline.css`
- [ ] T042 [US1] 接入主会话灰度开关 `ui/src/components/ChatView/ChatWorkspaceLayout.tsx`

**Checkpoint**: US1 可独立验收；重复助手/工具/终答为 0。

---

## Phase 4: User Story 2 - 刷新、断线和重启后恢复一致 (Priority: P1)

**Goal**: 刷新、断线、重启后行身份、顺序、状态一致；待确认交互不丢。

**Independent Test**: 在运行中工具、已完成工具、待确认交互三种状态下刷新/断线/重启。

### Tests for User Story 2

- [ ] T043 [P] [US2] 新增 snapshot 替换失败 fixture `ui/src/conversation/data/conversationSnapshotRecovery.test.ts`
- [ ] T044 [P] [US2] 新增 delta gap/epoch 失败 fixture `ui/src/conversation/protocol/apply.test.ts`
- [ ] T045 [P] [US2] 新增服务重启 resume 裁决测试 `Cute-agent-app/src/test/java/org/wwz/ai/test/application/ProjectionResumeDeciderTest.java`

### Implementation for User Story 2

- [ ] T046 [US2] 实现 snapshot 尾窗与恢复起点查询，不含 loadOlder `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/ConversationSnapshotWindowService.java`
- [ ] T047 [US2] 实现断线重连只发一次 snapshot 或连续 delta `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ProjectionReconnectService.java`
- [ ] T048 [US2] 实现客户端 gap 丢弃与重新 snapshot `ui/src/conversation/data/gapRecovery.ts`
- [ ] T049 [US2] 实现 epoch 变化时清空旧 store `ui/src/conversation/data/conversationProjectionStore.ts`
- [ ] T050 [US2] 实现待确认交互随 snapshot 恢复 `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionStateSnapshotBuilder.java`
- [ ] T051 [US2] 移除 follow_idle 1 秒重连路径 `ui/src/components/ChatView/useConversationStream.ts`
- [ ] T052 [US2] 保留空闲 workspace 连接与心跳 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/WorkspaceStreamController.java`

**Checkpoint**: US2 可独立验收；刷新/断线/重启无重复、无丢失。

---

## Phase 5: User Story 3 - 子 Agent 是独立会话 (Priority: P1)

**Goal**: 从任意入口打开任意层级子 Agent，都能看到提示词、轨迹和终答。

**Independent Test**: 创建三层子 Agent，从主会话卡、左侧树、右侧面板分别打开。

### Tests for User Story 3

- [ ] T053 [P] [US3] 新增运行中子 Agent 身份 fixture `Cute-agent-app/src/test/java/org/wwz/ai/test/application/SubagentIdentityProjectionTest.java`
- [ ] T054 [P] [US3] 新增三层嵌套入口 e2e `ui/src/components/ChatView/SubagentEntry.e2e.test.tsx`
- [ ] T055 [P] [US3] 新增空态语义测试（建立中 vs 无身份）`ui/src/components/Dialogue/AgentDetailPanel.test.tsx`

### Implementation for User Story 3

- [ ] T056 [US3] 实现 `subagent` row 投影（引用 `data-model.md` `ConversationRow.entityId`、`ConversationRow.parentRowId`）`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/SubagentProjector.java`
- [ ] T057 [US3] 回放投影优先读结构化子会话列 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/projector/impl/SubagentToolInvocationProjector.java`
- [ ] T058 [US3] 实现子会话独立 `SessionPane` `ui/src/app-shell/SubagentSessionSidePane.tsx`
- [ ] T059 [US3] 删除 `renderAgentTab` 对主会话 `chatList` 的身份扫描 `ui/src/components/ChatView/index.tsx`
- [ ] T060 [US3] 统一子 Agent 空态为“建立中 / 加载中 / 不可用” `ui/src/utils/chat/agentPreviewState.ts`
- [ ] T061 [US3] 支持子 Agent 再派发子 Agent 的递归入口 `ui/src/app-shell/SessionPane.tsx`
- [ ] T062 [US3] 子 Agent 目录运行态接 projection `ui/src/components/ChatView/SubAgentsPanel.tsx`

**Checkpoint**: US3 可独立验收；三层嵌套任意入口一致。

---

## Phase 6: User Story 4 - 所有 Agent 写入的文件实时可见 (Priority: P1)

**Goal**: 主 Agent、后台 Agent、任意层级子 Agent、用户和外部编辑器的文件变化都实时进入左侧文件树。

**Independent Test**: 分别让主/后台/子/孙 Agent 创建、修改、重命名、删除文件，不打开会话面板观察文件树。

### Tests for User Story 4

- [ ] T063 [P] [US4] 新增文件写入实时可见 fixture `Cute-agent-app/src/test/java/org/wwz/ai/test/application/WorkspaceFileProjectionTest.java`
- [ ] T064 [P] [US4] 新增刚创建文件预览竞态测试 `ui/src/workspace/files/filePreview.test.ts`
- [ ] T065 [P] [US4] 新增旧 generation 覆盖新状态失败 fixture `ui/src/workspace/files/workspaceFileProjection.test.ts`

### Implementation for User Story 4

- [ ] T066 [US4] 实现 `FileEntry` 投影字段（引用 `data-model.md` `FileEntry.path`、`FileEntry.name`、`FileEntry.type`、`FileEntry.size`、`FileEntry.mtime`、`FileEntry.contentVersion`、`FileEntry.origin`、`FileEntry.writerAgentId`、`FileEntry.deleted`）`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/workspace/WorkspaceFileEntry.java`
- [ ] T067 [US4] 实现文件 snapshot API `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/WorkspaceFileController.java`
- [ ] T068 [US4] 实现 `files` topic delta 发布 `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/workspace/WorkspaceFileDeltaPublisher.java`
- [ ] T069 [US4] 实现文件预览带 generation/contentVersion `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/WorkspaceFilePreviewController.java`
- [ ] T070 [US4] 删除 `WorkspaceFileUiEventAdapter` 的根会话转发语义 `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/WorkspaceFileUiEventAdapter.java`
- [ ] T071 [US4] 实现前端 `workspaceFileProjection` `ui/src/workspace/files/workspaceFileProjection.ts`
- [ ] T072 [US4] 实现左侧文件树订阅 `ui/src/workspace/files/useWorkspaceFileTreeData.ts`
- [ ] T073 [US4] 工具卡文件预览接 workspace 事实 `ui/src/components/Dialogue/tools/toolPreviewSource.ts`
- [ ] T074 [US4] 实现外部进程 watcher 收敛与周期扫描 `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/gateway/WorkspaceFileReconciler.java`
- [ ] T075 [US4] 实现文件树 generation 拒绝旧响应 `ui/src/workspace/files/useWorkspaceFileTreeWatchers.ts`

**Checkpoint**: US4 可独立验收；任意 Agent 文件 2 秒内可见且可预览。

---

## Phase 7: User Story 5 - 所有入口读取同一份会话 (Priority: P2)

**Goal**: 主会话、左侧树、右侧面板、预览和多个标签页显示同一份 session 数据。

**Independent Test**: 同时打开同一会话的多个入口，切换、刷新、对比行身份与状态。

### Tests for User Story 5

- [ ] T076 [P] [US5] 新增多入口行集合一致性测试 `ui/src/app-shell/sessionDataLayer.test.ts`
- [ ] T077 [P] [US5] 新增多标签页收敛测试 `ui/src/workspace/connection/workspaceConnectionRegistry.test.ts`
- [ ] T078 [P] [US5] 新增刷新后不分叉测试 `ui/src/components/ChatView/ChatWorkspaceLayout.test.tsx`

### Implementation for User Story 5

- [ ] T079 [US5] 实现 `SessionDataLayer` 引用计数 lease `ui/src/app-shell/sessionDataLayer.ts`
- [ ] T080 [US5] 实现 `SessionPane(sessionId)` 统一入口 `ui/src/app-shell/SessionPane.tsx`
- [ ] T081 [US5] tab 只持久化 sessionId/childSessionId `ui/src/components/ChatView/workspaceTabSentinel.ts`
- [ ] T082 [US5] 删除按入口各自投影的旧 store 依赖 `ui/src/components/ChatView/index.tsx`
- [ ] T083 [US5] 实现多标签页 clientId 与最终收敛 `ui/src/workspace/connection/workspaceConnectionRegistry.ts`
- [ ] T084 [US5] 实现入口切换不重复订阅 `ui/src/conversation/data/conversationSubscription.ts`

**Checkpoint**: US5 可独立验收；任意入口行集合一致。

---

## Phase 8: User Story 6 - 命令、确认和轮次边界清晰 (Priority: P2)

**Goal**: 发送、停止、排队、引导、确认都有明确结果；刷新后仍能继续。

**Independent Test**: 执行 send/stop/queue/guide/resolve，分别在中途刷新和断线。

### Tests for User Story 6

- [ ] T085 [P] [US6] 新增重复命令幂等测试 `Cute-agent-app/src/test/java/org/wwz/ai/test/application/CommandAcknowledgementServiceTest.java`
- [ ] T086 [P] [US6] 新增 ACK 丢失对账测试 `ui/src/conversation/data/pendingCommandRegistry.test.ts`
- [ ] T087 [P] [US6] 新增 HITL 刷新恢复测试 `ui/src/components/ChatView/hitlDockModel.test.ts`

### Implementation for User Story 6

- [ ] T088 [US6] 实现 Composer 命令提交与乐观 userInput `ui/src/components/ChatView/index.tsx`
- [ ] T089 [US6] 实现 ACK 后稳定行替换 `ui/src/conversation/data/pendingCommandRegistry.ts`
- [ ] T090 [US6] 实现队列编辑/删除/立即发送/暂停/恢复/重排 `ui/src/conversation/features/queue/QueueStore.ts`
- [ ] T091 [US6] 实现 `hitl` row 与 `pendingInteractions` 同步 `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/HitlProjector.java`
- [ ] T092 [US6] 实现重复确认不重复执行 `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/InteractionCommandHandler.java`
- [ ] T093 [US6] 扩展 `TurnProjector` 处理停止/引导后的轮次边界，依赖 T035 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/TurnProjector.java`

**Checkpoint**: US6 可独立验收；无重复用户行、无悬挂交互。

---

## Phase 9: User Story 7 - 长会话和历史回放可用 (Priority: P3)

**Goal**: 500+ 行首屏可用，旧历史按统一模型重建，无法重建时明确不可用。

**Independent Test**: 打开数百行会话并滚动加载；打开旧版本 run。

### Tests for User Story 7

- [ ] T094 [P] [US7] 新增 500 行首屏/分页测试 `ui/src/conversation/render/ConversationTimeline.test.tsx`
- [ ] T095 [P] [US7] 新增旧 run cold replay parity 测试 `Cute-agent-app/src/test/java/org/wwz/ai/test/application/ConversationColdReplayTest.java`
- [ ] T096 [P] [US7] 新增不可重建历史明确失败测试 `ui/src/components/ChatView/TimelineDebugPanel.test.tsx`

### Implementation for User Story 7

- [ ] T097 [US7] 独占实现 `loadOlder` 分页与 tail snapshot 组装 `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/ConversationOlderQueryService.java`
- [ ] T098 [US7] 实现旧 run 按需 cold replay `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ConversationHistoryReplayService.java`
- [ ] T099 [US7] 实现历史行虚拟化与 live tail 分离 `ui/src/components/ChatView/VirtualizedTurnList.tsx`
- [ ] T100 [US7] 实现 scroll anchor 与 load older 去重 `ui/src/conversation/render/scrollAnchor.ts`
- [ ] T101 [US7] 实现不可重建历史空态与原因 `ui/src/components/ChatView/index.tsx`
- [ ] T102 [US7] 增加历史重建指标 `ui/src/conversation/data/projectionDiagnostics.ts`

**Checkpoint**: US7 可独立验收；旧历史不静默空白、不回退旧链路。

---

## Phase 10: Polish & Cross-Cutting Concerns

**Purpose**: 删除旧链路、性能收口、文档同步和最终验收。

- [ ] T103 删除 `combineData` 与旧事件状态机 `ui/src/utils/chat.ts`
- [ ] T104 删除 `chat.tasks` / `multiAgent.tasks` / `handleTaskData` 依赖 `ui/src/utils/chat.ts`
- [ ] T105 删除 `projectChatWithTimelineSource` / `buildSessionTimelineChat` `ui/src/utils/chat/sessionTimelineChat.ts`
- [ ] T106 删除 `deriveAgentProcessTaskModel` 对 `chat.tasks` 的依赖 `ui/src/components/Dialogue/agentProcessModel.ts`
- [ ] T107 删除旧 run timeline SSE 与按 session follow 入口 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/RunTimelineStreamController.java`
- [ ] T108 全仓扫描旧符号并清理未使用导入 `ui/src/`、`Cute-agent-case/src/main/java/`
- [ ] T109 [P] 更新 `docs/architecture/timeline-render-contract.md`
- [ ] T110 [P] 更新 `docs/architecture/session-preview-contract.md`
- [ ] T111 [P] 更新 `docs/architecture/agent-stream-accumulator-contract.md`
- [ ] T112 [P] 更新 `docs/architecture/frontend-architecture.md`
- [ ] T113 [P] 更新 `docs/reference/database-schema.md` 与 `docs/reference/event-catalog.md`
- [ ] T114 [P] 更新 `docs/reference/api-catalog.md` 与 `docs/reference/test-suite-map.md`
- [ ] T115 [P] 更新 `docs/architecture/known-drift.md`
- [ ] T116 运行 `scripts\check-docs.ps1` 并修复 failure/broken link
- [ ] T117 运行 `pnpm test`、`pnpm lint`、`pnpm build`
- [ ] T118 运行 `mvn test -pl Cute-agent-app -DskipTests=false`
- [ ] T119 执行 `quickstart.md` 场景 A–J 并记录证据

### resultMap 信封退役（Phase 6 剩余项）

> 来源：`docs/plans/active/2026-12-09-resultmap-retirement-typed-stream-event-plan.md` Phase 6。
> 该计划的 P0–P3、段终态和 Phase 6 第一步已完成；以下为尚未落地的部分。
> `resultMap` 旧账本兼容已按用户要求彻底移除：生产端 0 写入，读取端也不再遍历信封链。

- [x] T120 [P] 停止 `AgentSessionPrinter` 产生双层 `resultMap` wrapper，阶段/工具载荷改为扁平字段 `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentSessionPrinter.java`
- [x] T121 [P] 停止 `BaseAgentStreamEventHandler` 写 `payload.resultMap`，输出 canonical 扁平字段 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/handler/BaseAgentStreamEventHandler.java`
- [x] T122 [P] 后台控制帧 `run_wake` / `background_task_settled` 改扁平 payload `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskAutoContinuationApplicationService.java`、`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskUiSettlementAdapter.java`
- [x] T123 [P] 文件事件改扁平 payload `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/WorkspaceFileUiEventAdapter.java`、`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceFileRegistration.java`
- [x] T124 回放侧停止构造嵌套 `resultMap` `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ReplayProjector.java`、`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/projector/impl/AbstractToolInvocationProjector.java`、`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/RunFinalEventAssembler.java`
- [x] T125 `StreamPayloadResolver` 只读扁平 `eventData` / `stage` / `toolResult`；删除 `resultMap` 链遍历，不再保留旧帧兼容入口 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/timeline/StreamPayloadResolver.java`
- [x] T126 [P] 前端 wire 读取删除全部 `resultMap` 嵌套分支，只消费扁平字段 `ui/src/utils/chat.ts`、`ui/src/utils/timelineItems.ts`、`ui/src/utils/chat/toolCalls.ts`、`ui/src/utils/chat/subagent.ts`
- [x] T127 全仓 `resultMap` 符号扫描，确认新链路生产端 0 引用 `ui/src/`、`Cute-agent-case/src/main/java/`、`Cute-agent-domain/src/main/java/`
- [x] T128 补回归：运行中工具行在无 `resultMap` 时仍带 `toolCallId/toolName/childSessionId`；旧历史帧不再兼容，删除相关兜底断言
- [x] T129 删除前端 `EventData.resultMap` 类型与 `ResultMap.resultMap` 自引用，编译器保证不再有嵌套读取 `ui/src/types/message.ts`
- [x] T130 同步 `event-catalog`、`timeline-render-contract`、`known-drift`、`test-suite-map` 与本计划文档

**Checkpoint**: 新链路唯一，旧链路无生产引用，文档与代码同步。

---

## Dependencies & Execution Order

### Phase Dependencies

- **Phase 1 Setup**: 无依赖，可立即开始。
- **Phase 2 Foundational**: 依赖 Phase 1，阻塞所有用户故事。
- **Phase 3–9 User Stories**: 依赖 Phase 2；P1 优先，P2/P3 可在基座完成后并行。
- **Phase 10 Polish**: 依赖目标用户故事完成。

### User Story Dependencies

- **US1**: 依赖 Foundational；无其他故事依赖。
- **US2**: 依赖 Foundational；与 US1 可并行，但共享 store 测试文件时串行。
- **US3**: 依赖 Foundational + T020–T022 身份列；与 US1/US2 可并行。
- **US4**: 依赖 Foundational 的文件投影；与 US1–US3 可并行。
- **US5**: 依赖 US1–US3 的 `SessionPane` 与 store。
- **US6**: 依赖 Foundational 的命令 ACK；与 US5 可并行，但共享 ChatView 文件时串行。
- **US7**: 依赖 US1/US2 的 snapshot/delta 与 cold replay。

### Within Each User Story

- 测试先写并确认失败。
- 模型/投影先于服务，服务先于入口。
- 契约变更先更新 `contracts/` 再改实现。

---

## Parallel Execution Examples

### US1

```text
T030 重复助手正文 fixture
T031 工具完成态 fixture
T032 终答替换 fixture
```

### US2

```text
T043 snapshot 替换 fixture
T044 delta gap/epoch fixture
T045 服务重启裁决测试
```

### US3

```text
T053 运行中身份 fixture
T054 三层入口 e2e
T055 空态语义测试
```

### US4

```text
T063 文件实时 fixture
T064 刚创建预览竞态
T065 旧 generation 覆盖
```

---

## Implementation Strategy

### MVP First (US1)

1. 完成 Setup + Foundational。
2. 完成 US1，验证重复助手/工具/终答为 0。
3. 停止并独立验收，再进入 US2。

### Incremental Delivery

1. US1 → 主会话单轨迹稳定。
2. US2 → 刷新/断线/重启一致。
3. US3 → 子 Agent 独立会话。
4. US4 → 文件实时可见。
5. US5/US6 → 多入口与命令/HITL。
6. US7 → 长会话与旧历史。
7. Polish → 删除旧链路、文档收口。

### Parallel Team Strategy

- 基座完成后：后端负责 projection/transport，前端负责 store/render。
- 文件投影与子 Agent 身份可由不同开发者并行。
- 共享文件 `ui/src/components/ChatView/index.tsx`、`ui/src/utils/chat.ts` 必须串行修改。

---

## Notes

- `[P]` 仅表示不同文件且无未完成依赖。
- 每个任务完成后更新对应测试与文档影响面。
- 不提交 `git commit` / `git push`，除非用户明确要求。
- 旧链路在 T103–T107 一次性删除，不保留兼容适配器。
- `resultMap` 的旧持久化帧兼容已删除：生产端 0 写入，读取端 0 遍历；`task.resultMap` 只是视觉组件的视图字段，不是 wire 协议（T120–T130）。

---

## Phase 6：wire payload 判别联合（FR-037 / FR-038）

> 本段是 2026-12-11 追加的当前任务，不改写上面的历史复选框。

- [x] T131 后端新增 `ConversationRowPayload` sealed interface 与 10 个 kind 的 payload record。
- [x] T132 后端新增 `ConversationRowPayloads.of(kind, map)`，只输出 schema 字段。
- [x] T133 `ConversationRow` 的 wire `payload` 改为 typed record；内部归约 map 不外泄。
- [x] T134 协议主版本升到 2.0（后端 `ConversationProtocol.MAJOR`、前端 `CONVERSATION_PROTOCOL_MAJOR`）。
- [x] T135 前端 `ConversationRow` 改为按 kind 收窄的判别联合，`normalizeConversationRow` 按 kind 解析 payload。
- [x] T136 前端所有 payload 消费点按 kind 收窄；`conversationProjectionStore` 的合并/追加按 kind 处理。
- [x] T137 新增后端序列化契约测试：字段集合、未知键丢弃、往返一致、未知 kind fallback。
- [x] T138 新增前端协议测试：每种 kind 的 payload 解析与未知字段丢弃。
- [x] T139 全量 `tsc` / `vitest` / 后端测试通过，并同步 `docs/architecture/timeline-render-contract.md`、`docs/reference/test-suite-map.md`。
