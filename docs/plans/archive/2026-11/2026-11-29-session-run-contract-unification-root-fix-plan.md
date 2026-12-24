# 会话 Run 契约统一与子 Agent 回放根治计划

> 2026-12-22 王确认免验收，直接归档。

日期：2026-11-29  
范围：`D:\Java Code\ai-agent\Cute-agent`  
状态：已实施  
优先级：P0

## 1. 背景

同一套 `Dialogue` 渲染器，在四个入口表现出四种不同结果：

1. 新会话第一次发送消息，弹出「requestId 对应的 run 不存在」。
2. 后台子 Agent 完成后的唤醒轮被并进第一轮，第一轮终答被替换。
3. 从左侧会话列表点进子会话，能看到提示词和终答，但展开后中间执行轨迹为空。
4. 从主会话区上方 Agent 列表点进子 Agent，显示「历史身份缺失」。

这些不是四个独立 UI bug，而是同一类契约缺失：

```text
UI 的 requestId、账本里的 run、可回放的 timeline
没有统一成一个明确的状态机；
会话的父子上下文、run 的种类
又都靠调用方传参或从 query 文本猜。
```

本计划不继续给单个入口打补丁，而是把四个契约补成显式数据：

```text
session scope  -> 这个会话是根会话还是子会话
run kind       -> 这个 run 是用户轮还是后台唤醒轮
agent identity -> 这张 Agent 卡对应哪个 childSessionId / childRequestId
replay state   -> 这个 run 现在可不可回放
```

## 2. 根因

### 2.1 共用的是末端渲染器，不是上游投影规则

三条入口最终都会到 `Dialogue`，但上游数据源和投影参数不同：

- 右侧工作区会话树：`SessionTimelinePreview -> useSessionTimelineView -> buildSessionTimelineChat`，`isolatedSession` 由 `sessionId` 自动判定。
- 左侧会话列表：`Home.handleSelectRecentSession` 直接切换主会话，进入 `ChatView` 主链路，随后 `projectChatWithTimelineSource` 重投影，但没有传 `isolatedSession`。
- 主会话区上方 Agent 列表：`AgentDetailPanel` 依赖父卡上的 `childSessionId`，而父回放没有稳定透出这个字段。

### 2.2 子 Agent 事件是双写的，读取上下文必须显式区分

子 Agent 的事件同时存在于：

- 父流：带 `parentToolUseId`，用于嵌到父 Agent 卡下面；
- 子会话账本：同样带父链标签，但读取时必须剥离。

`isolatedSession` 就是读取上下文开关：

- `ui/src/utils/chat/timelineProjection.ts:128` 只在开启时剥离外部父链；
- `ui/src/utils/conversationHistory.ts:105` 会按 `sessionId` 自动开启；
- `ui/src/utils/chat/sessionTimelineChat.ts:298` 的主链路重投影没有开启。

结果：子事件继续去找父卡，父卡在子会话里不存在，事件被挂起后丢弃，只剩空容器。

### 2.3 run 种类没有成为一等数据

- `ui/src/lib/turnGroups.ts:40` 用「query 为空」兜底判断 HITL 续跑；
- 后台唤醒轮同样没有 query，被误判成续跑；
- `ui/src/lib/turnGroups.ts:194` 合并轮次时取最后一个 run 的 `conclusion`，第一轮终答被覆盖。

后端 domain 有 `runKind`，但：

- `ConversationRunSummaryRespVO` 没有 `runKind`；
- `ConversationRunReplayRespVO` 没有 `runKind`；
- `ConversationHistoryReplayService.java:502` 目前靠 `query_text` 是否等于固定文案来推导；
- 前端 `ui/src/utils/conversationHistory.ts:490` 的 `toRunSummary` 又丢一次。

### 2.4 Agent 身份只活在实时帧里

