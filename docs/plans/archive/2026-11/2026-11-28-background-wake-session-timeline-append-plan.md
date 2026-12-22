# 后台任务唤醒按新 Run 追加到会话轨迹的修复计划

> 2026-12-22 王确认免验收，直接归档。

日期：2026-11-28  
范围：`D:\Java Code\ai-agent\Cute-agent`  
状态：已实施  
优先级：P0  
目标问题：后台任务完成时，主聊天区会追加一个新的 wake run，但右侧“会话轨迹 / 会话预览”看不到新 run，表现为旧轨迹被替换或新轨迹消失。更深层问题是：前端没有把所有 Agent 会话统一建模为“会话”，导致主会话正常、子 Agent 预览和会话树展开经常出现不同行为。本计划必须同时修复 wake run 追加问题，并把主面板、右侧预览、会话树下钻统一到同一套会话轨迹渲染栈。

---

## 1. 先说清楚目标行为

用户在会话轨迹里看到的效果应该是：

```text
第 1 轮：用户问题
  - ReAct 循环
  - 工具卡
  - 最终回复

后台任务完成提示：后台任务已完成，正在继续处理

第 2 轮：后台任务结果作为模型输入自动继续
  - 新的 ReAct 循环
  - 新的工具卡
  - 新的最终回复
```

也就是说：

1. 后台任务完成不是改写第 1 轮；
2. 后台任务结果不应该把第 1 轮轨迹替换掉；
3. 它应该成为一个**新的 run**，挂在同一 `sessionId` 下；
4. 右侧会话预览必须能看到这个新 run；
5. 主会话和子会话完全同构，不能各写一套。

---

## 2. 当前事实与根因

### 2.1 后端其实已经开了新 run

后台任务完成后，后端链路是：

1. `BackgroundSubAgentExecutor` 把通知写入 Session Inbox，并发进程内通知：  
   `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java:574`
2. `BackgroundTaskWakeAdapter` 判断当前会话是否空闲：  
   `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskWakeAdapter.java:66`
3. 空闲后调用 `dispatchWake(...)`：  
   `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskWakeAdapter.java:207`
4. `BackgroundTaskAutoContinuationApplicationService` 创建新的 `requestId`：  
   `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskAutoContinuationApplicationService.java:362`
5. 先发 `run_wake` 控制帧，再启动新 run：  
   `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskAutoContinuationApplicationService.java:140`

`buildWakeRequest(...)` 当前行为：

```text
requestId = 新 UUID
query = ""
ledgerQueryText = displayQuery
```

后台通知 wake 时 `displayQuery` 通常是空，因为 `BackgroundTaskWakeAdapter` 只有在 user_inbox wake 时才 `peekFirstDeliverableUserText(...)`：

`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskWakeAdapter.java:203`

因此后端“新 run”语义存在，但“展示文本”和“run 类型”没有稳定落到历史契约里。

### 2.2 主聊天区已经按新 run 追加

主聊天区的 `useConversationStream` 收到 `run_wake` 后：

- 创建新的 `wakeChat`
- 标记 `backgroundWake: true`
- 追加到 `chatList`
- 按新 requestId 续订流

位置：

`ui/src/components/ChatView/useConversationStream.ts:1930`

对应 UI 已有提示：

`ui/src/components/Dialogue/index.tsx:277`

turn 分组也专门保证 wake run 独立成轮，不覆盖上一轮：

`ui/src/lib/turnGroups.ts:40`

所以主聊天区基本符合用户预期。

### 2.3 右侧会话预览没有接 `run_wake`

右侧预览统一走：

```text
useSessionTimeline(sessionId)
  -> activeRequestId
  -> useRunTimeline(activeRequestId)
  -> buildSessionTimelineRounds(...)
  -> groupChatsIntoTurns(...)
```

关键文件：

- `ui/src/hooks/useSessionTimeline.ts:112`
- `ui/src/hooks/useRunTimeline.ts:153`
- `ui/src/utils/chat/sessionTimelineChat.ts`
- `ui/src/components/Dialogue/SessionTimelinePreview.tsx`
- `ui/src/components/Dialogue/AgentDetailPanel.tsx`

当前 `useRunTimeline` 对所有 `run.*` 控制帧直接忽略：

