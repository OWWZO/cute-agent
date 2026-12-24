---
title: 对齐 ZCode 的会话数据层重构计划（Connection / Snapshot / Row / Command）
type: plan
status: active
owner: wwz
created: 2026-12-09
last_reviewed: 2026-12-09
scope: ui + case + domain + trigger + infrastructure + docs
---

# 对齐 ZCode 的会话数据层重构计划

> 2026-12-22 核查确认已完成/已被后续重构覆盖（文档状态未回填），归档。

## 0. 一句话

这次不是重写视觉，也不是再给页面打补丁；目标是把会话事实、顺序、身份、连接和运行状态
收进一个服务端权威的“会话数据层”，让前端从“二次投影器”退化成“纯渲染器”。

视觉语言、叶子组件、苹果风样式全部保持不变；变化只发生在数据来源、状态归属和连接生命周期。

> **实施状态**：本文件是目标设计，不是进度表。Phase 0–7 的已完成/未完成/已裁剪项见
> `docs/plans/active/2026-12-09-conversation-architecture-status.md`。

## 1. 为什么要做

### 1.1 用户实际遇到的症状

- 新会话第一条消息偶发“当前会话不存在 / requestId 对应的 run 不存在”。
- 执行轨迹重复出现两份，或者中间助手回复跳到最底部、互相替换。
- 刷新后顺序变化、正文变短、终答消失或重复。
- 已完成的工具卡仍然有扫光，轮次结束后“工作中”计时还在走。
- 子 Agent 从左侧树能看，从父会话派发卡点进去却“历史身份缺失”或轨迹为空。
- 子 Agent 写完文件，左侧文件列表要等转发或刷新才出现；第一次点预览提示“不在会话产物中”。
- 打开两个 Agent 面板后，工作区 SSE 撞上浏览器同源 6 连接上限，页面一直加载。
- 工具调用卡片只显示 `tool` 和一段原始 JSON，看不出实际调用的是 `WebSearch`、`WebFetch` 还是别的工具。
- 用户点击暂停后，页面显示“任务已执行完成，但未能生成面向用户的最终说明”，而不是“已停止，可继续发送”。

这些不是彼此独立的 bug，而是同一个结构问题的不同表现。

### 1.2 根因分类

| 类别 | 当前做法 | 证据 | 直接后果 |
|---|---|---|---|
| 连接分裂 | 一个会话同时开 rows / run timeline / legacy session 三条 SSE；每个组件各自建连 | `ui/src/components/ChatView/index.tsx:655`、`:667`、`:954`；`ui/src/conversation/data/useConversationProjection.ts:194`；`ui/src/hooks/useRunTimeline.ts:227` | 6 连接上限、重复重连、空闲重连、连接级竞态 |
| 实时/回放两套构造 | 实时一帧一 map；冷回放整轮累计后再 map | `ConversationLiveProjector.java:121`；`SessionProjectionService.java:304` | 同一轮实时和刷新后字段、顺序、卡片不一致 |
| 半行覆盖 | 服务端和前端都把 payload 整块替换 | `SessionProjection.java:307`；`ui/src/conversation/data/conversationProjectionStore.ts:129` | 后到的 result/status 帧冲掉先到的 input、previewUrl、childSessionId |
| 排序不稳定 | 实时用到达顺序，回放用 run + item 位置 | `ConversationLiveProjector.java:140`；`ConversationRowMapper.java:194` | 迟到工具结果跑到最底下，刷新后又跳回原位 |
| 身份靠约定 | 续跑靠 `resume_` 前缀；rowId 缺失时退化成 `unknown` | `SessionProjectionService.java:55`；`TimelineItemProjection.java:623` | 轮次合并错误、不同实体撞成同一行 |
| 快照不完整 | snapshot 只有 rows，没有 control/queue/pending/subagents/plan | `ConversationSnapshot.java:18` | 刷新后 HITL 丢失、排队丢失、状态靠旧链路恢复 |
| 前端二次裁决 | 状态、时长、分组、终答、身份都在前端再算一遍 | `buildTurnRenderUnits.ts:57`、`:39`；`TurnWorkStatus.tsx:25`；`ConversationTurnView.tsx:351` | 一行状态迟到，整轮永远“工作中”、扫光不消失 |
| 命令无 ACK | 主聊天提交没有 commandId；乐观消息靠文本比对收口 | `ui/src/components/ChatView/index.tsx:1885` | 重复发送、重试不确定、同一句提示词误判 |
| 文件不是独立事实 | 文件靠会话产物 + 事件转发 + 250ms 对账 | `WorkspaceFileEventPrinter.java:15`；`ui/src/pages/Home/useSessionWorkspaceFiles.ts:90` | 实时性差、第一次预览失败、刷新后文件列表缺项 |
| 旧链路仍在主路径 | `chat.tasks` / `multiAgent.tasks` 仍有大量引用 | `chat.tasks` 47 处、`multiAgent.tasks` 48 处 | 每修一处都要证明四条路径都没坏 |
| 工具行不自包含 | 展示行从事件信封里“找”`toolName`，找不到就静默降级成 `tool` | `ConversationRowMapper.java:293`；`TimelineItemProjection.java:172`；`conversationToolTask.ts:45` | 工具卡只剩 `tool` + 原始参数，实时和刷新后都可能出现 |
| 停止不是独立终态 | 取消后被 `CloseTurnNode` 当成正常完成收口，终答解析返回兜底文案 | `RunReactLoopNode.java:69`；`ReactFinalAnswerResolver.java:26`；`ReactTurnCloseSupport.java:90` | 暂停显示“任务已执行完成但未能生成最终说明”，run 仍是 `SUCCESS` |

### 1.3 为什么“统一渲染”还是会分叉

现在统一的是叶子组件，不是宿主：

- 正文、工具卡、Markdown、文件卡确实共用 `Dialogue/` 和 `conversation/render/`。
- 但“这一轮有哪些行、行是什么身份、从哪个会话取、当前是不是运行中”仍由每个入口自己决定。
- 主会话、左侧树、右侧 Agent tab 各自维护一套“从旧结构反推事实”的逻辑。