- 父流 `subagent_start/end` 是瞬时帧，不进入账本时间线；
- 父工具回放的 `toolResult` 里有 JSON 文本，但 `AbstractToolInvocationProjector.appendSubAgentNestingTags` 只回填 `parentToolUseId/subAgentId/subAgentType`，没有回填 `childSessionId/childRequestId`；
- 前端 `resolveSubAgentDisplay` 明确不解析 observation 自由文本（`ui/src/utils/chat/subagent.ts:378`）。

所以刷新或回放后，身份只剩文本，没有结构化字段，Agent 列表无法订阅子会话。

### 2.5 replay 没有「未就绪」状态

前端一生成 `requestId` 就请求 replay（`ui/src/hooks/useSessionTimeline.ts:515`），但服务端 run 行要等请求到达后才创建。首会话 MCP 初始化慢，放大了竞态。

后端找不到 run 直接抛错（`AgentConversationHistoryController.java:270`），axios 全局拦截器又直接 toast（`ui/src/utils/request.ts:178`）。

本质是：**「UI 里有 requestId」被当成了「这个 run 已经可回放」**。

### 2.6 完整性保护没有数到子项

`ui/src/utils/chat/sessionTrace.ts:58` 的 `countRenderableSessionTrace` 只数顶层 `tasks` 和 `multiAgent.tasks`，不递归 `task.children`。

父 Agent 卡壳一直在，所以投影前后都计数为 6；子项从 3 变成 0 时，保护没有拦住空投影。

## 3. 设计契约

### C1：会话上下文必须由 sessionId 派生

`isolatedSession` 不再由调用方记忆，而是由投影入口根据 `sessionId` 统一派生：

```ts
isolatedSession = isSubAgentSessionId(sessionId)
```

根会话为 `false`，子会话为 `true`。所有入口共用这一条规则。

### C2：run kind 必须落库并贯穿读链路

在 `ai_agent_dialogue_run` 增加 `trigger_source`，run 创建时写入：

```text
background_task -> background_wake
其他 / 空       -> user
```

历史数据没有该列值时，读取侧保留旧文案兜底，保证旧 run 仍能正确分组。

`runKind` 必须出现在：

```text
ConversationRunSummaryRespVO
ConversationRunReplayRespVO
前端 ConversationRunSummary / ConversationRunReplay
前端 toRunSummary
```

轮次分组只认 `runKind`，不再用 query 是否为空判断后台唤醒。

### C3：Agent 身份必须是结构化字段

父 Agent 工具回放必须从已持久化的 observation JSON 中投影出：

```text
childSessionId
childRequestId
```

写入位置至少覆盖：

```text
resultMap.childSessionId
resultMap.childRequestId
外层 envelope 同名字段
```

前端只消费结构化字段，不回头解析自由文本。

### C4：replay 必须有明确的可回放状态

```text
本端刚发起、仍在 RUNNING -> 不请求 replay，实时 timeline 为主
run 已终态               -> 补一次 replay
run 行尚未创建           -> 视为 pending，不弹全局错误
历史 run                 -> 直接 replay
```

## 4. 分阶段实施

### P0：先写回归测试

目标：四个问题各有一条会失败的测试，修到绿后再进入下一阶段。

#### P0-1 replay 抢跑

文件：`ui/src/hooks/useSessionTimeline.pages.test.ts`

- 本端 RUNNING run 不调用 `getRunReplay`；
- run 变终态后调用一次；
- 历史 run 仍然直接调用；
- `RUN_PENDING` 不写入全局错误、不触发 toast。

#### P0-2 唤醒轮独立

文件：`ui/src/utils/conversationHistory.test.ts`、`ui/src/lib/turnGroups.test.ts`

- replay 返回 `runKind=background_wake` 时，`toRunSummary` 保留该字段；
- 两轮 run 分组后是两个 turn；
- 两轮 `conclusion` 都保留，第一轮不被第二轮覆盖；
- HITL `resume_` 仍合并成一个 turn。

#### P0-3 子会话重投影