`ui/src/hooks/useRunTimeline.ts:247`

因此它不会把 `run_wake` 解释成“来了一个新 run”。

`SessionTimelinePreview` 和 `AgentDetailPanel` 只订阅 `session-run-submitted`，而这个事件只有用户在预览输入框主动提交时才派发：

`ui/src/events/sessionEvents.ts:1`  
`ui/src/components/Dialogue/SessionComposer.tsx:173`

后台自动 wake 不会派发这个前端事件，所以右侧预览既不会 reload，也不会 observe 新 requestId。

### 2.4 预览链路会把 wake run 当成普通空 query run

`buildSessionTimelineRounds` 目前按 `history.runs` 和 `sources` 生成 rounds。后台 wake run 的历史摘要：

- `queryPreview` 为空或只是展示文本；
- 没有 `backgroundWake` 标记；
- 没有 `triggerSource` / `runKind`。

因此即使历史接口返回了这个 run，预览层也无法恢复“这是后台任务完成后的新轮”的语义，可能把它当成续跑或空壳 run，表现为看不到独立新轨迹。

### 2.5 架构问题判断

是的，当前存在用户指出的分叉：

| 链路 | wake 事件来源 | wake 标记 | 追加方式 |
|---|---|---|---|
| 主聊天区 | SSE `run_wake` | 实时 chat 上 `backgroundWake=true` | `chatList.push(wakeChat)` |
| 右侧会话预览 | 只认前端 `session-run-submitted` | 无 | 只 reload / observe 当前 requestId |

同一个“后台任务完成后开新 run”的事件，被实现成了两套逻辑。后续只要改 wake 语义，就必须同时改主聊天和预览，容易再次分叉。

更严重的是，现在不是只有 wake 分叉，而是整个“会话轨迹观测”都分叉了：

| 展示入口 | 当前主要数据链路 | 容易出现的问题 |
|---|---|---|
| 左侧会话列表进入主面板 | `chatList + useConversationStream + turnGroups + Dialogue` | 主会话链路打磨较多，表面正常 |
| 右侧工作区会话预览 | `useSessionTimeline + buildSessionTimelineRounds + Dialogue` | wake、身份、历史回放、结论容易和主面板不一致 |
| 会话树把子会话展开到左侧/主面板 | 入口层再拼一套 session → chat 映射 | 和主会话、右侧预览都可能不一致 |
| 右侧预览里继续下钻子 Agent | `AgentDetailPanel + useSessionTimeline` | 子会话历史身份缺失、wake 不追加、结论判定不同 |

这正是用户反复遇到的现象：

```text
主会话点进去没 bug
子 Agent 预览一堆 bug
从会话树展开到左侧又和主面板/右侧预览不一样
```

根因不是单个组件写错，而是没有把“所有 Agent 会话”统一成同一种前端对象：

```text
sessionId + runs[] + timeline items + turns
```

只要主会话和子会话、主面板和预览面板各自维护一套投影，任何新增语义（wake、结论、身份、流式补全、历史回放）都必须改多处，并且一定会继续出现行为分叉。

因此本计划把“消除这些分叉”列为硬目标，而不是后续优化。

---

## 3. 设计原则

### 3.1 主会话和子会话统一为会话

所有预览都按同一模型：

```text
sessionId
  -> runs[]
       -> run.requestId
       -> run.runKind
       -> timelineItems / replayFrames
```

`sessionKind = main / subagent` 只用于标题和树展示，不参与 run 追加、wake 判断、结论判断。

### 3.2 run_wake 是会话级事件，不是主聊天区专属事件

`run_wake` 的语义必须被抽到会话事件层：

```text
SessionRunWakeDetail
  sessionId
  requestId
  sourceRunId
  triggerSource
  displayQuery
```

主聊天区和所有会话预览都消费同一个事件。

### 3.3 新 run 是追加，不是替换

右侧预览收到 wake 后必须：

1. 保留当前 `runs`；
2. 把新 `requestId` 作为 pending run 加入；
3. 切换 `activeRequestId` 到新 run；
4. reload history；
5. observe 新 run timeline；
6. 等历史索引追上后，由真实 run 替换 pending run。

### 3.4 不新增数据库列

本轮不新增 `trigger_source` 列。原因：