所以问题的正确修法不是继续把渲染器抽得更公用的，而是让所有入口只决定 `sessionId`，
不再决定“怎么组装会话”。

### 1.4 本轮新增证据（2026-12-09）

#### 证据 A：工具名在后端账本里是对的，丢在展示行

本机库核对同一个历史 run（`requestId=1796779090061-8283`，`run_id=3236`）：

- `ai_agent_tool_invocation` 中 `30450`、`30451`、`30452` 三条记录都是：
  - `tool_name = WebSearch`
  - `status = 1`
  - `input_json = {"query":"..."}`
- `ai_agent_timeline_item` 中对应三项是：
  - `item_id = tool:call_b660...` 等，`kind = TOOL_CALL`，`status = COMPLETED`
  - `source_type = TOOL`，`tool_invocation_id = 30450/30451/30452`

结论：执行事实和工具名都没有丢，丢失发生在“账本 → 展示行 → 前端适配”这一段。

代码路径：

- `TimelineItemProjection.normalizeUiEvent` 只规范化身份、状态、delta 等字段，
  `toolName`、`toolParam`、`input` 不是 canonical 字段，完全依赖原始事件信封是否带。
- `ConversationRowMapper.payloadOf` 只从 `eventData / resultMap / nested / toolResult`
  这些候选视图里读 `toolName`，没有按 `toolInvocationId` 回查账本 `ToolInvocationView`。
- `ConversationRowMapper.hasToolIdentity` 只要求有 `toolName`、`toolCallId`、`output` 三者之一，
  所以“只有 toolCallId 和 input、没有 toolName”的行不会被丢弃。
- 前端 `conversationToolTask.ts:45` 在 `payload.toolName` 为空时直接回落成 `"tool"`，
  于是渲染出一排 `tool {"query":"..."}`。

ZCode 对照：

- `D:/zcode/zcode/ZCode-main/packages/shared/src/zcode-protocol-v4/rows.ts:191`
  的 `toolCallRowSchema` 中 `toolName` 是必填字段，另有 `inputText`、`input`、`output`、`display`、`error`。
- `D:/zcode/zcode/ZCode-main/packages/ui/src/v4/toolCallRowAdapter.ts:10`
  的工具行是自包含的，前端只做状态映射和旧组件适配，不从外部猜工具名。
- ZCode 不存在“工具名缺失就显示 tool”的静默兜底。

#### 证据 B：暂停被错误收口成成功

同一个 run：

- `ai_agent_dialogue_run.status = 1`（`STATUS_SUCCESS`）
- `final_summary_text` 正是
  `ReactFinalAnswerResolver.MISSING_USER_FACING_ANSWER`
  （“任务已执行完成，但未能生成面向用户的最终说明……”）
- `ai_agent_timeline_item` 中：
  - `llm:22873` 已是 `CANCELLED`
  - 但 `run:1796779090061-8283:final` 仍是 `COMPLETED`

代码路径：

- `ReactFinalAnswerResolver.resolve(...)` 找不到本轮无 `tool_calls` 的 assistant 文本时，
  直接返回“任务已执行完成”的兜底文案。
- `RunReactLoopNode` 在 `executor.run()` 返回后没有先判断
  `agentContext.isRunCancelled()`，仍然继续 `resolve` 并进入 `CloseTurnNode`。
- `ReactTurnCloseSupport.closeSuccessfulTurn(...)` 无条件写
  `STATUS_SUCCESS`，不检查 run 是否已被用户停止或已进入其他终态。
- `AgentRunStopApplicationService.stop(...)` 本来会写 `STATUS_STOPPED`，
  但停止与成功收口没有先后互斥，后到的成功收口会覆盖停止事实。

ZCode 对照：

- `rows.ts:77` 的 turn state 明确包含 `completedInterrupted`。
- `rows.ts:162` 的 `assistantText.state` 明确包含 `interrupted`。
- `rows.ts:198` 的 `toolCall.status` 包含 `cancelled`。
- ZCode 不会在用户停止后伪造一条“任务已完成”的终答。

## 2. ZCode 参考基线

这里参考的是 ZCode 的**约束**，不是逐行照抄它的代码。

| 约束 | ZCode 证据 | 本项目要移植成什么 |
|---|---|---|
| 一个会话一个数据通道 | `D:/zcode/zcode/ZCode-main/packages/ui/src/v4/sessionDataLayer.ts:1` 按 `topic` 引用计数，同 session 多 pane 共享 store 和订阅 | 新增 per-session connection manager；组件只 acquire/release，不直接开 SSE |
| 快照整体替换，增量只接连续 seq | `D:/zcode/zcode/ZCode-main/packages/ui/src/v4/conversationProjectionStore.ts:4` | 保留现有 rows store 规则，删除额外 merge/补偿分支 |
| 快照包含完整会话状态 | `D:/zcode/zcode/ZCode-main/packages/shared/src/zcode-protocol-v4/snapshot.ts:469` 含 control、queue、pendingInteractions、subagents、plan | `ConversationSnapshot` 增加 `state`，刷新一次恢复 HITL/队列/子 Agent/计划 |
| 行自包含，结构变化发整行，文本增长才 append | `D:/zcode/zcode/ZCode-main/packages/shared/src/zcode-protocol-v4/rows.ts:1` | 实时行必须与冷回放行同构；禁止半行 upsert |
| 身份和顺序由服务端事实决定 | `rows.ts:9` 的 `rowId/entityId/productTurnId`；`rows.ts:71` 明确“UI 不得反推” | `turnId` 落库；`orderKey` 来自事件序号；消灭 `unknown` 兜底 |
| 命令有 commandId + ACK | `D:/zcode/zcode/ZCode-main/packages/ui/src/v4/transport.ts:58`、`:60` | 主聊天提交增加 commandId；客户端 pending registry 按 commandId 收口 |
| UI 零语义推断 | `D:/zcode/zcode/ZCode-main/packages/ui/src/v4/conversationTurnRenderUnits.ts:126`、`:139` | 状态、时长、折叠边界、终答全部读服务端字段 |
| 单连接多 topic，不为每个 run 建连接 | `D:/zcode/zcode/ZCode-main/packages/ui/src/v4/transport.ts:50` | 正常 UI 不再订阅 run timeline；run 级流只保留给调试/深链 |