文件：`ui/src/utils/chat/sessionTimelineChat.test.ts`、`ui/src/utils/chat/sessionTrace.test.ts`

- 子会话 chat 经 `projectChatWithTimelineSource` 后仍保留子项；
- 子项带外部 `parentToolUseId` 时被正确剥离，不丢失；
- `countRenderableSessionTrace` 递归统计 `children`；
- 父卡 0 子项、原卡 3 子项时，保护判定为「投影更少」。

#### P0-4 Agent 身份回放

文件：`Cute-agent-trigger/src/test/java/.../ConversationRunReplayVoMapperTest.java`、`Cute-agent-domain/src/test/java/.../TimelineItemProjectionTest.java`

- `llmObservation` 为包含 `childSessionId/childRequestId` 的 JSON 时，投影后的工具事件带这两个字段；
- replay VO 带 `runKind`；
- summary VO 带 `runKind`。

### P1：修复 replay 抢跑

#### P1-1 主对话不在 RUNNING 时抢跑

文件：

- `ui/src/hooks/useSessionTimeline.ts`
- `ui/src/components/ChatView/index.tsx`

做法：

- `useSessionTimeline` 增加「本端实时 run」参数，包含 `requestId/status/replayLoaded`；
- `status === RUNNING && replayLoaded === true` 时跳过 `loadRun`；
- 状态转终态后 effect 再触发一次 replay；
- 不改变历史 run 的按需加载。

#### P1-2 replay 未就绪不弹全局错误

文件：

- `Cute-agent-types/.../ResponseCode.java`
- `Cute-agent-trigger/.../AgentConversationHistoryController.java`
- `ui/src/utils/request.ts`
- `ui/src/hooks/useSessionTimeline.ts`

做法：

- 新增稳定结果码 `RUN_PENDING`；
- run 行不存在时返回 `RUN_PENDING`，不再返回带中文错误的 `UN_ERROR`；
- `request.ts` 对 `RUN_PENDING` 不 toast，转成带 code 的 typed error；
- `loadRun` 收到 `RUN_PENDING` 时做有界退避重试，不写全局 error；
- 重试仍失败时只显示行内提示，不阻断页面。

### P2：runKind 贯穿全链路

#### P2-1 数据库与写入

新增迁移：

```text
Cute-agent-app/src/main/resources/db/migrations/20261129_dialogue_run_trigger_source.sql
```

内容：

```sql
ALTER TABLE ai_agent_dialogue_run
  ADD COLUMN trigger_source VARCHAR(64) NULL COMMENT 'run 触发来源：background_task / user_inbox / NULL' AFTER entry_agent;
```

同步文件：

- `Cute-agent-app/src/main/resources/db/schema.sql`
- `Cute-agent-app/src/main/resources/mybatis/mapper/dialogue_run_ledger_mapper.xml`
- `DialogueRunStartRecord`
- `DialogueRun`
- `DialogueRunView`
- `ExecutionLedgerRunSupport.initializeRun`

`initializeRun` 写入 `request.getTriggerSource()`；子 Agent run 保持为空。

#### P2-2 读取与 VO

文件：

- `ConversationHistoryReplayService`
- `ConversationRunSummaryRespVO`
- `ConversationRunReplayRespVO`
- `AgentConversationHistoryController`
- `ConversationRunReplayVoMapper`

做法：

- `runKind = "background_task".equals(triggerSource) ? background_wake : user`；
- `triggerSource` 为空时保留旧的 `BACKGROUND_WAKE_DISPLAY_QUERY` 文案兜底；
- summary 与 replay 都透出 `runKind`。

#### P2-3 前端保留 runKind

文件：

- `ui/src/services/agentConversation.ts`
- `ui/src/utils/conversationHistory.ts`

做法：

- `ConversationRunReplay` 增加 `runKind`；
- `toRunSummary` 原样保留 `runKind`；
- `buildSessionTimelineChat` 继续用它设置 `backgroundWake`。