- 当前 `DialogueRun.queryText` 已经用于记录 wake run 的展示输入；
- 新增列会牵涉 PO、Mapper XML、schema.sql、迁移脚本、历史数据回填，范围过大；
- 本轮目标是修正会话轨迹行为，不是做账本字段重构。

采用最小稳定协议：用明确的展示文本作为 wake run 的 `queryText`，后端摘要层据此派生 `runKind`。后续如需统计/筛选，再单独做账本字段扩展。

### 3.5 所有入口必须共用同一套会话轨迹渲染栈

用户最终要的不是“右侧预览内部主/子一致”，而是：

```text
同一个 sessionId
  -> 左侧会话列表进入主面板
  -> 左侧会话树进入右侧预览
  -> 右侧预览里继续下钻
```

这三个入口只是**位置不同、入口不同**，看到的同一个会话轨迹必须一致。

因此本计划追加一条硬约束：

```text
会话轨迹的数据获取、run 追加、live 订阅、历史投影、turn 分组、Dialogue 渲染
必须收敛到同一套逻辑；不同入口只传 sessionId 和展示容器参数。
```

允许保留的差异只有：

- 主面板的发送框、工作区联动、选中态；
- 右侧面板的 tab 头、关闭按钮、滚动缓存 key；
- 会话树节点的标题和展开入口；
- 不同位置的权限/可见性控制。

不允许保留的差异：

- 主面板用一套 `chatList + useConversationStream` 投影，右侧预览用另一套 `useSessionTimeline + buildSessionTimelineRounds` 投影；
- 主面板单独处理 `run_wake`，右侧预览单独处理 `session-run-submitted`；
- 主会话和子会话分别写一份 turn 合并或 wake 追加逻辑。

必须把下面这些能力全部下沉到共享会话渲染栈：

1. 会话历史读取；
2. run 顺序与去重；
3. live run 订阅；
4. wake run 追加；
5. 历史 replay / canonical timeline 兼容；
6. 语义事件归一化；
7. 结论生成；
8. turn 分组与 merge；
9. `Dialogue` 渲染。

入口层只能决定：

```text
看哪个 sessionId
放在哪里
是否显示发送框
是否显示工作区联动
是否显示关闭按钮
```

入口层不能决定：

```text
这个会话怎么拉取
run 怎么追加
agent_stream 怎么归一
wake 怎么显示
turn 怎么分组
conclusion 怎么算
```

---

## 4. 新契约

### 4.1 后端 wake 展示文本

新增常量：

```text
BACKGROUND_WAKE_DISPLAY_QUERY = "后台任务已完成，正在继续处理"
```

后台通知 wake 时，`dispatchWake` 的 `displayQuery` 不能为空。该文本写入 `DialogueRun.queryText`。

user_inbox wake 继续使用用户文本，不强行标记为后台 wake。

### 4.2 run summary 增加 runKind

`ConversationRunSummary` 增加：

```text
runKind: "user" | "background_wake"
```

派生规则：

1. `queryText` 等于后台 wake 展示文本 -> `background_wake`
2. 其它 -> `user`

通过 VO 透传到前端：

`ConversationRunSummaryRespVO`

前端类型：

`ui/src/services/agentConversation.ts`

```ts
runKind?: "user" | "background_wake";
```

### 4.3 会话级 wake 事件

扩展 `ui/src/events/sessionEvents.ts`：

```ts
export type SessionRunWakeDetail = {
  sessionId: string;
  requestId: string;
  sourceRunId?: string;
  triggerSource?: string;
  query?: string;
};
```

新增：

```text
dispatchSessionRunWake(detail)
subscribeSessionRunWake(listener)
```

现有 `session-run-submitted` 保留给用户主动输入；后台 wake 使用新事件，避免两种语义混在一起。

---

## 5. 分阶段实施

## P0：先写回归测试

### P0-1：会话预览追加测试

位置：

`ui/src/components/Dialogue/SessionTimelinePreview.test.tsx`

新增场景：

1. 初始 history 有 `req-1`，已完成；
2. 派发 `SessionRunWakeDetail`：

```ts
{
  sessionId: "session-1",
  requestId: "wake-1",
  sourceRunId: "req-1",
  triggerSource: "background_task",
  query: "后台任务已完成，正在继续处理",
}
```