## 3. 目标架构

### 3.1 目标数据流

```
Execution Ledger（唯一业务事实）
        │
        ├── 冷投影：按 turn/run 重建完整行
        └── 热投影：事件到达时就地产出完整行
                    │
                    ▼
ConversationSessionSnapshot
  ├── state：control / queue / pendingInteractions / subagents / plan / backgroundWorks
  └── rows：turnHeader / userInput / assistantText / reasoning / toolCall / artifact / plan / hitl / subagent
                    │
                    ▼ 一条 SSE：hello → snapshot → delta*
SessionDataLayer（前端，per session）
  ├── 一个 store
  ├── 一个连接
  └── 多个 pane 共享
                    │
                    ▼
ConversationTimeline（只按 kind/lane 装配，不猜事实）
```

### 3.2 目标连接模型

- 正常会话只保留一个 SSE：`/api/agent/conversation/sessions/{sessionId}/stream`。
- 该流负责 rows、状态、队列、HITL、子 Agent、计划和文件变更摘要。
- `run timeline` 流保留为调试/深链能力，正常主界面和 Agent 面板不再订阅。
- 旧 `/api/agent/session/{sessionId}/stream` 只服务集群模式和迁移期，最终退役。
- 前端新增 `SessionConnectionManager`：`acquire(sessionId)` 返回 lease，`release()` 幂等；
  最后一个引用释放后进入 keep-warm（建议 30 秒），不是立即断连。

### 3.3 目标状态归属

| 状态 | 唯一来源 | 前端职责 |
|---|---|---|
| 轮次是否运行 | `turnHeader.state` + `sessionControl.phase` | 只显示 |
| 已工作时长 | `turnHeader.activeMs` 或 `endedAt - startedAt` | 只格式化 |
| 工具卡是否完成 | `row.status` + `workSegments` | 只按状态画 |
| 终答 | `assistantText.phase=final` 且位于轮末 | 只放到结论区 |
| 待确认 | `state.pendingInteractions` | 只渲染 dock |
| 子 Agent 身份 | `subagent` row 的 `childSessionId/childRequestId` | 只打开对应 session |
| 文件 | workspace file tree + `turnHeader.fileChanges` | 只渲染和预览 |
| 命令是否成功 | `commandId + ACK` | 只按 ACK 收口乐观层 |

### 3.4 兼容策略

- 新协议先用 feature flag 灰度，默认只对普通会话开启。
- 集群模式、dataAgent、旧历史数据保留只读适配，但不得再产生第二套事实。
- 旧 rows 数据缺 `turnId` 时，迁移期允许按 `resume_` 前缀兜底；新写入必须带结构化 `turnId`。
- 旧工具行缺结构化身份时，回放投影允许读 observation JSON；但新帧必须写结构化列。

## 4. 关键设计决定

| 编号 | 决定 | 理由 | 代价 |
|---|---|---|---|
| D1 | 一个 session 一个连接，按 pane 引用计数共享 | 直接消灭 6 连接上限和 per-component 重连竞态 | 需要新增连接 manager，改造所有 rows hook |
| D2 | snapshot 增加完整 `state` | 刷新一次恢复 HITL/队列/子 Agent/计划 | snapshot 变大，需要分页/压缩 |
| D3 | 实时行必须与冷回放行同构 | 消除“实时一套、刷新一套” | 实时投影需要维护累计 item，成本上升 |
| D4 | `rowId` 只由持久化事实决定，禁止 `unknown` 兜底 | 防止不同实体撞行、重复行 | 需要补事件身份字段和旧数据迁移 |
| D5 | `orderKey` 来自事件序号，不来自到达顺序 | 消除迟到帧跳位 | 需要统一 live/cold 的序号来源 |
| D6 | 主聊天提交带 commandId，服务端返回 ACK | 消除重复发送和文本比对 | 需要改 ingress 协议和客户端 pending registry |
| D7 | 状态、时长、折叠边界由服务端下发 | 消除计时不停、扫光不消失 | 需要 turnHeader/workSegments 投影 |
| D8 | 文件树独立于会话 | 子 Agent/后台 Agent 写文件都能实时出现 | 需要新增 workspace 文件事实和读取面 |
| D9 | 工具行必须自包含 `toolName / toolCallId / input / output / status`，缺身份 fail-closed | 消除“工具名靠事件信封碰运气”和 `tool` 空壳 | 实时投影要按 `toolInvocationId` 回查账本；旧数据需要一次性补投影 |
| D10 | 停止、成功、失败、不完整是四种不同终态，停止优先且不可被成功覆盖 | 消除暂停后伪造“任务已完成”终答 | 收口路径必须先判取消；终答解析不能复用成功兜底 |

## 5. 分阶段实施

### Phase 0：基线与护栏

**目标**

先把“现在到底有几条连接、实时和回放差多少”变成可观测数据，避免重构时凭感觉。

**改动**

- 前端增加只读诊断：当前 session 的 rows 连接数、最近一次 snapshot 的 `seq/rows` 数、
  重连次数。
- 后端在 rows snapshot 日志中输出 `sessionId / logEpoch / seq / rowCount / elapsedMs`。
- 新增测试工具：对同一个 run 分别取实时快照和冷回放快照，按 `rowId` 做 diff。
- 固化本计划的验收指标到 `docs/architecture/conversation-transport-contract.md`（Phase 1 创建）。

**验收**

- 打开一个会话 + 两个 Agent 面板，可以明确看到 rows 连接数从 3 降为 1。
- 同一 run 的 live/cold diff 能输出缺失字段、顺序差异和重复 rowId。

**回滚**

- 只新增诊断，不影响业务路径。

### Phase 1：连接收口（P0）

**目标**

先解决“开几个面板就撞 6 连接上限”和“每个组件各自重连”。

**改动**

