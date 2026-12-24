---
title: ZCode 式会话级 Agent 名册与后台结果轮次对齐移植计划
type: plan
status: active
owner: wwz
created: 2026-12-14
last_reviewed: 2026-12-14
scope: domain + case + trigger + infrastructure + app + ui + docs
---

# ZCode 式会话级 Agent 名册与后台结果轮次对齐移植计划

> 2026-12-22 王确认免验收，直接归档。

> 目标：把“子 Agent 名册、会话树入口、后台任务完成回传轮次”从当前的时间线行派生逻辑中拆出来，
> 对齐 ZCode 的会话级快照状态、独立目录查询、类型化事件归约和 `backgroundResult` 模型。
>
> 当前状态：**Phase 0–6 主体已实施（2026-12-14）**，代码、迁移、测试与契约文档已同步；
> 详见文末「实施结果与验证记录」。真实浏览器全组合 E2E 仍需在本机启动前后端后补跑。

## 0. 一句话结论

这次不是一个“按钮显示条件写错”的小问题，而是两个层级放错了：

1. **子 Agent 名册和头部入口是会话级事实，却从当前已加载、已懒加载的时间线行里推导。**
   只要老派发行掉出尾部窗口、summary 过滤掉尚未升级为 `SUBAGENT` 的派发工具行、或本轮轨迹还没展开，名册就变成空数组；
   `SubAgentsPanel` 再在空数组时整块返回 `null`，连“会话树”按钮一起隐藏。
   用户展开轨迹后行被补回来，按钮才重新出现。
2. **空闲会话的后台任务完成会新开一轮，这本身与 ZCode 一致；问题在于 Cute 没有把这一轮
   建模成类型化的 `backgroundResult`、模型可见但用户不可见的后续轮。**
   当前只有 `runKind=background_wake`、特殊 query 文本和 `resume_` 前缀等粗粒度推断，
   前端只能把它当普通轮次再猜文案，刷新冷回放与实时流也缺少同一份 typed origin 事实。

因此，正确方向不是把后台唤醒塞回旧 `turnId`，也不是只删掉 `if (items.length === 0) return null`，
而是：

- 建立**独立的会话级子 Agent 名册投影**与**独立的分页目录查询**；
- 头部“智能体胶囊”和“会话树”按钮解耦，树入口永远不依赖名册是否为空或轨迹是否展开；
- 后台任务完成轮持久化类型化 `origin/originMeta`，空闲时作为独立 model-only 后续轮，
  活跃父 run 仍走同轮 steer/drain，两条路径各归其位；
- 前端只读服务端事实，不再通过 `runKind`、文案或 `resume_` 前缀推断语义。

## 1. 问题现象与根因

### 1.1 用户可见现象

1. 主 Agent 一轮结束、后台任务回传后，ChatView 头部的“智能体列表/会话树”入口消失；
   点开某一轮的执行轨迹、触发 `loadTurnRows()` 后，入口又出现。
2. 后台任务完成时，界面容易表现成新一轮“工作中”或普通轮次，甚至出现“最终回复下面又接工具卡”
   的错觉；刷新后仍能复现，说明不是单纯前端瞬时状态。
3. 长会话、500 行首屏、默认只加载最近若干轮、两个标签页同时看同一会话时，
   头部入口和子 Agent 数量会随加载窗口漂移。
4. 右侧子 Agent 预览或目录在某些时刻显示“正在建立子会话/不可用”，
   本质上也是身份/名册事实没有独立于当前可见行稳定存在。

### 1.2 根因一：名册从可见时间线行归约，懒加载会改变“事实”

当前链路：

- `ui/src/components/ChatView/SubAgentsPanel.tsx`
  - 组件同时承载“智能体胶囊”和“会话树按钮”。
  - 文件注释（约 110 行）写明“会话树按钮不依赖是否有已结束子 Agent”，
    但实现中约 193 行在 `items.length === 0` 时直接 `return null`，与注释矛盾。
- `ui/src/components/ChatView/index.tsx`（约 1315 行）
  - `subAgentRoster` 由 `visibleChatList` / `activeChat` 与
    `mainProjection.sessionState?.subagents` 合并得到。
  - 一旦两者都没有数据，`SubAgentsPanel` 的 `items` 为空，整块入口消失。
- `ui/src/utils/chat/subAgentRoster.ts`
  - `mergeSubAgentProjection()` 需要用已加载的 chat/row 来补展示名；
    投影为空或当前行窗口没有派发行时，名册无法独立存在。

服务端也不是从会话级名册生成的：

- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationSessionState.java`
  - `fromRows()` 只扫描 `ConversationRowKind.SUBAGENT` 行来算 `childSessionIds`、`running`、`endedTotal`。
  - 嵌套类 `Subagents` 目前是 `childSessionIds + running: List<String> + endedTotal`，
    `running` 只有 ID，没有类型、标题、工具调用身份和开始时间。
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjection.java`
  - 构造、`snapshot()`、`advanceRun()`、`syncState()`、`setQueue()`、`setContextUsage()`
    多次调用 `ConversationSessionState.fromRows(...)`。
  - 这意味着每次行集合变化都会重新从“当前可见行”推导名册；
    行窗口一变，名册事实就跟着变。
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java`
  - 约 63 行：`DEFAULT_TAIL_RUNS = 8`。
  - `summaryRows()`（约 209 行）只保留用户输入、轮头、终答、部分系统行和 `SUBAGENT` 行；
    普通 `TOOL_CALL` 等执行行会被隐藏。
  - 默认尾部 8 个 run 的窗口之外，早期派发行根本不在当前 rows 中。

结论：**懒加载本身没有错；错的是把“懒加载窗口里的行”当成了“这个会话有哪些子 Agent”的权威来源。**
展开轨迹会触发 `ConversationTurnView` 的 `onLoadTrajectory` → `loadTurnRows()` →
`mergeRows()`，把完整行补进投影，于是 `fromRows()` 又能扫到 `SUBAGENT` 行，按钮“神奇恢复”。

### 1.3 现有“补卡”逻辑不是会话级名册

`SessionProjectionService` 约 635/672 行有 `appendMissingSubAgentSessionRows(...)`，但它：

- 只在 `needsSubAgentSessionBackfill()` 判断为 `stopped/failed` 且没有 `SUBAGENT` 行的轮次触发；
- 需要从 `querySessionTree(sessionId, 200)` 取整棵树，再靠 `startedAt` 匹配轮次头；
- `ExecutionLedgerQueryService.MAX_SESSION_TREE_SIZE = 100` 是硬上限，调用方无法从返回值判断是否被截断；
- 补出来的是一张 `SUBAGENT` 展示行，仍然是“行派生名册”，不是独立于行的会话级投影。

所以它只修过“停止/失败轮缺少派发卡”的局部问题，不能解决正常轮次、后台唤醒轮、
长会话窗口、500 行首屏下的名册权威性问题。详见
`docs/reference/session-tree-status-contract.md` 对 100 条上限的记录。

### 1.4 根因二：后台完成轮缺少 ZCode 的类型化语义

当前后台唤醒链路：

- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskAutoContinuationApplicationService.java`
  - `buildWakeRequest()`（约 382 行）设置 `triggerSource=background_task` 和
    `ledgerQueryText=BACKGROUND_WAKE_DISPLAY_QUERY`。
  - 没有设置 `turnId`。
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/ExecutionLedgerRunSupport.java`
  - `initializeRun()`（约 55 行）在 `turnId` 为空时回退为 `requestId`。
  - 因此空闲后台完成确实会形成一个独立 turn。
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationLiveProjector.java`
  - 收到 `run_wake` 时只在内存里 `runKinds.put(wakeRunId, "background_wake")`；
  - `isContinuation()` 只认 `resume_` 前缀，语义靠 requestId 形状猜。
- `ui/src/conversation/render/ConversationTurnView.tsx`
  - 约 274 行：`const backgroundWake = headerPayload(unit)?.runKind === "background_wake";`
  - 约 421 行：按布尔值渲染“后台任务已完成，正在继续处理”等通用提示。