### P3：子会话投影隔离

#### P3-1 投影入口内部派生 isolatedSession

文件：`ui/src/utils/chat/sessionTimelineChat.ts`

做法：

- `projectChatWithTimelineSource` 内部用 `chat.sessionId` 调 `isSubAgentSessionId`；
- 把结果传给 `applyTimelineSourcesToChat`；
- 不再要求调用方记得传这个参数。

#### P3-2 完整性保护递归统计

文件：`ui/src/utils/chat/sessionTrace.ts`

做法：

- `countRenderableSessionTrace` 递归遍历 `task.children`；
- 同身份 key 只计一次；
- 父卡本身可渲染但子项全丢时，计数必须下降。

#### P3-3 终态补一次 replay

文件：`ui/src/hooks/useSessionTimeline.ts`

做法：

- 记录每个 requestId 的最近状态；
- 从 RUNNING 进入终态时，强制补一次 replay（每个 run 只补一次）；
- 覆盖 `SessionTimelinePreview`、`AgentDetailPanel` 和主对话三条链路。

### P4：Agent 身份回放

#### P4-1 回放投影补 child 身份

文件：

- `Cute-agent-domain/.../replay/projector/impl/AbstractToolInvocationProjector.java`
- 必要时 `TimelineItemProjection`

做法：

- 在 `appendSubAgentNestingTags` 中读取 `invocation.resolveResultText()`；
- 用现有 JSON 解析 helper 读取 `childSessionId/childRequestId`；
- 只在字段非空且目标为空时写入；
- 同时写入 `toolResult`、外层 envelope 和 `resultMap` 可达位置；
- 不解析自由文本，只解析 `SubAgentObservationBuilder` 产出的结构化 JSON。

#### P4-2 前端身份消费回归

文件：`ui/src/utils/chat/subagent.test.ts`、`ui/src/utils/chat/agentPreviewIdentity.test.ts`

- 父回放卡带结构化身份时，`resolveSubAgentDisplay` 返回 `childSessionId/childRequestId`；
- Agent 列表打开时不再走「历史身份缺失」分支；
- 身份缺失时仍保留明确空态，不猜测。

### P5：迁移与文档

1. 应用 `20261126_background_task_child_request_id.sql`。
2. 应用 `20261129_dialogue_run_trigger_source.sql`。
3. 重启后端，确认两张表字段存在。
4. 按第 6 节更新文档。

## 5. 验收标准

用同一条新会话用例复测：

1. 新会话第一次发送消息，不再弹「run 不存在」。
2. 后台子 Agent 完成后，第一轮与唤醒轮分开展示，两个终答都在。
3. 刷新后两轮仍分开，不重新合并。
4. 左侧会话列表点进子会话，展开能看到思考、工具卡、文件卡、终答。
5. 主会话区上方 Agent 列表点进子 Agent，能看到子会话轨迹，不显示「历史身份缺失」。
6. 右侧工作区会话树原有行为不回归。
7. HITL `AskUserQuestion` 的回答仍然合并成一个 turn，不出现两条状态条。

验证命令：

```powershell
cd ui
pnpm vitest run src/utils/chat/sessionTimelineChat.test.ts src/utils/chat/sessionTrace.test.ts src/utils/conversationHistory.test.ts src/lib/turnGroups.test.ts src/hooks/useSessionTimeline.pages.test.ts
pnpm lint
```

```powershell
mvn test -pl Cute-agent-domain -Dtest=TimelineItemProjectionTest -DskipTests=false
mvn test -pl Cute-agent-trigger -Dtest=ConversationRunReplayVoMapperTest -DskipTests=false
```

## 6. 文档影响面

代码落地后必须同步：