- 新增 `ui/src/conversation/data/sessionConnection.ts`：
  - `acquireSessionConnection(sessionId)`：返回 `{ store, release }`。
  - 首个引用建立 SSE；后续引用共享同一 controller 和 store。
  - 最后一个引用释放后进入 keep-warm，超时才 abort。
  - 连接状态、重连次数、错误统一写回 store，不在 hook 内各自维护。
- 改造 `useConversationProjection`：删除组件内直接 `querySSE`，改为 acquire/release。
- 改造 `SessionPane`、`AgentDetailPanel`、`SessionTimelinePreview`：只传 `sessionId`，
  不再各自创建连接。
- 主会话 rows 模式开启时，不再同时订阅 run timeline；`mainSessionTimeline` 只保留给
  集群模式或显式调试入口。

**验收**

- 同一 session 打开 3 个 Agent tab，只产生 1 条 rows SSE。
- 关闭其中 2 个 tab，连接不闪断；全部关闭后 30 秒才释放。
- 打开多个会话时，每个 session 最多 1 条 rows SSE。
- 浏览器 Network 面板不再出现同源 6 连接 pending。

**回滚**

- feature flag `SHARED_SESSION_CONNECTION` 关闭后回退到每 hook 一条连接。

**依赖**

- 无。先做这一阶段收益最大。

### Phase 2：完整快照（P0）

**目标**

刷新、重连、切换入口时，一次拿到完整会话状态，不再靠旧链路补 HITL/队列/子 Agent。

**后端改动**

- `ConversationSnapshot` 增加：

```text
state: {
  control: { phase, canStop, stopState, lastError },
  queue: { items, autoDrain, pauseReason },
  pendingInteractions: [...],
  subagents: { childSessionIds, running, endedTotal },
  plan: { items, updatedAt },
  backgroundWorks: [...]
}
```

- `SessionProjection` 持有 `state`，`snapshot()` 一并返回。
- `ConversationLiveProjector` 在消费帧时更新 `state`；无变化不推送。
- 新增 delta 操作 `updateState`（字段级整体替换，遵循 ZCode 的 A 区语义），
  不允许前端深合并。
- `turnHeader.payload` 增加 `state / startedAt / endedAt / activeMs / workSegments`。

**前端改动**

- `ui/src/conversation/protocol/rows.ts` 增加 `ConversationSessionState` 类型和校验。
- `conversationProjectionStore` 保存 `state`，`updateState` 整体替换。
- HITL dock、停止按钮、排队提示、子 Agent 名册优先读 `state`。
- 普通会话删除 `applySessionHitlPending` 等旧恢复合并；旧恢复只服务集群模式。
- `SessionPane` 空态区分：真正不存在、正在建立、历史无轨迹、服务端错误。

**验收**

- 运行中刷新，HITL 卡片仍在，回答后工具和源 run 一起收口。
- 排队消息刷新后仍在队列，不重复发送。
- 子 Agent 名册刷新后仍完整，不需要主会话扫卡。
- 新会话首条消息不再出现“当前会话不存在”误判。

**回滚**

- snapshot `state` 缺失时前端按空态处理，不阻塞旧数据；feature flag 可关闭。

**依赖**

- Phase 1 的连接 manager，避免 state 和 rows 分属两条流。

### Phase 3：行事实与顺序（P0）

**目标**

让实时行和冷回放行在字段、身份、顺序上完全一致。

**3.1 持久化 turnId**

- `ai_agent_dialogue_run` 增加 `turn_id`（nullable）。
- 新 run 创建时写入：普通 run 用自己的 requestId；续跑 run 复用触发轮 turnId。
- `DialogueRunView` 增加 `turnId`；`SessionProjectionService` 和
  `ConversationLiveProjector` 优先读结构化 `turnId`，`resume_` 前缀只作旧数据兜底。
- 迁移脚本回填历史数据；无法回填的旧 run 保持现有前缀规则。

**3.2 确定性 rowId**

- `TimelineItemProjection.resolveItemId`：
  - 已知 kind 不允许落到 `hitl:unknown / subagent:unknown / artifact:unknown`；
  - 业务 id 缺失时用 `runId + eventSeq` 生成稳定兜底；
  - 同一逻辑行在 live/cold 必须得到同一个 rowId。
- 新增测试：同一 run 的 live 帧序列和 cold replay 逐行比较 `rowId`。

**3.3 orderKey 来自事件序号**

- 冷回放：`orderKey = runOrderBase + eventSeq`。
- 实时：同一 run 也用 `runOrderBase + eventSeq`，不再用 `reserveOrderKey()` 的到达顺序。
- 合成行（turnHeader/userInput）固定为 `runOrderBase - 2 / - 1`。
- 子 Agent 帧按自己的 runOrderBase 计算，不污染父 run。

**3.4 实时行必须完整**

- `ConversationLiveProjector` 维护 `rowId -> 最近一次完整 TimelineItemView`，
  每帧先合并到累计 item，再映射成完整 row。
- `SessionProjection.upsert` 只接受完整行；payload 不再“有内容就整块替换”。
- 前端 `mergeRow` 保留现有终态锁，但 payload 只做安全兜底，不承担主合并职责。

**3.5 类型化 payload**

- 先为 10 种 kind 写 TS 校验 schema 和 Java builder 约束；
- 未知 kind 仍降级为 `systemNotice`，未知字段忽略；
- 关键字段缺失时 fail-closed 成 notice，不静默渲染半张卡。

**3.6 工具行完整性**

- `ai_agent_tool_invocation` 已经是工具事实源，展示行必须按 `toolInvocationId`
  （或 `toolCallId + runId`）回查它，不能只读事件信封。
- `TimelineItemProjection` 把以下字段纳入 canonical 规范化结果：
  `toolName`、`toolCallId`、`toolInvocationId`、`input`、`output`、`status`、`error`。
- `ConversationRowMapper` 在实时和冷回放两条路径都从 `ToolInvocationView` 补齐：
  事件里有就以事件为准，事件里没有就用账本事实补，二者冲突时以账本为准。
- `ConversationRowMapper.hasToolIdentity` 收紧：`TOOL_CALL` 行至少要有
  `toolName` 或可解析的 `toolInvocationId`；只有 `toolCallId` 不再算完整行。