- 其他位置还存在 `resume_` / `background_wake` 的分散推断：
  - `ui/src/lib/turnGroups.ts`
  - `ui/src/pages/TaskReview/runSelection.ts`
  - `ui/src/utils/conversationHistory.ts`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/ConversationSessionBootstrapApplicationService.java` 的 `isContinuation()`

**关键判断：空闲后台完成后新开一轮不是 bug。**
ZCode 的设计正是如此：父 run 已空闲时，后台任务通知会开启独立 model-only turn；
父 run 仍在执行时，才通过 active-loop steer/drain 在当前轮内消费通知。
如果强行把空闲后台结果塞回已经收口的旧 `turnId`，会重新制造“终答之后又追加工具/正文”的
turn-finality 问题，和 `2026-12-12-turn-finality-zcode-alignment-plan.md` 的不变量冲突。

真正的问题是：

- Cute 没有把“这一轮为什么开始、谁触发的、对应哪个后台任务”作为类型化事实持久化；
- 前端没有 `origin=backgroundResult` 可消费，只能看 `runKind` 或文案；
- 冷启动、刷新、实时流、目录查询各自拼语义，容易出现“最终回复下面是工具卡”和入口缺失。

### 1.5 一个前置诊断项：`RUNNING` 但没有任何执行明细

前一轮只读库核对曾记录到一种账本异常：

- 首个用户 run 长期停在 `RUNNING`，但 LLM、工具、timeline item 都是 0；
- 同一主会话下有直接子会话；
- 后续后台唤醒 runs 各自有不同 `turn_id`，成为独立 turn。

这类“run 还是 RUNNING，但没有任何可执行明细”的状态，会让投影认为会话仍在运行，
也会让“后台任务完成/是否空闲”的判断变得不可信。
本计划不把它当作 UI 问题掩盖，而把它列为 Phase 0 的诊断/验收项：
如果样本仍存在，必须先确认是启动失败未结算、看门狗遗漏，还是子 Agent/后台任务状态没有回写，
再决定是否需要独立修复单，不能只靠前端隐藏“工作中”。

## 2. ZCode 是怎么设计的，以及为什么能避免这些 bug

以下均为只读对照结论，ZCode 代码根目录：
`D:\zcode\zcode\ZCode-main`。

### 2.1 子 Agent 名册是会话级权威投影，不是时间线窗口派生

- `packages/shared/src/zcode-protocol-v4/snapshot.ts`
  - `runningSubagentSummarySchema`（约 383 行）包含：
    `childSessionId`、`agentId?`、`toolCallId?`、`subagentType`、`title`、
    `summary?`、`status`（`running | waiting | blocked`）、`startedAt?`。
  - `subagentProjectionStateSchema`（约 395 行）包含：
    `revision`、`childSessionIds`、`running`、`endedTotal`。
  - 它属于 `conversationSnapshotSchema` 的顶层 `subagents` 状态。
- `packages/ui/src/v4/SessionPane.tsx`（约 3810 行）
  - 直接读 `snapshot?.subagents` 作为 running/count/manifest 的唯一权威；
  - 用 `revision` 驱动子会话 tab 同步，**不等当前时间线是否展开某一轮**。
- `packages/ui/src/v4/ConversationStatusPanel.tsx`（约 1327 行）
  - 直接消费 `runningSubagents`、`endedSubagentCount` 渲染运行中 Agent 和已结束入口。

为什么能避免：

- 时间线可以只加载尾部 8 轮、可以懒加载执行轨迹、可以分页；
- 名册只由会话级投影决定，所以“展开轨迹”不会改变“有没有子 Agent”；
- summary 行窗口不会影响头部胶囊和树入口。

### 2.2 独立目录查询 + 分页，不依赖完整时间线或全树接口

- `apps/zcode-cli/packages/bootstrap/src/zcode-protocol/server-operations.ts`
  - `listSessionSubagents()`（约 1672 行）。
- `apps/zcode-cli/packages/bootstrap/src/zcode-protocol/subagent-session-query.ts`
  - `projectSessionSubagents()` 从持久 messages/tool parts、`SubagentSpawned/Stopped`
    事件、child session 状态中恢复 direct-child 名册；
  - `running` 与 `ended` 分开，`ended` 支持 cursor 分页；
  - 身份归并使用 `parentToolCallId`、`childSessionId`、`agentId`、工具返回 metadata，
    **不拿并发 spawn 的顺序当父子关联依据**。
- `apps/zcode-cli/packages/bootstrap/src/zcode-protocol/v4-bridge.ts`（约 1882 行）
  - 冷恢复调用 `listSessionSubagents()` 生成 `subagentsSeed`。
- `apps/zcode-cli/packages/bootstrap/src/zcode-protocol-v4/v4-gateway.ts`（约 3036 行）
  - 冷启动后 `publisher.seedSubagents(loaded.subagentsSeed)`。
- `apps/zcode-cli/packages/bootstrap/src/zcode-protocol-v4/product-projection.ts`（约 707 行）
  - `seedSubagents()` 校验 child 身份、过滤 running、重算 `endedTotal`；
    非空冷名册的 revision 至少从 1 开始，避免 UI 把 revision 0 当成“未建立权威态”。

为什么能避免：

- snapshot 只放 running 与 `endedTotal`，不把所有已结束历史塞进首屏；
- 目录接口单独分页，不受会话树 100 节点上限影响；
- 冷恢复有 seed，刷新/重启后名册不会先空一下再等行加载。

### 2.3 生命周期是类型化事件，状态在同一轮归约中提交

- `apps/zcode-cli/packages/contracts/src/events/session.events.ts`
  - `BackgroundTaskStarted / Updated / Completed`
  - `SubagentSpawned / Message / Stopped`
- `apps/zcode-cli/packages/contracts/src/events/event-reducer.ts`
  - 类型化事件统一分发到 reducer。
- `apps/zcode-cli/packages/bootstrap/src/zcode-protocol-v4/product-projection.ts`
  - `materializeSubagentProjection()`（约 3874 行）维护 running/ended/childSessionIds，
    语义未变时不递增 revision；
  - `onSubagentSpawned / onSubagentMessage / onSubagentStopped`（约 4040 行起）；
  - `onBackgroundTaskLifecycle`（约 4211 行起）维护 `backgroundWorks`；
  - 注释明确提醒：**不能在 spawn 后异步查目录再合并，否则并发子 Agent 的查询时序会丢状态**，
    应和 row 在同一事件事务里提交。

为什么能避免：

- 不靠“当前 UI 有没有加载某一行”决定生命周期；
- 不靠 `runKind` 字符串或中文文案猜状态；
- 多次事件有幂等语义，重复/迟到 progress 不会把终态改回运行中。

### 2.4 空闲后台完成是独立 model-only `backgroundResult` turn

- `apps/zcode-cli/packages/core/src/runtime/methods/background-notifications.ts`
  - 后台通知先进入 runtime command queue / 持久化 notice；
  - `persistBackgroundTaskNotificationBatch()` 写 synthetic user notice，
    `visibility: "model-only"`，metadata 保留 `originMeta`；
  - 批量通知合并成一个通知批次，不逐条启动模型轮，避免 pending 线性放大。
- `apps/zcode-cli/packages/core/src/runtime/methods/runtime-command-queue.ts`（约 330 行）
  - 空闲 drain 调 `executeTurnCommand(...)`，传入：
    `inputSource: "background_task"`、`inputVisibility: "model-only"`、
    `originMeta`、`recordedInputMessageId`、`skipInputRecord: true` 等。
  - 注意：这里是**独立后续 turn**；父 run 仍在跑时另有 active-loop 合流路径。
- `packages/shared/src/zcode-protocol-v4/rows.ts`
  - `turnHeaderRowSchema`（约 64 行）：`origin` 是闭集枚举
    `userInput | backgroundResult | goalContinuation | editRerun | workflowLaunch`；
  - `executionKind`、`originMeta`（`backgroundResultOriginMetaSchema`）都挂在 turn header；
  - `userInputRowSchema` 的 `origin` / `originMeta` 也有类型化来源。
- `packages/shared/src/zcode-protocol-v4/workflow-row-meta.ts`（约 77 行）
  - `backgroundResultOriginMetaSchema`：`backgroundSource`（`bash | subagent | workflow`）、
    `workId`、`title`，以及可选的 workflow 通知载荷。
- `product-projection.ts`（约 1907 行起）
  - `onTurnStarted()` 写 `origin`、`originMeta`；
  - `onTurnComplete()` 才统一收口 turn 和残留工具行；
  - 后台 Agent 的 ToolCallResult 只是 launch ACK，真正终态由后续 model-only task-notification 轮消费。
- `transcript-hydration.ts`（约 1244、1784 行）
  - 冷恢复从 message metadata 恢复相同的 model-only turn 与 `originMeta`，冷热同形。
- `packages/ui/src/v4/ConversationTurnGroup.tsx`（约 919 行）
  - 只有 `header.origin === "backgroundResult"` 且 `originMeta` 有有效
    `workId + title + backgroundSource` 时，才生成后台结果标题；
  - UI 不根据 `runKind` 或文本猜来源。

为什么能避免：

- “后台任务完成”和“用户发了一条消息”是两种不同起点，前端不会给后台结果画成用户消息；
- 该轮的来源、标题、关联 workId 在热流/冷回放里来自同一份持久事实；
- 即使一轮后台结果后面继续有工具调用，也仍然属于同一个“后台结果轮”语义，
  不会被误当成用户新轮或旧轮里迟到的尾巴。

### 2.5 ZCode 与 Cute 的差异矩阵

| 维度 | ZCode | Cute 当前 | 本计划目标 |
|---|---|---|---|
| 子 Agent 名册来源 | 会话快照 `state.subagents`，权威归约 | `ConversationSessionState.fromRows()` 扫当前行 | 会话级 roster 查询/投影，独立于行窗口 |
| 运行中条目形状 | typed `RunningSubagentSummary[]` | `List<String>` + 前端再用行补字段 | typed `RunningSubagent[]` |
| 已结束目录 | 独立 query + cursor 分页 | 无直接子会话分页目录，靠 `/tree` 和行 | 新增 direct-child directory API 与 cursor |
| 冷恢复名册 | `listSessionSubagents` + `seedSubagents` | 只靠冷回放行归约、失败/停止时局部补卡 | 冷快照直接带权威 roster |
| 子 Agent 生命周期 | 类型化事件 reducer，同事务提交 | 混合 `SUBAGENT` 行、`subagent_progress`、runKind | 生命周期帧转为同一套 typed roster 更新 |
| 后台任务状态 | 顶层 `backgroundWorks` + 类型化事件 | `ai_agent_background_task` + 零散控制帧 | snapshot 增加 typed `backgroundWorks` |
| 空闲后台完成 | 独立 model-only `backgroundResult` turn | 也是独立 turn，但只有 `runKind=background_wake` | 持久化 `origin/originMeta`，按 typed 语义渲染 |
| 活跃父 run 时的通知 | active-loop 合流/steer，不新开 turn | 已有 A/B/C 判活，但语义不够显式 | 明确 A/B 同轮、C 才新轮，并有回归保护 |
| 前端判定来源 | 直接读 snapshot/origin | `runKind`、query 文本、`resume_` 前缀 | 只读服务端 typed 字段，删除前缀推断 |
| 头部入口 | 状态面板直接读 snapshot；目录入口独立 | `SubAgentsPanel` 空名册直接 return null | 树按钮独立常驻，胶囊仅在无数据时隐藏 |

## 3. 目标、非目标与边界

### 3.1 目标

1. **会话级子 Agent 名册权威化**
   - `state.subagents` 由会话级查询/投影产生，不再由 `ConversationSessionState.fromRows()` 扫描行得到。
   - 首屏、懒加载、500 行窗口、刷新、重启、多标签页下名册不漂移。
2. **独立直接子会话目录**
   - 提供 `GET /api/agent/conversation/sessions/{sessionId}/subagents`，
     支持 `endedCursor` / `endedLimit` 分页；
   - snapshot 只带 running + `endedTotal` + `revision`，不把全部已结束历史塞进首屏；
   - 不再用 `/tree` 作为名册数据源，树接口继续服务完整会话树可视化。
3. **头部入口与名册解耦**
   - 会话树按钮只要当前会话存在就可见、可点击；
   - 智能体胶囊/面板在 roster 为空时隐藏，但不连带隐藏树按钮；
   - 入口状态不依赖“是否展开过执行轨迹”。
4. **后台结果轮类型化**
   - 空闲后台完成仍是独立 turn，但 turn header 带
     `origin=backgroundResult` + `originMeta`；
   - 不生成可见 `userInput` 行；
   - 活跃父 run 的后台通知继续走同轮 steer/drain，不新开 turn；
   - 热流、冷回放、刷新、重启后语义一致。
5. **前端只消费服务端事实**
   - 不再通过 `runKind === "background_wake"`、特殊 query 文案或 `resume_` 前缀推断轮次类型；
   - 子 Agent 目录加载与时间线展开互不影响。
6. **保留现有懒加载与性能收益**
   - 首屏仍只加载摘要行，展开某轮才取完整轨迹；
   - 不通过全量扫描历史 rows / LLM / tool replay 构建名册；
   - 新查询必须使用索引、批量查询和有界分页。

### 3.2 非目标

- 不重写 Agent 工具 provider-facing 契约、`Agent` / `SendMessage` / `TaskStop` 生命周期、
  模型可见文本和完成通知 XML；这些由
  `docs/plans/active/2026-12-14-zcode-agent-dispatch-alignment-plan.md` 负责。
- 不重复处理同 turn 多 run 的终答降级与 `conclusionRowId`；
  这些由 `docs/plans/active/2026-12-12-turn-finality-zcode-alignment-plan.md` 负责。
- 不重做 2026-12-10 已收敛的刷新恢复指针、控制态和预览身份快照；
  本计划只补“名册权威源”和“后台结果轮语义”。
- 不把空闲后台唤醒强行合并回旧 `turnId`。
- 不改视觉风格，不重画 Agent 卡片；只调整数据来源和空/错/加载状态。
- 不把 `/sessions/{sessionId}/tree` 的完整树改成无界返回；仍保留有界树可视化。
- 不引入第二套账本或新临时 JSON 文件；`Execution Ledger` 仍是唯一业务事实源。
- **本轮不修改业务代码、数据库迁移或前端实现。**

### 3.3 与现有计划的关系

| 现有计划 | 负责范围 | 本计划关系 |
|---|---|---|
| `2026-12-14-zcode-agent-dispatch-alignment-plan.md` | 工具契约、launch/run/start、ready gate、完成通知、账本回填 | 本计划依赖它定义的后台派发与通知事实，不重复修改工具面 |
| `2026-12-12-turn-finality-zcode-alignment-plan.md` | 同 turn 内多 run 的 final 降级和收口 | 本计划不改变 turn 收口规则；后台结果轮独立成立于空闲时 |
| `2026-12-10-session-restore-control-authority-and-subagent-entry-plan.md` | 刷新恢复、控制态、预览身份 | 本计划把“子 Agent 入口/名册”进一步升级为独立会话级权威投影 |
| `2026-12-13-context-usage-zcode-alignment-plan.md` | 上下文分项展示 | 无直接交叉，不触碰 |

## 4. 目标架构模型

### 4.1 三本账分开

1. **Execution Ledger**：`ai_agent_dialogue_session` / `ai_agent_dialogue_run` /
   `ai_agent_tool_invocation` / `ai_agent_background_task` / `ai_agent_session_inbox`
   等持久事实，唯一真相源。
2. **会话级状态投影**：`ConversationSnapshot.state`
   - `control`、`queue`、`inputRouting`、`pendingInteractions`、`plan`、`contextUsage`
   - 新增/重构：`subagents`、`backgroundWorks`
   - 它们不随时间线当前窗口变化。
3. **时间线行投影**：`ConversationSnapshot.rows`
   - 继续懒加载、summary 优先、分页补更早；
   - 只负责“这一轮画什么”，不承担“会话有哪些 Agent/后台任务”的权威判断。

一句话：**行可以少，名册不能少；轨迹可以懒加载，目录入口不能等轨迹。**

### 4.2 会话级 `SubagentRoster`

对齐 ZCode `subagentProjectionStateSchema`，Cute 采用如下模型：

```text
SubagentRoster
  revision: int                  // 语义变化才递增；同一 logEpoch 内单调
  childSessionIds: string[]      // 当前会话直接子会话的完整去重身份
  running: RunningSubagent[]     // 只放未结束项
  endedTotal: int                // 已结束数量；详情走目录分页