3. 断言：
   - `reload` 被调用；
   - `observeRun("wake-1")` 被调用；
   - pending run 进入 `buildSessionTimelineRounds`；
   - 渲染出两个 turn：`req-1` 和 `wake-1`；
   - 第一个 turn 的 completion 仍在。

### P0-2：主/子会话同构测试

位置：

`ui/src/components/Dialogue/AgentDetailPanel.test.tsx`

用同一组 history + wake 事件，断言子会话预览也追加新 turn，而不是替换。

### P0-3：runKind 测试

位置：

`ui/src/utils/chat/sessionTimelineChat.test.ts`

断言：

- `runKind="background_wake"` 的 run 生成 `backgroundWake=true` 的 ChatItem；
- `runKind="user"` 的 run 不受影响；
- 两种 runKind 都走同一 `buildSessionTimelineRounds` 逻辑。

### P0-4：后端 runKind 测试

位置：

`Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/ledger/replay/ConversationHistoryReplayService...`

新增场景：

- run 的 `queryText` 为后台 wake 展示文本；
- `ConversationRunSummary.runKind` 返回 `background_wake`。

### P0-5：wake 派发测试

位置：

`ui/src/components/ChatView/useConversationStream.test.ts`

断言收到 `run_wake` 后：

- 主聊天区追加 `wakeChat`；
- 同时派发 `SessionRunWakeDetail`；
- 重复 wake 不重复派发。

### P0-6：多入口一致性测试

位置：

`ui/src/components/Dialogue/SessionTimelinePreview.test.tsx`

新增测试：给定同一个 `sessionId`、同一组 history、同一组 live wake 事件，断言：

- 左侧会话树入口打开的轨迹；
- 右侧工作区预览入口打开的轨迹；
- 右侧预览里继续下钻打开的轨迹；

三者最终得到相同的：

```text
run 顺序
runKind / backgroundWake
turn 数量
每个 turn 的 conclusion
每个 turn 的 tasks / timeline 顺序
```

该测试用于锁定“入口不同、渲染一致”的架构目标。

## P1：后端补齐 wake 展示语义和 runKind

### P1-1：新增 wake 展示文本常量

位置：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/ExecutionLedgerConstants.java`

新增：

```java
BACKGROUND_WAKE_DISPLAY_QUERY = "后台任务已完成，正在继续处理"
```

### P1-2：后台通知 wake 写入展示文本

位置：

`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskWakeAdapter.java`

`dispatchIfStillIdle(...)` 中，当 `triggerSource=background_task` 且 `displayQuery` 为空时，用常量填充。

### P1-3：run summary 派生 runKind

位置：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ConversationHistoryReplayService.java`

在 `toRunSummary(...)` 中：

```text
runKind = BACKGROUND_WAKE_DISPLAY_QUERY.equals(run.getQueryText())
  ? "background_wake"
  : "user"
```

### P1-4：VO 和前端类型透传

位置：

- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/vo/ConversationRunSummaryRespVO.java`
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationHistoryController.java`
- `ui/src/services/agentConversation.ts`

统一增加 `runKind`。

验收：

- 后台 wake run 刷新后仍能被识别为新轮；
- 不改变数据库结构。

## P2：前端抽会话级 wake 事件

### P2-1：新增 session wake 事件

位置：

`ui/src/events/sessionEvents.ts`

新增 `SessionRunWakeDetail`、`dispatchSessionRunWake`、`subscribeSessionRunWake`。

### P2-2：主聊天区统一派发

位置：

`ui/src/components/ChatView/useConversationStream.ts`

在 `handleBackgroundRunWake` 中：

1. 保留现有 `chatList.push(wakeChat)`；
2. 追加 `dispatchSessionRunWake({...})`；
3. 重复 requestId 时不重复派发。

注意：`SessionComposer` 主动提交仍使用 `session-run-submitted`，不改成 wake 事件。

验收：

- 主聊天区行为不变；
- 右侧预览能收到同一 wake 事实。

## P3：右侧会话预览按新 run 追加

### P3-1：SessionTimelinePreview 订阅 wake

位置：

`ui/src/components/Dialogue/SessionTimelinePreview.tsx`