- 前端 `conversationToolTask` 删除 `"tool"` 静默兜底：
  - 有 `toolName`：正常渲染原有工具卡；
  - 没有 `toolName` 但有 `toolInvocationId`：等待下一帧完整行；
  - 仍然没有：fail-closed 成 `systemNotice`，不渲染 `tool` 空壳。

**3.7 停止与不完整终态**

- `RunReactLoopNode` 在 `executor.run()` 返回后先判断：
  - `agentContext.isRunCancelled()` → 走停止收口，不进入 `ReactFinalAnswerResolver`；
  - 未取消 → 再解析终答并进入正常 Close。
- 新增 `closeStoppedTurn(...)`：写 `STATUS_STOPPED`、`errorCode=USER_STOP`、
  终答固定为“已停止，可继续发送”，不写“任务已执行完成”。
- `ReactFinalAnswerResolver` 增加终态入参或调用前门禁：
  - stopped / cancelled 场景不得返回 `MISSING_USER_FACING_ANSWER`；
  - 只有真正成功但确实没有正文时，才允许返回“未生成最终说明”，并标记 `incomplete`。
- `ReactTurnCloseSupport.closeSuccessfulTurn` 写成功前必须检查 run 当前状态：
  - 已是 `STOPPED` / `FAILED` / `TIMEOUT` 时直接返回，不覆盖；
  - 停止与成功并发时停止优先。
- rows 协议增加 `runOutcome`：
  `running`、`waiting_input`、`success`、`stopped`、`failed`、`incomplete`。
  单独的 `resultKind` / `stopReason` 不再增加；展示结论统一由 `runOutcome` 表达。
- 前端终答区只在 `runOutcome=success` 且存在明确终答行时渲染结论；
  stopped/interrupted 只显示停止态，不渲染 fallback 终答。

**验收**

- 同一 run 的 live snapshot 和 cold snapshot 按 rowId 排序后 diff 为空。
- 迟到的 tool_result 不再跑到最底部，刷新前后顺序一致。
- 工具卡在实时、刷新、重新打开三种情况下字段完整度一致。
- 不再出现 `unknown` 行导致的两张卡互相覆盖。
- `WebSearch` / `WebFetch` 等工具卡不再显示为 `tool`，实时和刷新后工具名一致。
- 工具执行中暂停显示“已停止，可继续发送”，不显示“任务已执行完成”。

**回滚**

- `orderKey` 和累计 item 可分别用 feature flag 关闭；rowId 兜底保留旧分支。

### Phase 4：命令 ACK 与乐观层（P1）

> **状态（2026-12-09）**：已完成。`ai_agent_dialogue_run.client_command_id` 与唯一键已落库；
> 同一 commandId 重复提交返回原 requestId；`GET /api/agent/commands` 支持运行中与落库后
> 对账；前端 `pendingCommandRegistry` 已接入，真实接口验证同一 commandId 只产生一个 run。

**目标**

发送一次就是一次；ACK 丢失也能对账，不靠文本猜。

**后端改动**

- `GptQueryRequestVO` 增加 `clientMessageId` / `commandId`。
- `AgentIngressCommand` 增加 `commandId`，主聊天路径也传 `idempotencyKey`。
- 响应回显 `commandId / accepted / duplicate / requestId`。
- 新增 `GET /api/agent/commands?sessionId=...&commandIds=...` 对账入口。
- 同一 commandId 重复提交返回同一 accepted，不产生第二轮 run。

**前端改动**

- 新增 `ui/src/conversation/data/pendingCommandRegistry.ts`：
  - 上行前持久化 `{ commandId, sessionId, payload, issuedAt }`；
  - ACK 成功、snapshot 出现 `sourceCommandId`、或服务端明确拒绝后收口；
  - 重连后调用 commands 对账，不自动重放。
- 乐观 userInput 行带 `sourceCommandId`；删除按 `lastText === query` 的文本去重。
- 提交按钮在 ACK 前禁用重复提交，但允许用户看到“已发送，确认中”。

**验收**

- 双击发送只产生一轮 run。
- 同一句提示词连续两轮，不会因为文本相同被误删或误合并。
- ACK 丢失后刷新，pending registry 能对账到已接受或已丢弃，不重复执行。

**回滚**

- 旧提交路径保留；commandId 为空时走现有逻辑。

### Phase 5：文件与 workspace 事实（P1）

> **状态（2026-12-09）**：核心已完成，部分跳过。已新增
> `GET /api/agent/workspace/files/tree`、`GET /api/agent/workspace/files/stat`、
> `GET /api/agent/workspace/{sessionId}/content`；文件树直接读根 workspace，
> 子会话沿血缘共享父根；前端左侧列表改为读 workspace 树，预览走无 token 的内容 URL。
> `turnHeader.fileChanges` 因账本没有可靠的本轮文件变更事实，本轮明确跳过；
> 独立 `fileTreeStore.ts` 未建，缓存仍由 `useSessionWorkspaceFiles` 持有。

**目标**

所有 Agent 写的文件实时进同一个 workspace 文件视图，预览和列表指向同一份文件事实。

**后端改动**

- 新增 workspace 文件树读取面（按 workspace 而不是按 session）：
  - `GET /api/agent/workspace/files/tree`
  - `GET /api/agent/workspace/files/stat?path=...`
- `turnHeader.fileChanges` 写入本轮新增/修改/删除摘要。
- 文件事件只作为“让前端重新读取 tree/stat 的失效信号”，不作为文件真相。
- 子 Agent 文件事件仍可发布到根会话，但只用于低延迟提示；最终以 workspace tree 为准。

**前端改动**

- 新增 `ui/src/workspace/fileTreeStore.ts`：按 workspace 缓存文件树。
- 左侧文件列表读 fileTreeStore；工具卡文件预览读同一个 file id/path。
- 删除 `useSessionWorkspaceFiles` 里“250ms 后强制对账”的猜测式补偿，
  改成事件触发 + 可见时刷新。
- 文件预览失败时区分：文件不存在、权限不足、尚未落盘、读取中。

**验收**