RunningSubagent
  childSessionId: string
  agentId?: string
  toolCallId?: string
  subagentType: string
  title: string
  summary?: string
  status: "running" | "waiting" | "blocked"
  startedAt?: string
```

语义约束：

- `childSessionIds` 是**直接子会话**集合，不包含孙会话；孙会话在对应子会话自己的 snapshot 中出现。
- `running` 只包含当前未终态项；已结束项不进入 snapshot，只贡献 `endedTotal` 和目录分页。
- `revision` 仅在 roster 语义变化时递增；重复 progress、相同状态的完成帧不递增。
- 冷快照只要有 roster，`revision` 至少为 1，避免前端把 0 当成“未建立权威态”。
- `waiting` / `blocked` 只在后端有明确的 HITL 或任务阻塞事实时设置，不能从文案或进度猜。
- 不再保留 `running: List<String>` 这种“只有 ID、靠前端二次拼字段”的形状；
  前后端同批升级协议，不做双形状兼容层。

### 4.3 直接子会话目录与完整会话树是两种东西

| 概念 | 数据范围 | 用途 | 是否分页 |
|---|---|---|---|
| `SubagentRoster` / Directory | 当前会话的**直接子会话** | 头部胶囊、运行中、已结束目录、预览入口 | running 在快照；ended cursor 分页 |
| 会话树 `/tree` | 根 + 全部后代 | 树形可视化、跨层导航 | 保留现有有界树，不用于权威名册 |

新增目录条目模型：

```text
SubagentDirectoryEntry
  childSessionId: string
  childRequestId?: string
  agentId?: string
  toolCallId?: string
  backgroundTaskId?: string
  subagentType: string
  title: string
  summary?: string
  status: "running" | "waiting" | "blocked" | "success" | "failed" | "cancelled" | "lost"
  startedAt?: string
  endedAt?: string