新增 effect：

```text
subscribeSessionRunWake(detail => {
  if (detail.sessionId !== sessionId) return;
  setPendingRun({
    requestId: detail.requestId,
    query: detail.query || "",
    backgroundWake: true,
  });
  reloadTimeline(detail.requestId);
  observeRun(detail.requestId);
})
```

### P3-2：AgentDetailPanel 订阅 wake

位置：

`ui/src/components/Dialogue/AgentDetailPanel.tsx`

对 `childSessionId` 使用完全相同的 wake 处理逻辑。

要求：

- 不做主/子分支；
- 不新增 `isRootSession` 之类字段；
- 只是 `sessionId` 不同。

### P3-3：pending run 携带 backgroundWake

位置：

- `ui/src/components/Dialogue/SessionTimelinePreview.tsx`
- `ui/src/components/Dialogue/AgentDetailPanel.tsx`
- `ui/src/utils/chat/sessionTimelineChat.ts`

把 pending run 类型扩展为：

```ts
{
  requestId: string;
  query: string;
  backgroundWake?: boolean;
}
```

`buildSessionTimelineRounds` 合成 run 时把 `backgroundWake` 传给 `buildSessionTimelineChat`。

### P3-4：history runKind 转成 backgroundWake

位置：

`ui/src/utils/chat/sessionTimelineChat.ts`

在 `buildSessionTimelineChat` 内：

```ts
backgroundWake = run.runKind === "background_wake"
```

这样刷新后仍能显示“后台任务已完成”。

### P3-5：保留旧 run，不覆盖

检查并测试 `useSessionTimeline`：

- `reload(pendingRequestId)` 只切换 `activeRequestId`，不清空 `runs`；
- `fetchHistory` 合并返回的新 run，不覆盖 timeline 内容；
- `buildSessionTimelineRounds` 按 requestId 去重；
- pending run 在真实历史到达后由真实 run 顶替，但不会改变 turn 顺序。

如果发现 `reload` 清空旧 `runs`，只允许重置“当前观察 run”，不得清空整个 `runs`。

验收：

- `req-1` 轨迹仍可见；
- `wake-1` 作为新 turn 出现在下面；
- 主会话与子会话表现一致。

## P4：架构约束与防分叉

### P4-1：会话级事件只写一次

约束：

- `run_wake` 在 `useConversationStream` 里只负责主聊天 chatList 和派发会话事件；
- 右侧预览只订阅会话事件，不直接解析 `run_wake`；
- `SessionComposer` 只派发用户提交事件，不派发 wake 事件。

### P4-2：会话轨迹统一入口

约束：

- 主/子预览都必须经过 `useSessionTimeline(sessionId)`；
- 主/子预览都必须经过 `buildSessionTimelineRounds({ sessionId, history, sources, pendingRun })`；
- 不得在 `AgentDetailPanel` 中复制一套 wake→turn 逻辑；
- 不得在 `SessionTimelinePreview` 中复制一套主会话专用分支。

### P4-3：wake 语义持久化

约束：

- 实时态的 `backgroundWake` 与刷新后的 `runKind=background_wake` 必须等价；
- 不允许只在临时 chat 对象里保存 wake 语义。

### P4-4：禁止替换式更新

代码评审规则：

禁止在收到 wake 后：

```ts
setRuns({ [newRequestId]: ... })
setPendingRun(...) // 清空旧 turns
```

必须保持：

```ts
setRuns(prev => ({ ...prev.runs, [newRequestId]: ... }))
```

### P4-5：把所有入口收敛到同一渲染栈

新增统一组件或 hook：

```text
SessionTimelineView(sessionId, placement)
```

其中 `placement` 只描述位置和容器能力：

```text
"main" | "right-panel" | "embedded-preview"
```

它内部固定使用：

```text
useSessionTimeline(sessionId)
  -> buildSessionTimelineRounds(...)
  -> groupChatsIntoTurns(...)
  -> mergeTurnChats(...)
  -> Dialogue
```

三个入口都只负责提供 `sessionId` 和外围 UI，不再各自维护一套轨迹投影。

### P4-6：主面板接入统一会话轨迹投影

主面板不再把 `chatList` 作为唯一轨迹真相源，而是：