- `docs/reference/database-schema.md`：新增 `trigger_source` 字段。
- `docs/reference/api-catalog.md`：summary / replay 新增 `runKind`，replay 新增 `RUN_PENDING`。
- `docs/reference/event-catalog.md`：明确 `runKind` 与 `backgroundWake` 的语义。
- `docs/architecture/timeline-render-contract.md`：补充 `isolatedSession` 由 sessionId 派生、父子链剥离规则。
- `docs/reference/test-suite-map.md`：登记本次新增的回归测试。
- `docs/architecture/known-drift.md`：如发现旧计划与当前实现冲突，登记一条。

收尾运行：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

## 7. 风险与兼容

- 迁移是手工 SQL，不会自动执行；必须在重启前应用。
- 旧 run 没有 `trigger_source`，读取侧必须保留文案兜底，不能把旧后台唤醒轮误判成用户轮。
- 新增 `RUN_PENDING` 是协议变化，所有调用方都要按「pending 不是失败」处理。
- `countRenderableSessionTrace` 递归后可能改变已有保护的触发条件，必须跑相关测试。
- 工作区已有并行改动，尤其是 `BackgroundTaskAutoContinuationApplicationService.java`；实施时只做本计划范围内的最小修改，不覆盖、不回滚这些改动。

## 8. 明确不做

- 不新增第二套子 Agent 渲染链。
- 不从 observation 自由文本猜 `childSessionId`。
- 不为后台唤醒单独写一套 turn 合并逻辑；只修 `runKind` 分类。
- 不重构无关的会话列表、工作区 tab 或样式。
- 不提交、不推送，除非用户明确要求。

## 9. 实施记录（2026-11-29）

### 已完成

- 前端 `projectChatWithTimelineSource` 按 `sessionId` 自动派生 `isolatedSession`，子会话重投影不再丢子项。
- `countRenderableSessionTrace` 递归统计 `task.children`，父卡壳不能掩盖子轨迹丢失。
- `useSessionTimeline` 对本端 RUNNING run 延迟 replay，终态后补一次；`RUN_PENDING` 走有界重试，不弹全局错误。
- `runKind` 通过 `ai_agent_dialogue_run.trigger_source` 落库，summary/replay VO 与前端 `toRunSummary` 全链路保留。
- 父 Agent 工具回放从 observation JSON 投影 `childSessionId/childRequestId`，Agent 列表不再依赖瞬时帧。
- 终态补回放统一由 `planTerminalReplay` 决策，并补齐「回放在途 → 登记待补」的消费方：
  单 run 回放（`loadRun`）与页面级批量回放（`loadPageRuns`）在同一 run 加载结束后都会强制再拉一次，
  避免终态到达时拿到的是半截轨迹并被固定成永久快照。
- 已应用迁移：
  - `20261126_background_task_child_request_id.sql`
  - `20261129_dialogue_run_trigger_source.sql`

### 验证结果

- `pnpm test`：236 个测试文件、2114 条测试全部通过。
- `pnpm exec tsc -b`：通过。
- 前端定向 eslint：通过。
- `mvn -pl Cute-agent-domain -am compile -DskipTests`：通过。
- `mvn -pl Cute-agent-trigger -am compile -DskipTests`：通过。
- `mvn -pl Cute-agent-app -am compile -DskipTests`：通过。
- 后端定向测试通过：
  - `AbstractToolInvocationProjectorMissingLinkTest`
  - `ConversationRunReplayVoMapperTest`
  - `AgentExecutionRecorderCreateRunTest` / `ExecutionLedgerRunSupportTest` / `ExecutionLedgerConstantsTest` / `DialogueRunBehaviorTest`

### 未完成 / 已知阻塞

- `Cute-agent-app` 的测试编译被工作区既有的 `ExecutionLedgerFixtureFactory` / `ResponsesHitlResumeIntegrationTest` 接口实现缺口阻塞（`queryLatestBySessionIds`、`queryOrphanedRunningLlmInvocations`），与本次改动无关，未擅自修复。
- 本地 8100/3000 端口当前未监听，未做浏览器现场点击复测；需启动前后端后按第 5 节验收。