```

排序规则固定，不依赖并发 spawn 顺序：

- running：`startedAt DESC, childSessionId DESC`；
- ended：`endedAt DESC, childSessionId DESC`；
- cursor 编码 `(endedAtMs, childSessionId)`，用 opaque base64url 字符串返回；
- 查询必须带 userId/session 授权校验和 `endedLimit` 上限（建议默认 20，最大 100）。

### 4.4 后台任务状态 `BackgroundWorkSummary`

对齐 ZCode 的 `backgroundWorks`，补足“后台任务还在跑 / 结果待消费 / 已完成回传”的会话级状态。

```text
BackgroundWorkSummary
  workId: string                 // Cute 的 taskId
  kind: "subagent" | "bash" | "generic"
  title: string
  status: "running" | "resultPending" | "failed" | "cancelled"
  startedAt?: string
  endedAt?: string
  cancellable?: boolean
  blocked?: boolean
  anchorRowId?: string | null
  childSessionId?: string
```

映射说明：

- `local_agent` → `subagent`
- `local_shell` → `bash`
- `generic` → `generic`
- Cute 当前没有 workflow 执行族；不强行造 `workflow` 值，后续若接入再按协议升级。
- `resultPending` 表示任务已终态但通知尚未被后续 turn 消费；通知被消费并形成
  `backgroundResult` turn 后，该后台工作项可以移出 `backgroundWorks`。

`BackgroundWorkSummary` 与 `SubagentRoster` 不互相替代：

- 子 Agent 是“执行实体”；
- 后台任务可以是子 Agent、Bash 或其它异步工作；
- 一个后台子 Agent 可以同时出现在两处，通过 `childSessionId` / `workId` 关联，不重复造账。

### 4.5 后台结果轮 `backgroundResult`

对齐 ZCode 的 turn header 模型，Cute 采用最小必要闭集：

```text
TurnOrigin = "userInput" | "backgroundResult"

originMeta?: {
  backgroundSource: "subagent" | "bash" | "generic"
  workId: string
  title: string
}
```

规则：

1. 用户主动输入的轮次：`origin=userInput`，生成可见 `userInput` 行。
2. 父 run 仍活跃时收到后台通知：
   - 投递到当前 run 的下一步边界 / Inbox steer；
   - 不新建 turn，不新增 `backgroundResult` 轮。
3. 会话空闲时收到后台通知：
   - 新建独立 run（`turnId` 仍是自己的 `requestId`，1:1）；
   - `turn_origin=backgroundResult`，`origin_meta_json` 写入 `backgroundSource/workId/title`；
   - 投影出的 `turnHeader` 带 `origin/originMeta`；
   - **不生成可见 `userInput` 行**；后台结果以类型化标题/结果分组呈现，不画用户气泡，
     也不退回“正在工作中”的泛化文案。
4. 若一次唤醒批次同时包含用户消息和后台通知：
   - 用户消息优先：`origin=userInput`，可见用户气泡；
   - 后台通知仍以 model-only 形式随同轮投递，不把整轮伪装成纯后台结果。
5. 多后台通知合批：标题最多展示前 3 个 `title`，其余合并为 `+N`；
   只有整批来源一致时才写具体 `backgroundSource`，混合来源使用 `generic`；
   `workId` 取代表任务，不能让通知到达顺序改变持久事实。
6. 继续保留 `trigger_source` 作为统计/诊断字段，但 UI 和行语义不再依赖它；
   新的展示语义以 `turnHeader.origin` / `originMeta` 为准。

### 4.6 活跃父 run vs 空闲会话的两条路径

`BackgroundTaskWakeAdapter` 已有 A/B/C 判活：

- A：主 run 存活 → 交给下一步边界 drain（同轮）；
- B：HITL 挂起 → 交给 resume 轮（继续原 turn）；
- C：空闲 → 合并窗口后派发唤醒轮。

本计划把这个三态明确写进数据契约和测试：

- **A/B 不得创建新 turn。** 后台通知随原 turn 的 step boundary 或 resume 消费。
- **只有 C 创建独立 `backgroundResult` turn。**
- `resume_` 前缀不能再作为“这一轮是不是续跑”的唯一判据；
  续跑 run 通过已有 `turnId` 归属原轮，新的来源语义由持久化字段给出。

### 4.7 身份合并与状态裁决

名册组装优先使用三层权威源，按稳定身份合并，不按数组顺序配对：

1. **直接子会话**
   - `ai_agent_dialogue_session`：`parent_session_id = sessionId` 且
     `session_kind = 'subagent'`；
   - 提供稳定的 `childSessionId`、标题、`sub_agent_type`、会话状态、child 最新 run。
2. **直接后台任务**
   - `ai_agent_background_task`：`parent_session_id = sessionId`（必要时按 `session_id`
     兼容已存在数据）且类型为 `local_agent`；
   - 提供 `workId/taskId`、`agentId`、`childSessionId`、`parentToolUseId`、
     `description`、status、startedAt/endedAt。
3. **父工具派发记录**
   - `ai_agent_tool_invocation` 关联本会话 runs，筛选 `child_session_id` 非空；
   - 提供 `toolCallId`、`sub_agent_type`、`sub_agent_description`、`child_request_id`；
   - 用于子会话存在但后台任务行缺失、或旧数据中只有派发工具调用的情况。

身份优先级：

- 第一键：`childSessionId`；
- 第二键：`agentId` 或 `backgroundTaskId`；
- 第三键：`parentToolUseId/toolCallId`；
- 不允许使用“第几个 spawn”或“第几个 row”配对父子。

冲突处理：

- 同一 `childSessionId` 多条来源 → 合并字段，状态取最强事实：
  child session 终态/后台任务终态/工具终态优先于暂时未更新的行状态；
- 有 child session 但没有 background task → 仍然进入名册（属于前台/内联或旧派发）；
- 有 background task 但没有 child session → 若存在 `agentId`/`toolCallId` 稳定身份，
  作为失败/启动中条目展示；没有稳定身份则不伪造可点击预览；
- `subagent_progress` 只是进度补丁，**不能单独创造名册身份**；
- 迟到 progress 不能把已终态条目改回 running。

### 4.8 `revision`、冷热一致性与错误降级

- 冷快照：`SubagentRoster` 从权威查询一次组装，与 `queue/contextUsage` 一起注入
  `ConversationSessionState`；不再由 `fromRows()` 重算。
- 实时流：
  - 若帧携带新派发身份，在**同一帧处理过程**更新内存 roster 并发布 `updateState`，
    不允许 fire-and-forget 异步查询（避免 ZCode 注释里的并发丢状态）；
  - `background_task_settled` / run 收口 / HITL waiting 在同一归约路径更新
    running → ended、waiting/blocked 状态与 `endedTotal`；
  - 语义未变化不递增 `revision`，不发重复 state 帧。
- 连接重建/进程重启：`logEpoch` 变化，客户端整体替换 snapshot；
  新冷快照重新建立权威 roster，revision 从 1 开始（有数据时）。
- 查询失败：
  - 不得把名册清空成“没有子 Agent”；
  - 保留上一次已知 roster，返回 `rosterDegraded=true`（或等价错误标记）并记录日志；
  - 前端仍保留会话树入口，名册区显示错误/重试，不静默消失。

## 5. 协议、接口与持久化设计

### 5.1 会话快照 `ConversationSnapshot.state`

目标形状（增量变化）：

```json
{
  "subagents": {
    "revision": 3,
    "childSessionIds": ["sub_1", "sub_2"],
    "running": [
      {
        "childSessionId": "sub_1",
        "agentId": "agent_x",
        "toolCallId": "call_x",
        "subagentType": "general-purpose",
        "title": "调研模块 A",
        "status": "running",
        "startedAt": "2026-12-14T10:00:00.000Z"
      }
    ],
    "endedTotal": 1
  },
  "backgroundWorks": [
    {
      "workId": "task_123",
      "kind": "subagent",
      "title": "调研模块 A",
      "status": "running",
      "startedAt": "2026-12-14T10:00:00.000Z",
      "cancellable": true,
      "blocked": false,
      "anchorRowId": "tool:call_x",
      "childSessionId": "sub_1"
    }
  ]
}
```

不变量：

- `state.subagents` 永不由 `rows` 重新推导；
- `state.backgroundWorks` 与 `state.subagents` 同属会话级快照；
- `detail=summary` 只影响 `rows`，不影响 `state.subagents/backgroundWorks`；
- `mergeRows()` 只合并轨迹行，不得覆盖或清空会话级状态。

### 5.2 直接子会话目录接口

新增：

```http
GET /api/agent/conversation/sessions/{sessionId}/subagents
    ?endedCursor=<opaque>
    &endedLimit=20