1. 发送消息仍然走现有请求链路；
2. 请求成功后，把 `(sessionId, requestId)` 交给同一会话时间线控制器；
3. 主面板的轨迹渲染改为消费 `SessionTimelineView` 产出的 turns；
4. `useConversationStream` 只保留发送、停止、HITL、工作区联动等控制流职责；
5. 不再由 `useConversationStream` 直接拼装用于渲染的完整 turn 轨迹。

这一条是本计划从“修 wake bug”升级到“统一会话建模”的关键约束。

## P5：验证

### P5-1：前端定向测试

```powershell
cd ui
pnpm exec vitest run src/components/Dialogue/SessionTimelinePreview.test.tsx src/components/Dialogue/AgentDetailPanel.test.tsx src/components/ChatView/useConversationStream.test.ts src/utils/chat/sessionTimelineChat.test.ts src/events/sessionEvents.test.ts
```

### P5-2：前端全量

```powershell
pnpm exec tsc -b --pretty false
pnpm test
pnpm check:tokens
pnpm build
```

### P5-3：后端定向

```powershell
mvn -pl Cute-agent-domain test '-Dtest=ConversationHistoryReplayService...' -DskipTests=false
mvn -pl Cute-agent-case test '-Dtest=BackgroundTaskWakeAdapterTest,BackgroundTaskAutoContinuationApplicationServiceTest' -DskipTests=false
```

如果 `Cute-agent-case` 测试编译受工作区既存脏改动影响，只记录并跳过，不顺手修复。

### P5-4：差异检查

```powershell
git diff --check
```

---

## 6. 非目标

本计划不做：

- 不新增数据库列；
- 不改后台任务调度逻辑；
- 不改 Session Inbox 的通知投递模型；
- 不改会话树 UI 布局；
- 不清理工作区既存无关脏改动；
- 不提交、不推送。

---

## 7. 风险与控制

### 7.1 用 queryText 标记 runKind 不够结构化

风险：如果展示文本被改写，runKind 会失效。  
控制：使用单一常量，后端写入和派生都引用同一个常量；前端只消费派生后的 `runKind`。

### 7.2 重复 wake 导致重复轮次

风险：SSE 重连、页面刷新、pending run 与 history 同时到达可能重复。  
控制：所有追加都按 `requestId` 幂等；pending run 在 history 出现后让位，不重复渲染。

### 7.3 主聊天区和预览同时刷新导致重复请求

风险：`reload` 和 history fetch 可能并发。  
控制：沿用 `useSessionTimeline` 的 `attemptedRunsRef` / `loadingRunsRef`，只对同一 requestId 补一次 replay。

### 7.4 子会话 wake 语义丢失

风险：子会话 `runKind` 和主会话走不同 VO。  
控制：`ConversationRunSummary` 是唯一摘要模型，主/子都从历史接口读它。

---

## 8. 最终验收标准

1. 后台任务完成后，主聊天区仍追加新 wake run；
2. 右侧主会话预览能看到旧 run 轨迹 + “后台任务已完成” + 新 run 轨迹；
3. 右侧子会话预览表现一致；
4. 刷新页面后，wake run 仍独立成轮；
5. wake run 不再替换或吞掉上一轮最终回复；
6. 主/子会话共用 `useSessionTimeline`、`buildSessionTimelineRounds`、wake 事件；
7. 实时 `backgroundWake` 与刷新后 `runKind=background_wake` 等价；
8. 相关测试、类型检查、token 检查、构建通过；
9. 不提交、不推送，不清理无关脏改动。

补充验收：

11. 同一个 sessionId 从左侧会话列表、左侧会话树、右侧工作区预览三个入口打开，轨迹结构一致；
12. 主面板与右侧预览共用同一套 sessionId 订阅、run 追加、历史投影、turn 分组和 Dialogue 渲染逻辑；
13. 主会话与子会话除标题、位置、外围操作外，不使用独立的轨迹渲染分支。
14. 主会话正常但子 Agent 预览异常、会话树展开到左侧又异常的同类问题，必须被归入“共享渲染栈回归”而不是分别打补丁；
15. 新增任何事件语义时，只需改共享语义层和共享投影层，不需要在主面板、右侧预览、子 Agent 预览各改一遍。