- 主 Agent、子 Agent、后台 Agent 写文件后，左侧列表在一个事件周期内出现。
- 刚写完第一次点击就能预览，不依赖“回退再点一次”。
- 刷新后文件列表和预览仍指向同一文件。

**回滚**

- 旧 session files 接口保留只读兼容；feature flag 控制新文件树。

### Phase 6：渲染零推断（P1）

**目标**

前端不再决定“这轮是不是结束、终答是谁、工具组是否运行、工作了多久”。

**6.1 现有推断收口**

- `buildTurnRenderUnits`：
  - `status` 直接读 `turnHeader.state`；
  - `durationMs` 读 `activeMs`，运行中才用 `now`；
  - 删除“任意 body row 非终态就算 RUNNING”的 `resolveStatus`；
  - 删除基于行 `createdAt` 的时长估算。
- `TurnWorkStatus`：结束态不再 `setInterval`；运行态才每秒更新。
- `ConversationTurnView`：工具组是否运行读服务端 `workSegments` / row 状态；
  不再用 `block.rows.some(status === RUNNING)` 推断。
- `conversationToolTask`：`isFinal` 读 row 终态，不从 `status !== RUNNING` 反推。
- Agent 名册、HITL dock、文件任务、计划全部读 rows/state，不再回 `chat.tasks` /
  `multiAgent.tasks` 重建。

**6.2 工具卡身份**

- `conversationToolTask` 只消费行 payload，不再补猜工具名；
  工具名、参数、结果、错误、状态全部由服务端行提供。
- 工具卡标题直接显示 `toolName`；专用卡（`deep_search`、`browser` 等）
  仍走原专用组件，但外层身份字段与普通工具卡一致。
- 工具行缺 `toolName` 时不渲染空壳，改渲染一行系统提示
  “工具身份缺失（toolCallId=...）”，方便定位而不是伪装成名为 `tool` 的工具。

**6.3 停止与不完整终态**

- stopped / interrupted 的轮次：
  - `TurnWorkStatus` 立即停止计时；
  - 工具组不再有扫光；
  - 不渲染 `MISSING_USER_FACING_ANSWER` 这类成功兜底文案；
  - 只显示“已停止，可继续发送”。
- `incomplete` 的轮次（确实执行完但没有终答）：
  - 明确显示“本轮未生成最终说明”；
  - 保留过程工具结果；
  - 不进入成功结论区。
- 前端不得根据 `status !== RUNNING` 或“最后一条 assistant 文本”自行决定停止/完成，
  只读服务端 `runOutcome` / `resultKind`。

**验收**

- 轮次结束后计时立刻停止，历史轮次不会继续增长。
- 已完成的工具组不再出现扫光。
- 中间回复始终在原位，终答只在轮末出现一次。
- 工具卡显示真实工具名，不出现 `tool` 空壳。
- 暂停后显示停止态，不出现“任务已执行完成”。
- 视觉与当前苹果风完全一致，只改数据来源。

**回滚**

- feature flag 回退到旧 `resolveStatus` / 旧时长；叶子组件不变。

### Phase 7：旧链退役（P2）

**目标**

普通会话只保留一条事实链，删掉并行的旧派生层。

**改动**

- 删除普通会话的 `combineData` / `handleTaskData` 展示路径；
- 删除 `buildMainSessionChatList` / `projectChatWithTimelineSource` 的普通模式分支；
- `chat.tasks` / `multiAgent.tasks` 只保留集群模式和旧历史只读适配；
- 删除按 `toolCallId` 扫主会话补 Agent 身份的逻辑；
- 删除 follow_idle / follow_pending 的客户端猜测式重连，统一由 session snapshot 恢复；
- 更新 `docs/architecture/frontend-architecture.md`、
  `docs/architecture/timeline-render-contract.md`、
  `docs/architecture/turn-grouping-and-navigation-contract.md`。

**验收**

- 普通会话只有一条数据链、一个连接、一个 store。
- 集群模式仍可用，但明确标注为旧展示适配。
- 删除后全量 vitest、tsc、Maven 相关测试通过。

**回滚**

- 以 git revert 为单位回滚；不做运行时双链并存。

## 6. 文件级改动地图

### 6.1 后端

| 文件 | 改动 |
|---|---|
| `Cute-agent-domain/.../conversation/ConversationRow.java` | payload 类型化、rowId 约束、turnId 必填策略 |
| `Cute-agent-domain/.../ledger/timeline/TimelineItemProjection.java` | 确定性 rowId、eventSeq 排序、live/cold 同构、工具身份 canonical 化 |
| `Cute-agent-case/.../conversation/ConversationLiveProjector.java` | 累计 item、完整行、state 更新、turnId |
| `Cute-agent-case/.../conversation/SessionProjection.java` | state、完整行 upsert、终态锁 |
| `Cute-agent-case/.../conversation/SessionProjectionService.java` | snapshot state、turnId、冷回放 orderKey |
| `Cute-agent-case/.../conversation/ConversationRowMapper.java` | turnHeader state/activeMs/workSegments、文件摘要、按账本补齐工具身份 |
| `Cute-agent-case/.../conversation/ConversationSnapshot.java` | 增加 `state` |
| `Cute-agent-case/.../conversation/ConversationDelta.java` | 增加 `updateState` |
| `Cute-agent-case/.../run/AgentRunStopApplicationService.java` | 停止终态优先、与成功收口互斥 |
| `Cute-agent-case/.../stream/AgentSessionPrinter.java` | `tool_call` / `tool_result` 统一携带 `toolName/toolParam` |
| `Cute-agent-domain/.../runtime/handler/BaseAgentStreamEventHandler.java` | `tool_result` 保留工具身份，不只带 result |
| `Cute-agent-domain/.../runtime/agent/ReactFinalAnswerResolver.java` | stopped/cancelled 不返回“任务已完成”兜底 |
| `Cute-agent-domain/.../service/execute/support/ReactTurnCloseSupport.java` | 成功收口前检查取消/既有终态，停止优先 |
| `Cute-agent-domain/.../service/execute/react/step/RunReactLoopNode.java` | 取消后走停止收口，不进入终答解析 |
| `Cute-agent-domain/.../service/execute/planexecute/step/RunReactLoopNode.java` | 同上（PlanSolve 链路） |
| `Cute-agent-domain/.../ledger/entity/DialogueRun.java` | `finishSuccess` / `finishStopped` 终态互斥 |
| `Cute-agent-app/.../db/schema.sql` + migration | `dialogue_run.turn_id`、必要时补事件序号索引 |
| `Cute-agent-trigger/.../AgentConversationProjectionController.java` | snapshot state、命令 ACK 对账入口 |
| `Cute-agent-trigger/.../AiAgentController.java` | commandId / idempotencyKey |