```

响应：

```json
{
  "revision": 3,
  "childSessionIds": ["sub_1", "sub_2"],
  "running": [
    {
      "childSessionId": "sub_1",
      "agentId": "agent_x",
      "toolCallId": "call_x",
      "subagentType": "general-purpose",
      "title": "调研模块 A",
      "status": "running",
      "startedAt": "2026-12-14T10:00:00.000Z"
    }
  ],
  "ended": {
    "total": 1,
    "items": [
      {
        "childSessionId": "sub_2",
        "agentId": "agent_y",
        "toolCallId": "call_y",
        "subagentType": "general-purpose",
        "title": "调研模块 B",
        "status": "success",
        "summary": "完成调研并输出结论",
        "startedAt": "2026-12-14T09:50:00.000Z",
        "endedAt": "2026-12-14T09:58:00.000Z"
      }
    ],
    "nextCursor": null,
    "hasMore": false
  }
}
```

约束：

- 必须先调用 `ConversationSessionAuthorizationService.ensureExistingSessionAccessible`；
- 只返回当前会话直接子会话，不返回整棵树；
- 不返回完整 session messages/replay；
- `endedLimit` 有上限，`endedCursor` 不合法时返回结构化错误而不是静默回第一页；
- `/sessions/{sessionId}/tree` 保持不变，继续用于完整树可视化。

### 5.3 Turn header 与 run 持久化

`ConversationRowPayload.TurnHeader` 增加：

```text
origin: "userInput" | "backgroundResult"
originMeta?: {
  backgroundSource: "subagent" | "bash" | "generic"
  workId: string
  title: string
}
```

`ai_agent_dialogue_run` 增加可空列（迁移，不回填历史）：

```sql
turn_origin           VARCHAR(32) NULL
turn_origin_meta_json JSON        NULL
```

说明：

- `turn_origin` 记录这一轮的产品语义来源，不等于 `trigger_source`；
- `turn_origin_meta_json` 记录有界展示元数据，不塞完整任务结果、不塞 prompt/正文；
- 新 run 创建时由 `AgentExecutionCommand` / `DialogueRunStartRecord` 写入；
- `DialogueRunView` 和 `ConversationRowMapper` 读出并投影到 turn header；
- 旧历史没有这两列时，只读侧做一次最小归一化：
  `trigger_source=background_task` 且无用户输入时映射为 `backgroundResult`；
  无 `originMeta` 时使用安全兜底标题，**不新增双协议或全量历史回填**。

### 5.4 协议版本策略

当前 `ConversationProtocol.VERSION` / `CONVERSATION_PROTOCOL_VERSION` 是 `2.0`。
本计划会改变 `state.subagents.running` 的形状（`string[]` → 对象数组），
不是向后兼容的次版本扩展。

因此实施时必须二选一并明确写进代码：

1. **推荐：同步升级到 `3.0`**，前后端同批发布；旧标签页收到版本不兼容提示后刷新，
   不靠旧前端猜新形状；
2. 若必须滚动发布，则新增 `runningItems` 并保留旧字段一个过渡期；
   但本计划不推荐制造第二套形状，因为会重新引入“前端兼容推断”。

本计划默认选择方案 1：**协议主版本升到 3.0，删除旧形状分支**。
`TimelineItemProjection.PROTOCOL_VERSION` 是另一条时间线协议常量，不随本计划改动。

## 6. 逐文件施工单

以下文件按目标架构列出，实施时逐项核对；未列出的文件原则上不触碰。

### 6.1 Domain / 模型 / 契约

| 文件 | 改动 |
|---|---|
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/ConversationRowPayload.java` | `TurnHeader` 增加 `origin`、`originMeta`；必要时增加 `BackgroundWork` 相关 wire 类型（状态仍在 snapshot state） |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/ConversationRowPayloads.java` | 映射新字段，封闭集合丢掉未知键 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/ConversationRow.java` | 协议版本升 3.0（若按 5.4 选择方案 1） |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/entity/DialogueRun.java` | 增加 `turnOrigin`、`originMetaJson` 字段 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/DialogueRunView.java` | 增加 `turnOrigin`、`originMeta` 视图字段 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/DialogueRunStartRecord.java` | 创建 run 时携带来源与元数据 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/ExecutionLedgerRunSupport.java` | `initializeRun()` 写入 `turnOrigin/originMeta`，保持 `turnId` 语义不变 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/command/AgentExecutionCommand.java` | 增加 `turnOrigin`、`originMeta`，由入口按真实原因设置 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/ExecutionLedgerQueryService.java` | 增加直接子会话/派发查询入口（不复用 `querySessionTree` 的 100 上限） |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/TasklistPersistencePort.java` | 增加按父会话查询直接后台任务的有界方法 |
| 新增 domain model | `SubagentRoster` / `SubagentDirectoryEntry` / `BackgroundWorkView`（放在现有 ledger 或 conversation 模型包，避免新建平行领域） |

### 6.2 Case / 投影与运行时

| 文件 | 改动 |
|---|---|
| `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationSessionState.java` | 去掉从 `SUBAGENT` 行归约名册；`Subagents` 改为 typed `revision/childSessionIds/running/endedTotal`；新增 `backgroundWorks` |
| `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjection.java` | 把 `roster`、`backgroundWorks` 存为会话级字段；所有 `fromRows()` 重算路径保留这些字段；增加 `setSubagents/applySubagents`、`setBackgroundWorks` |
| `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java` | `build/querySnapshot` 注入权威 roster/backgroundWorks；`summaryRows()` 只影响 rows；`appendMissingSubAgentSessionRows` 不得再作为名册权威源 |
| 新增 `SubagentDirectoryApplicationService`（case 层） | 组装 direct-child roster、ended 分页、状态裁决、revision；供 snapshot 和目录接口共用 |
| `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationLiveProjector.java` | 同一帧处理中更新 roster/backgroundWorks；不再用 `resume_` 前缀推断续跑；处理 `run_wake`、`subagent_progress`、`background_task_settled` 的类型化语义 |
| `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationRowMapper.java` | turn header 输出 `origin/originMeta`；`backgroundResult` 不生成 `userInput` 行；不再把 `runKind` 作为 UI 语义 |
| `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskAutoContinuationApplicationService.java` | `buildWakeRequest()` 写入 `turn_origin=backgroundResult` 与 `originMeta`；批次标题/来源按 4.5 规则；保持独立 `turnId` |
| `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskWakeAdapter.java` | 明确 A/B 同轮、C 才新轮；A 路径不创建 wake turn；传递任务元数据给唤醒构造 |
| `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/ConversationSessionBootstrapApplicationService.java` | 续跑判断改为显式 `turnId`/origin；旧前缀只作历史兜底 |
| `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationRowNormalizer.java`（如存在） | 只保留旧数据最小归一化，不做新双形状兼容 |

### 6.3 Infrastructure / DB / Mapper

| 文件 | 改动 |
|---|---|
| `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/dao/cute/IDialogueRunLedgerDao.java` + `Cute-agent-app/src/main/resources/mybatis/mapper/dialogue_run_ledger_mapper.xml` | 读写 `turn_origin`、`turn_origin_meta_json`；补齐 resultMap/insert/select 列 |
| `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/dao/cute/IDialogueSessionLedgerDao.java` + `dialogue_session_ledger_mapper.xml` | 新增按 `parent_session_id + session_kind='subagent'` 查询直接子会话 |
| `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/dao/cute/IBackgroundTaskDao.java` + `background_task_mapper.xml` | 新增按 `parent_session_id` 查询直接后台任务（有界） |
| `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/dao/cute/IToolInvocationLedgerDao.java` + `tool_invocation_ledger_mapper.xml` | 新增按会话 runs 查询子 Agent 派发身份（child_session_id/agent/toolCall） |
| `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/tasklist/MyBatisTasklistPersistence.java` | 实现任务端口新增查询 |
| `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/repository/ExecutionLedgerReadRepository.java` | 委托新 DAO 查询，保持 domain 不碰 Mapper |
| `Cute-agent-app/src/main/resources/db/migrations/20261214_dialogue_run_turn_origin.sql` | 新增 `turn_origin`、`turn_origin_meta_json`，可空，不回填 |
| `Cute-agent-app/src/main/resources/db/migrations/20261214_subagent_roster_indexes.sql` | 补 `parent_session_id` / `child_session_id` 查询索引；不删旧索引 |
| `Cute-agent-app/src/main/resources/db/schema.sql` | 同步派生快照（不作为线上唯一真相源） |

### 6.4 Trigger / API

| 文件 | 改动 |
|---|---|
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationProjectionController.java` | 新增 `/sessions/{sessionId}/subagents` 目录端点；授权、分页参数、协议版本校验；保留 `/tree` |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/vo/` | 新增目录响应 VO 与 cursor 校验错误 |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationHistoryController.java` | 不改 `/tree` 的语义；若 VO 共享可直接复用 |

### 6.5 UI / 协议 / 组件

| 文件 | 改动 |
|---|---|
| `ui/src/conversation/protocol/rows.ts` | 定义 `RunningSubagent`、`SubagentRoster`、`BackgroundWork`、`TurnHeaderOrigin`、`TurnHeaderOriginMeta`；更新 `ConversationSessionState` 与 normalizer；协议版本升 3.0 |
| `ui/src/conversation/protocol/delta.ts` | 校验/归一化 `state.updated` 的新 `subagents/backgroundWorks`，按 revision 顺序应用；不把未知值猜成 running |
| `ui/src/conversation/data/conversationProjectionStore.ts` | snapshot 替换、state patch 更新；`mergeRows()/prependOlderRows()` 保留会话级 `state`，绝不清空 roster |
| `ui/src/conversation/data/useConversationProjection.ts` | `loadTurnRows()` 只补行；名册从 snapshot state 读取；不因加载结果重新计算 roster |
| `ui/src/services/agentConversation.ts` | 增加 `getSessionSubagents(sessionId, params)` 和目录响应类型 |
| 新增 `ui/src/conversation/data/useSessionSubagents.ts` | ended cursor 分页、刷新、merge；对应 ZCode 的 `useSessionSubagents`，不与 profile store 混淆 |
| `ui/src/components/ChatView/SubAgentsPanel.tsx` | 拆分胶囊与树按钮；树按钮只在缺少 `onOpenDirectory` 时隐藏，不因 `items.length===0` 隐藏；胶囊空时隐藏/显示错误态 |
| `ui/src/components/ChatView/index.tsx` | `subAgentRoster` 以服务端 roster 为权威；loaded chats 只补展示信息；`onOpenDirectory` 始终传给头部；树入口不受轨迹展开状态影响 |
| `ui/src/utils/chat/subAgentRoster.ts` | `mergeSubAgentProjection` 改为服务端 roster 优先；无行时用最小身份占位；不能因为当前行缺失删掉权威条目 |
| `ui/src/components/Dialogue/SubAgentDirectoryPanel.tsx` | 保留完整会话树可视化；运行中/已结束列表改用 snapshot roster + 新目录 API 分页，不依赖 `/tree` 结果做名册 |
| `ui/src/components/ActionView/ActionView.tsx` / `workspaceFiles.ts` | 若需要，明确 `agentDirectory` 与 `session-tree` 的 pane 数据源边界；不破坏现有 tab 单例/恢复 |
| `ui/src/conversation/render/ConversationTurnView.tsx` | 改为读取 `headerPayload.origin/originMeta`；`backgroundResult` 不画 `UserInput`，显示服务端标题；移除 `runKind === "background_wake"` 文案分支 |
| `ui/src/lib/turnGroups.ts`、`ui/src/pages/TaskReview/runSelection.ts`、`ui/src/utils/conversationHistory.ts` | 删除以 `resume_` / `runKind` 推断轮次类型的逻辑；用 `turnId`/typed origin |
| `ui/src/types/chat.ts`（如仍被旧组件消费） | 只保留旧展示所需的最小映射，不再作为新协议判断来源 |

### 6.6 测试文件

至少新增/更新：