### 6.2 前端

| 文件 | 改动 |
|---|---|
| `ui/src/conversation/data/sessionConnection.ts` | 新增 per-session 连接 manager |
| `ui/src/conversation/data/useConversationProjection.ts` | 改为 acquire/release |
| `ui/src/conversation/data/conversationProjectionStore.ts` | state、完整行、payload 安全兜底 |
| `ui/src/conversation/protocol/rows.ts` | session state、payload schema、严格校验 |
| `ui/src/conversation/render/buildTurnRenderUnits.ts` | 状态/时长读服务端 |
| `ui/src/conversation/render/ConversationTurnView.tsx` | 工具组状态读 workSegments/row、stopped/incomplete 终态 |
| `ui/src/conversation/render/conversationToolTask.ts` | 删除 `"tool"` 静默兜底，缺身份 fail-closed |
| `ui/src/components/Dialogue/TurnWorkStatus.tsx` | 只有运行中才计时 |
| `ui/src/components/ChatView/index.tsx` | 主会话只走 rows；删除文本去重和旧派生 |
| `ui/src/components/ChatView/useConversationStream.ts` | 迁移期只保留控制流，最终退役 |
| `ui/src/components/Dialogue/AgentDetailPanel.tsx` | 身份只读 row payload |
| `ui/src/utils/chat/agentPreviewIdentity.ts` | 删除多候选扫卡 |
| `ui/src/workspace/fileTreeStore.ts` | 新增 workspace 文件树 |
| `ui/src/pages/Home/useSessionWorkspaceFiles.ts` | 改为文件树订阅 |

## 7. 协议草案

### 7.1 Snapshot

```json
{
  "sessionId": "session-...",
  "logEpoch": "epoch-...",
  "seq": 42,
  "revision": 7,
  "state": {
    "control": {
      "phase": "running",
      "canStop": true,
      "stopState": "stoppable",
      "lastError": null
    },
    "queue": {
      "items": [],
      "autoDrain": true
    },
    "pendingInteractions": [],
    "subagents": {
      "childSessionIds": [],
      "running": [],
      "endedTotal": 0
    },
    "plan": null,
    "backgroundWorks": []
  },
  "rows": []
}
```

### 7.2 Delta

```json
{
  "op": "upsertRow",
  "row": { "rowId": "llm:...", "kind": "assistantText", "...": "..." }
}
```

```json
{
  "op": "appendText",
  "rowId": "llm:...",
  "text": "新增正文"
}
```

```json
{
  "op": "updateState",
  "state": {
    "control": { "phase": "completedSuccess" }
  }
}
```

规则：

- `upsertRow` 必须是完整行；禁止只带一个字段的半行。
- `appendText` 只允许用于 `assistantText` / `reasoning`。
- `updateState` 是字段级整体替换，不做深合并。
- 客户端只在 `frame.seq === local.seq + 1` 时应用；否则重新取 snapshot。

### 7.3 Command ACK

```json
{
  "commandId": "cmd-...",
  "accepted": true,
  "duplicate": false,
  "sessionId": "session-...",
  "requestId": "run-..."
}
```

客户端规则：

- 上行前写 pending registry；
- ACK accepted 后保留到 snapshot 出现 `sourceCommandId`；
- ACK 丢失时用 commandId 对账，不自动重放；
- 同一 commandId 服务端只接受一次。

## 8. 测试与验收

### 8.1 必须保护的不变量

1. 同一 session 同时只有一个 rows 连接。
2. 同一 session 多个 pane 共享同一个 store。
3. 同一 run 的 live snapshot 与 cold snapshot 按 rowId diff 为空。
4. 同一逻辑实体在 live/cold 得到同一个 rowId。
5. 行进入终态后不能被迟到帧改回 RUNNING。
6. 一轮最多一条终答行，且只在轮末进入结论区。
7. pendingInteractions 刷新后仍存在。
8. 同一 commandId 只产生一轮 run。
9. 文件写入后左侧列表和预览读同一个文件事实。
10. 前端不通过文本、时间、行数推断终答、状态、身份和顺序。
11. 工具行必须自包含 `toolName`，不得渲染 `tool` 空壳；缺身份时 fail-closed。
12. 同一工具行的 `toolName/input/output/status` 在实时、刷新、重新打开三种情况下一致。
13. `STOPPED` 不得被 `SUCCESS` 覆盖；停止后不得再进入成功收口。
14. stopped/interrupted 轮次不得渲染“任务已执行完成”类成功兜底终答。

### 8.2 测试层级

| 层级 | 覆盖 |
|---|---|
| Java 单测 | rowId 确定性、orderKey、payload 完整、state 快照、终态锁、工具身份补齐、停止不收口成功 |
| Java 集成 | live vs cold snapshot diff、command 幂等、HITL settle、stop 与 Close 竞态 |
| TS 单测 | connection manager refCount、store snapshot/delta、state 更新、命令 pending、工具名缺失 fail-closed |
| TS 组件测试 | 工具组完成态、计时停止、终答唯一、空态区分、stopped 不渲染成功终答 |
| 浏览器 E2E | 新会话首条消息、三 Agent 面板、刷新 mid-run、HITL 刷新、子 Agent 文件预览、工具卡真实工具名、暂停停止态 |

**工具行回归用例**

- 只有 `tool_result`、没有 `tool_call` 的历史行，必须从账本补出 `toolName`。
- `tool_call` 帧缺 `toolName`、但 `toolInvocationId` 有值时，展示行仍带工具名。
- 同一工具实时行和刷新后的冷回放行，`toolName/input/output/status` 完全一致。
- 行没有 `toolName` 且无法回查账本时，渲染系统提示，不渲染 `tool` 空壳。