- Java：
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/ConversationSessionStateInputRoutingTest.java`
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/SessionProjectionServiceTest.java`
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/ConversationLiveProjectorTest.java`
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/ConversationRowMapperTest.java`
  - 新增 `SubagentDirectoryApplicationServiceTest.java`
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/run/BackgroundTaskWakeAdapterTest.java`（如不存在则新增）
  - 新增/扩展 `BackgroundTaskAutoContinuationApplicationServiceTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/conversation/ConversationRowPayloadWireTest.java`
  - 新增 `ConversationProtocolVersionTest.java`（如无现成测试）
- UI：
  - `ui/src/components/ChatView/SubAgentsPanel.test.tsx`
  - `ui/src/utils/chat/subAgentRoster.test.ts`
  - `ui/src/conversation/render/ConversationTurnView.test.tsx`
  - `ui/src/conversation/data/conversationProjectionStore.test.ts`
  - `ui/src/conversation/protocol/rows.test.ts`
  - 新增 `ui/src/conversation/data/useSessionSubagents.test.ts`（若 hook 测试模式已有）

## 7. 分阶段实施步骤

### Phase 0：冻结回归场景与诊断样本

改动：只加失败测试/golden fixture，不改变行为。

1. 固定以下场景的输入快照与预期：
   - 3 层子 Agent 树；
   - 500 行会话；
   - 默认 `tailRuns=8` 且派发行落在窗口外；
   - 父轮已完成 + 空闲后台完成产生新轮；
   - 父 run 活跃时后台任务完成不产生新轮；
   - 直接子会话 > 100（验证目录分页不被树上限截断）。
2. 复现当前 bug 测试必须红：
   - 不展开轨迹时头部树按钮不存在；
   - `detail=summary` 或旧 run 超出尾窗时 `state.subagents` 为空；
   - `backgroundResult` 轮被当普通轮/显示 generic 文案；
   - 查询失败时名册被清空。
3. 增加只读诊断输出：当会话存在 RUNNING run 但 LLM/tool/timeline 都为 0 时，
   记录 runId/sessionId/bootId/triggerSource，便于确认 1.5 的账本异常。

验证：新增失败测试能稳定复现，生产行为不变。

### Phase 1：会话级名册模型与 `SessionProjection` 解耦

改动：

- 新增 roster/directory 模型与 `SubagentDirectoryApplicationService`；
- 增加直接子会话/后台任务/派发身份的 repository 查询；
- `ConversationSessionState` 移除行派生名册；
- `SessionProjection` 保存并保留 `subagents/backgroundWorks`；
- `SessionProjectionService` 构建快照时注入 roster；
- 冷快照 `state.subagents` 与 `tailRuns`、`detail` 完全解耦。

验证：

- 同一会话分别用 `tailRuns=1` / `8` / 完整、`detail=summary` / `full` 查询，
  roster 语义不变；
- 早期派发行不在 rows 中时仍有完整名册；
- 仍保持 500 行 summary 首屏不拉完整轨迹。

### Phase 2：独立目录 API 与分页

改动：

- 新增 `/sessions/{sessionId}/subagents`；
- cursor 排序/编码、limit 上限、授权校验；
- snapshot 只带 running + endedTotal；
- 补索引与 DAO/Mapper 查询测试。

验证：

- 120 个直接子 Agent 可通过多页 cursor 完整遍历，不重复不丢；
- `/tree` 的 100 条上限不截断目录；
- 无权限、不存在会话、坏 cursor 返回结构化错误；
- 目录查询不触发完整 run replay。

### Phase 3：后台结果轮持久化与投影

改动：

- 迁移 `ai_agent_dialogue_run.turn_origin / turn_origin_meta_json`；
- `AgentExecutionCommand` / `DialogueRunStartRecord` / `DialogueRun` / mapper 串通；
- `BackgroundTaskAutoContinuationApplicationService.buildWakeRequest()` 写 typed origin；
- `BackgroundTaskWakeAdapter` A/B/C 路径加回归保护；
- `ConversationRowMapper` 输出 `turnHeader.origin/originMeta`，不生成可见 userInput；
- `ConversationLiveProjector` 接收 `run_wake` 时保留 typed origin，而不是只写 `runKinds` 字符串。

验证：

- 空闲后台完成：独立 turn，`origin=backgroundResult`，无 userInput 行，刷新同一结果；
- 活跃父 run：不新增 turn，下一 step 收到通知；
- HITL resume：仍归属原 turn，origin 不被后台结果污染；
- 混合批次/多通知批次标题与 workId 稳定，不受到达顺序影响。

### Phase 4：前端协议与入口交互

改动：

- UI 协议类型、normalizer、store 支持新 `subagents/backgroundWorks` 和协议 3.0；
- `SubAgentsPanel` 拆开树按钮与胶囊，树按钮空名册仍显示；
- `ChatView` 名册以 `mainProjection.state.subagents` 为权威；
- `ConversationTurnView` 改用 typed `origin/originMeta`；
- `SubAgentDirectoryPanel` 增加 running/ended 目录与分页；
- 删除 UI 对 `runKind` / `resume_` 前缀的来源判断。

验证：

- Jest/Vitest：
  - 空名册仍渲染 `sub-agents-tree-button`；
  - 不展开轨迹时 `sub-agents-pill`（有数据时）和树按钮都在；
  - 加载某一轮轨迹后 roster/入口不发生变化；
  - `origin=backgroundResult` 不渲染用户气泡，不出现“后台任务已完成，正在继续处理”的旧文案；
  - 未知/缺失 origin 走安全降级，不猜成用户输入；协议版本不兼容时明确提示刷新。

### Phase 5：实时/冷恢复/多标签页一致性与旧推断清理

改动：

- `ConversationLiveProjector` 与 `SessionProjection` 在同一帧更新 roster/backgroundWorks；
- `revision` 幂等比较，重复/迟到 progress 不改终态；
- 清除 `ConversationSessionState.fromRows()` 对 `SUBAGENT` 行的名册职责；
- 清理 `appendMissingSubAgentSessionRows` 作为名册来源的职责（可保留纯视觉补卡，但必须单列测试并不得反哺 roster）；
- 清理 `resume_` / `runKind` 推断，只保留旧数据只读归一化。

验证：

- 同一场景 live SSE、刷新冷快照、后端重启后三个结果的 roster revision/条目一致；
- 两个标签页同时看同一会话，不会出现一个标签页有名册、另一个标签页消失；
- 轨迹展开/收起、滚动窗口、加载更早页均不改变头部名册和树按钮。

### Phase 6：真实 E2E、性能与文档收口

改动：

- 运行完整浏览器矩阵并补充本计划新增场景；
- 对比首屏快照/目录查询耗时与查询次数；
- 同步更新文档与测试地图；
- 若 Phase 0 命中 RUNNING 无明细样本，单列账本结算修复计划。

验证：见第 8 节验收标准和第 9 节验证方式。

## 8. 测试矩阵与验收标准

### 8.1 后端单测/集成测试

1. `ConversationSessionState.fromRows()` 不再因 rows 为空/过滤 `TOOL_CALL` 而产出空名册；
   名册由外部 roster 注入。
2. `SessionProjection` 在 `advanceRun`、`syncState`、`setQueue`、`setContextUsage`
   后仍保留 `subagents/backgroundWorks`。
3. `SessionProjectionService` 在 `tailRuns=8`、旧派发行不在窗口内时仍返回完整 roster。
4. Roster 合并：
   - 有 child session 无 background task；
   - 有 background task 无 child session；
   - child + task + tool 三源重复合并；
   - 迟到 `subagent_progress` 不新增身份、不回退终态；
   - 并发 spawn 5 个子 Agent 不串父子、不丢条目。
5. Directory cursor：
   - 120 条 ended 分 6 页，排序稳定、无重复/遗漏；
   - 坏 cursor 明确报错；
   - 100 条树上限不影响目录。
6. 后台轮：
   - 空闲后台完成生成 `origin=backgroundResult` + `originMeta`，`turnId=requestId`；
   - 活跃父 run 中完成不新增 turn；
   - HITL resume 保持原 turn；
   - 混合批次有用户消息时 origin=`userInput`；
   - 多通知合批标题与 workId 符合 4.5。
7. 冷热一致：
   - 同一 run 的实时投影和冷回放得到相同 `origin/originMeta`、相同行结构、无重复终答；
   - 旧数据缺列时只读归一化，不崩、不伪装成用户气泡。

### 8.2 前端 Vitest / 类型检查

1. `SubAgentsPanel`：
   - roster 为空 + 有 `onOpenDirectory`：不渲染胶囊/面板，但必须渲染
     `sub-agents-tree-button`；
   - roster 有数据：胶囊和树按钮都在；
   - roster 中有 running 对象时正确显示数量与标题；
   - 项目状态 `rosterDegraded` 时显示错误/重试，不清空树按钮。
2. `ChatView` / `subAgentRoster`：
   - 服务端 roster 有 childSessionId、当前 rows 完全没有派发行时，
     胶囊仍显示最小条目且可下钻；
   - `loadTurnRows()` 之后条目数量/顺序不变；
   - 两个来源同 childSessionId 不重复。
3. `ConversationTurnView`：
   - `origin=backgroundResult` + 有效 originMeta：显示服务端标题，不画 userInput；
   - 无 originMeta：安全降级，不出“工作中”文案，不伪造标题；
   - `runKind=background_wake` 单独存在时不再单独决定 UI（由新 typed origin 接管）。
4. Store / protocol：
   - 新 `state.subagents` 形状 normalized 正确；`running` 对象字段校验；
   - snapshot 替换覆盖 roster；delta 按 revision 应用；`mergeRows` 不动 roster；
   - 旧协议 2.0 连接被版本门禁明确拒绝（按 5.4 方案 1）。

### 8.3 真实浏览器 E2E

至少覆盖以下用例，并沿用现有 `e2e/cases/chatview/` 的测试卡与数据属性，不依赖隐藏节点：

| 编号 | 操作序列 | 预期 |
|---|---|---|
| E2E-ROSTER-01 | 新建任务 → 派发 3 层子 Agent → 不展开任何轨迹 → 刷新 → 再看头部 | 头部胶囊（如运行/有数据）和会话树按钮均可见；树能打开并看到 3 层；不要求先展开轨迹 |
| E2E-ROSTER-02 | 会话已有 >8 个 run 或 500 行，旧派发行不在尾窗 → 刷新 → 不展开轨迹 | 名册数量/入口正确；展开轨迹前后头部状态一致 |
| E2E-ROSTER-03 | 两个标签页打开同一会话，展开/收起轨迹、加载更早页 | 两个标签页的 roster 数量和树入口一致，不出现一个消失 |
| E2E-BG-01 | 主 Agent 一轮完成（会话空闲），后台子 Agent 完成回传 | 新出现 `backgroundResult` 轮，显示服务端任务标题，不显示用户气泡，不出现泛化“工作中” |
| E2E-BG-02 | 主 Agent 仍在运行，后台任务完成 | 不新增后台结果轮；当前轮继续，最终只收口一次 |
| E2E-BG-03 | 刷新后台结果轮、重连 SSE、重启后端 | 冷热均为 `backgroundResult`，标题/workId 关联一致，不重复/丢失 |
| E2E-BG-04 | 多后台任务同批完成（>3 个） | 标题前 3 个 + `+N`；状态与目录一致，点击条目能到对应子会话 |
| E2E-DIR-01 | 直接子 Agent >100（fixture 120） | 目录分页能遍历 120 条；树仍按自身上限展示；头部计数不因树截断而少 |
| E2E-DIR-02 | 目录接口失败/超时后恢复 | 树按钮始终还在；名册区显示错误/重试，不清空已显示条目 |
| E2E-RESUME-01 | HITL 等待 → 刷新 → 回答 → 后台通知同时到达 | 续跑仍归属原用户轮；后台通知不把 origin 改成 backgroundResult |
| E2E-CANCEL-01 | 后台任务运行中停止/取消 | roster 终态更新一次，迟到 progress 不回 running，树按钮仍在 |

### 8.4 性能与懒加载验收

1. `detail=summary` 首屏仍不包含完整工具轨迹；500 行会话首屏体积不因本计划显著增长。
2. 名册构建不读取完整 LLM/tool replay；使用单次/固定次数的有界 SQL（避免 N+1）。
3. 目录接口按页返回，`endedLimit=100` 不导致一次查询全部历史。
4. 压测/基准记录：
   - snapshot 构建时间（带 roster vs 不带 roster）；
   - 120 子 Agent 目录首页/尾页耗时；
   - `loadTurnRows()` 前后头部渲染不触发额外名册查询。

## 9. 验证方式

实施阶段按以下顺序验证；本轮只创建计划时仅运行文档检查。

### 9.1 Java

```powershell
mvn test -pl Cute-agent-case -DskipTests=false
mvn test -pl Cute-agent-domain -am -DskipTests=false
mvn test -pl Cute-agent-app -Dtest='*SessionProjection*,*Subagent*,*BackgroundTask*,*ConversationRow*' -DskipTests=false
```

重点断言：

- 协议 wire payload 只输出封闭字段；
- `summary` 只裁 rows，不裁 roster；
- 冷热投影 `origin/originMeta`、名册 revision、扫描 SQL 次数一致。

### 9.2 前端

```powershell
cd ui
pnpm test
pnpm lint
pnpm build
```

重点断言：

- 头部树按钮在空名册时不消失；
- 名册不由 `visibleChatList` 决定存在性；
- `backgroundResult` 不渲染用户消息气泡；
- `mergeRows()` 保留 `state.subagents/backgroundWorks`。

### 9.3 真实浏览器矩阵

- 复用并扩展 `e2e/cases/chatview/` 的场景卡；
- 使用真实 SSE、刷新、多标签页、后端重启、3 层子 Agent、后台任务完成回传；
- 每次改动后重跑既有 121/200 轮矩阵和本计划新增用例；
- 记录通过/失败与复现步骤到 E2E 问题总账，不只看单测绿灯。

### 9.4 文档

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

通过标准：`failures: 0`、`broken links: 0`、`broken code anchors: 0`。

## 10. 兼容、风险与回滚

### 10.1 兼容策略

- 属于会话展示协议的主版本破坏性变更：
  `state.subagents.running` 从 `string[]` 改为 typed 对象数组；
  按 5.4 建议同步升级到 `3.0`，旧前端明确提示刷新。
- `ai_agent_dialogue_run` 新增列为可空，不要求历史回填；
  旧历史读取做一次最小归一化，不维护第二套协议。
- `/sessions/{sessionId}/tree` 保留现有输入输出和 100 条上限语义；
  新目录接口独立，不能偷偷把名册塞回树上。
- `backgroundWorks` 为 snapshot additive state 字段，但随本次协议主版本一起发布。

### 10.2 主要风险

| 风险 | 规避 |
|---|---|
| 只删 `SubAgentsPanel` 的空数组 early return，名册仍为空 | Phase 1 先做权威 roster，再改 UI 条件 |
| 用 `/tree` 做名册，遇到 100 条上限或全树节点过多 | 独立 direct-child 目录 + cursor 分页 |
| 把空闲后台结果并回旧 `turnId`，重新引发终答/工具卡错位 | 明确 A/B 同轮、C 新轮；新轮只改 typed origin |
| 名册在 spawn 后异步查库，被并发子 Agent 的旧结果覆盖 | 同一帧/同一事务归约；冷恢复统一重建 |
| 用 `runKind`/文案/`resume_` 前缀做来源判断 | 新链路只读 `origin/originMeta`/`turnId`；旧前缀仅历史兜底 |
| 目录接口变成新的全量慢查询 | 索引、分页、limit 上限、无 replay；基准测量 |
| 刷新或后端重启瞬间名册先空后满，头部按钮闪烁 | 冷快照直接带 roster；空/错状态也保留树按钮 |
| 旧 RUNNING 无明细 run 继续污染“空闲/工作中”判断 | Phase 0 诊断样本；必要时单开账本结算修复 |

### 10.3 回滚

- 各 Phase 尽量独立：
  - Phase 1/2 后端 roster + directory 可独立回滚到旧行派生（但不满足最终目标）；
  - Phase 3 turn origin 与 Phase 4 UI 必须同批回滚，避免前后端协议错配；
  - 协议 3.0 一旦发布，回滚需同时回滚前后端版本常量与测试 fixture。
- 迁移只加可空列/索引，不删除旧列；回滚代码不会破坏已有数据。

## 11. 文档影响面

实施代码时需同步更新（本轮仅新增计划与索引，不修改这些稳定文档）：

- `docs/architecture/timeline-render-contract.md`
  - turn header 增加 `origin/originMeta`；
  - `backgroundResult` 不画用户气泡；
  - 删除 `runKind=background_wake` 作为渲染依据的描述。
- `docs/architecture/frontend-architecture.md`
  - 头部入口与名册解耦；
  - `SubAgentDirectoryPanel` / `useSessionSubagents` 数据流。
- `docs/reference/api-catalog.md`
  - 新增 `/sessions/{sessionId}/subagents`，参数、响应、cursor 约束；
  - 说明 `/tree` 不承担名册分页职责。
- `docs/reference/event-catalog.md`
  - `run_wake`、`background_task_settled`、`subagent_progress` 的 typed 语义与状态归约；
  - 若新增/调整协议事件字段，按真实实现同步。
- `docs/reference/database-schema.md`
  - `ai_agent_dialogue_run.turn_origin/turn_origin_meta_json`；
  - 新索引与 `schema.sql` 派生关系。
- `docs/reference/session-tree-status-contract.md`
  - 区分完整会话树与直接子 Agent 目录；
  - 记录 100 条上限不再影响头部名册。
- `docs/reference/agent-preview-identity-snapshot-contract.md`
  - 名册最小身份占位与预览身份解析边界。
- `docs/reference/test-suite-map.md`
  - 新增 roster/directory/backgroundResult 测试保护关系。
- `docs/product/feature-matrix.md`
  - 后台任务完成、子 Agent 目录、会话树入口的用户可见行为。
- `docs/architecture/known-drift.md`
  - 登记 `SubAgentsPanel` 注释与实现曾不一致的历史；
  - 登记 `runKind`/`resume_` 前缀推断退役。

## 12. 实施结论与遗留项

### 实施前必须确认的决策

1. **协议主版本**：采用 `3.0` 破坏性升级（推荐），还是临时保留旧 `running` 字段做过渡？
   本计划推荐 3.0，避免再造兼容推断。
2. **后台任务 `kind` 映射**：确认 `generic` 是否需要进入 UI 文案；若不需要，仍保留枚举但统一显示通用后台任务标题。
3. **目录面板形态**：确认 `agentDirectory` 是否在同一面板内分“运行中/已结束/会话树”，还是把完整树保留为独立 tab；
   数据层边界不变，UI 只做最小调整。
4. **历史数据策略**：确认旧 `background_wake` 历史只做只读归一化，不做回填（本计划默认）。

### 计划完成后的验收判定

只有同时满足以下条件才算真正修复，而不是“按钮又显示了”：

1. 不展开轨迹、刷新、长会话新窗口下，头部入口和名册稳定存在；
2. 名册有会话级权威源，不再由当前 rows 推导；
3. 空闲后台结果轮有 typed origin，用户不会看到伪用户消息/误判工作中；
4. 活跃父 run 后台通知不会新开 turn；
5. 前端不再使用 `runKind`/文案/`resume_` 前缀猜语义；
6. 懒加载、500 行首屏和性能目标不退化；
7. 真实 E2E 矩阵与冷热恢复测试通过，文档同步完成。

### 明确不覆盖

- Agent 工具 provider-facing 契约与 `launch/run/start` 拆分；
- 同 turn 多 run 终答收口的既有实现细节（只验证不被本计划破坏）；
- 工作区文件预览、E2B 同步、BSK、上下文窗口分项等无关模块；
- `RUNNING` 无明细账本异常的最终修复（Phase 0 只诊断并决定是否单开修复单）。

## 13. 实施结果与验证记录（2026-12-14）

### 已落地决策

1. 会话行协议升级为 `3.0`（`ConversationRow.PROTOCOL_VERSION` /
   `ConversationProtocol.MAJOR=3` / `CONVERSATION_PROTOCOL_VERSION="3.0"`），
   旧 `2.0` 连接被版本门禁拒绝并提示刷新。
2. `state.subagents.running` 已改为 typed 对象数组；旧 `string[]` 形状已删除，
   不做双形状兼容。
3. 后台任务 `kind` 保留 `subagent / bash / generic`，UI 对有 `originMeta` 的结果轮显示
   服务端标题，否则安全降级为无标题；不猜任务类型。
4. 目录面板保留完整会话树可视化，并在 `SubAgentDirectoryPanel` 内提供“树 / 目录”切换；
   目录视图走新分页 API，不再用 `/tree` 做名册数据源。
5. 旧 `background_wake` 历史仅做读取侧最小归一化，不执行历史回填。

### 代码与迁移

- 会话级名册/目录：`SubagentDirectoryApplicationService`、`ConversationSessionState`、
  `SessionProjection`、`SessionProjectionService`、`ConversationLiveProjector`；
  snapshot 注入 typed roster + `backgroundWorks`，生命周期帧在同一会话锁内刷新。
- 直接子 Agent 目录：`GET /api/agent/conversation/sessions/{sessionId}/subagents`
  （`endedCursor` / `endedLimit` / `protocolVersion`），支持授权校验、opaque cursor、
  limit 上限、结构化坏游标错误与 degraded 降级。
- 后台结果轮：`ai_agent_dialogue_run.turn_origin / turn_origin_meta_json` 两列及索引；
  `AgentExecutionCommand` / `DialogueRunStartRecord` / `DialogueRunView` / Mapper 全链路；
  `backgroundResult` 不生成可见 `userInput`；活跃父 run 保持同轮 steer/drain。
- 前端：`rows.ts` 协议 3.0 与 typed roster/backgroundWorks normalizer；
  `SubAgentsPanel` 胶囊/树按钮解耦；`useSessionSubagents` 分页 hook；
  `SubAgentDirectoryPanel` 树/目录切换；`ConversationTurnView` 只读 typed origin；
  `conversationProjectionStore` 行合并保留会话状态；临时行使用当前协议常量。
- 迁移文件：
  `Cute-agent-app/src/main/resources/db/migrations/20261214_dialogue_run_turn_origin.sql`、
  `Cute-agent-app/src/main/resources/db/migrations/20261214_subagent_roster_indexes.sql`；
  `schema.sql` 已同步。

### 验证结果

- 后端定向测试（`SessionProjectionTest`、`SessionProjectionServiceTest`、
  `ConversationLiveProjectorTest`、`SubagentDirectoryApplicationServiceTest`、
  `ConversationProtocolVersionTest`）通过；同时修正
  `ConversationProtocol.MAJOR` 仍为 2 导致 3.0 被误判不兼容的遗漏。
- 前端完整 `pnpm test -- --run`：263 files / 2205 tests passed；
  `pnpm exec tsc --noEmit` 通过；后端
  `mvn -q -pl Cute-agent-app -am compile -Dmaven.test.skip=true` 通过。
- `scripts/check-docs.ps1`：`failures: 0`、`broken links: 0`、
  `broken code anchors: 0`。
- 已知既有无关失败（非本计划引入，未改动）：`Cute-agent-case` 全量测试中的
  `ConversationRowMapperTest.backgroundAsyncAckReplaysAsRunningSubagentCard`、
  `AgentRunStopApplicationServiceTest.stopBeforeContextSettlesLedgerAndRefreshesProjection`、
  `AgentStreamProjectionPruneKeyTest.resolvesDeepSearchToolCallIdFromNestedResultMap`、
  `WorkspaceFileUiEventAdapterTest` NPE、`CatalogCaseBoundaryTest` 路径重复。
- 全仓 `pnpm lint` 受 `ui/dist-doc/` 生成物与既有文件噪音影响；改动文件定向 eslint
  无新增 error。

### 待补验证

- 启动前后端后按第 8.3 节补跑真实浏览器矩阵（E2E-ROSTER-01/02/03、E2E-BG-01/02/03/04、
  E2E-DIR-01/02、E2E-RESUME-01、E2E-CANCEL-01），重点确认刷新、断线、多标签页、
  重启后的名册与后台结果轮一致性。