**停止终态回归用例**

- 工具执行中暂停 → run 为 `STOPPED`，终答为停止文案。
- 工具完成、终答生成前暂停 → 不得再写 `SUCCESS`。
- 正常完成但没有 assistant 文本 → `incomplete`，不显示“任务已执行完成”。
- stop 与 Close 并发 → 无论谁先到，最终状态都必须是 `STOPPED`。

### 8.3 用户场景验收

1. 新建会话发第一条消息，不出现“当前会话不存在”。
2. 打开主会话 + 两个子 Agent 面板，页面不卡在加载，Network 没有 6 连接 pending。
3. 运行中刷新，轨迹、顺序、终答、待确认与刷新前一致。
4. 工具组全部完成后不再有扫光，轮次计时停止。
5. 子 Agent 从左侧树和主会话卡片进入，看到同一份轨迹和终答。
6. 子 Agent 写文件后，左侧文件列表实时出现，第一次点击即可预览。
7. 同一句提示词连续发送两轮，不会互相覆盖或消失。
8. 执行 `WebSearch` / `WebFetch` 后，工具卡显示真实工具名和参数，不出现 `tool {"query":"..."}`。
9. 在工具执行中点击暂停，显示“已停止，可继续发送”，刷新后仍是停止态，不出现“任务已执行完成”。

## 9. 观测与性能

必须新增的指标：

- `session.connection.active`：按 session 统计活跃连接数。
- `session.connection.reconnects`：重连次数。
- `projection.snapshot.rows`：快照行数。
- `projection.snapshot.elapsed_ms`：快照构建耗时。
- `projection.live_cold_diff`：同一 run 实时/回放差异行数。
- `projection.duplicate_row`：同 entityId 多行数量。
- `projection.unknown_row_id`：落到 `unknown` 的行数。
- `projection.tool_identity_missing`：`TOOL_CALL` 行缺 `toolName` 的数量。
- `run.stop_success_race`：停止后又被成功收口的次数。
- `command.ack.missing`：ACK 丢失/超时数量。

性能约束：

- snapshot 首屏沿用现有 tail 预算（默认 8，主会话 12–20），向上翻页。
- snapshot 增加 state 后必须开启 gzip；SSE 不压缩。
- 大 payload 只做有界预览，正文/工具结果按需展开。
- 连接 keep-warm 30 秒，避免切 pane 抖动。

## 10. 风险与回滚

| 风险 | 影响 | 缓解 |
|---|---|---|
| snapshot state 变大 | 首屏变慢 | 分页 + gzip + state 只放摘要 |
| 实时累计 item 增加内存 | 长 run 内存上涨 | 只保留当前 run 的累计 item，run 结束释放 |
| turn_id 迁移影响旧数据 | 旧会话轮次错误 | nullable + 前缀兜底 + 回填脚本 |
| orderKey 改事件序号 | 旧行排序变化 | 只对新 run 启用，旧数据保留原 orderKey |
| 删除旧链导致集群回归 | 集群不可用 | 集群保留旧分支，普通模式先灰度 |
| 文件树新增读取面 | 权限/路径泄漏 | 复用 session 授权，路径规范化，越界拒绝 |
| 停止与成功收口竞态 | 暂停被覆盖成成功 | 终态互斥，停止优先，写前重读状态 |
| 工具名回查账本增加查询 | 首屏变慢 | 批量按 run 查询，实时帧优先用事件内字段 |

## 11. 明确不做

- 不新建 `ai_agent_conversation_row` 表。
- 不改视觉语言、不重做工具卡样式、不换图标体系。
- 不把 Execution Ledger 改成第二套业务真相。
- 不在前端新增任何“从旧结构反推事实”的兜底。
- 不在 Phase 1 一次性删除 `combineData` / `handleTaskData`；先切数据源，再退役。
- 不为多实例部署预留额外协议能力；当前只做单实例。

## 12. 文档同步

实施时至少同步：

- `docs/architecture/conversation-transport-contract.md`（新建：单通道、snapshot/delta、ACK）
- `docs/architecture/frontend-architecture.md`（连接 manager、rows-only 主链）
- `docs/architecture/timeline-render-contract.md`（状态/时长/终答/工作段、工具行自包含、停止终态）
- `docs/architecture/turn-grouping-and-navigation-contract.md`（turnId、续跑）
- `docs/reference/database-schema.md`（turn_id、工具身份列、终止状态语义）
- `docs/reference/test-suite-map.md`（新增不变量测试）
- `docs/reference/api-catalog.md`（commands 对账、workspace files）

## 13. 建议执行顺序与工作量

| 阶段 | 内容 | 粗略工作量（单人） | 可并行 |
|---|---|---|---|
| Phase 0 | 基线、诊断、diff 工具 | 0.5–1 天 | 否 |
| Phase 1 | 连接 manager、rows 共享 | 1–2 天 | 否 |
| Phase 2 | snapshot state、HITL/队列/子 Agent | 2–4 天 | 可与 Phase 3 部分并行 |
| Phase 3 | turnId、rowId、orderKey、完整行、工具身份、停止终态 | 4–6 天 | 可与 Phase 2 部分并行 |
| Phase 4 | commandId、ACK、pending registry | 2–3 天 | 可与 Phase 3 并行 |
| Phase 5 | workspace 文件树、预览同源 | 2–3 天 | 可并行 |
| Phase 6 | 渲染零推断、计时/扫光/终答、工具卡身份、停止/不完整态 | 3–5 天 | 依赖 Phase 2/3 |
| Phase 7 | 旧链退役、文档、全量验收 | 2–3 天 | 最后 |

建议先做 Phase 0 + Phase 1，把连接数打下来；再做 Phase 2 + Phase 3，把
“刷新前后不一致”和“状态/顺序漂移”一次性收口；Phase 4/5 可以并行推进；
Phase 6 只在前面事实稳定后动，避免又变成“前端猜一套、后端改一套”。
