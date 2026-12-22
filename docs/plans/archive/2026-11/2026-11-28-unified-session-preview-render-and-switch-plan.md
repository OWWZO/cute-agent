# 统一会话预览渲染、下钻与切换保留修复计划

> 2026-12-22 计划审计确认已完成，归档。

日期：2026-11-28  
范围：`D:\Java Code\ai-agent\Cute-agent`  
状态：已实施并验证  
优先级：P0

## 1. 背景与目标

当前同一个 Agent 会话可以从三个入口打开：

1. 左侧会话列表 / 会话树进入主聊天区；
2. 右侧工作区进入“会话轨迹”预览；
3. 点击 Agent 派发卡进入右侧 Agent 预览并继续下钻。

三个入口虽然最终都渲染 `Dialogue`，但运行态、历史加载、点击回调和会话切换仍有分叉，造成：

- 右侧会话预览只有“工作中 X 分钟”，没有主界面使用的品牌球体；
- 右侧会话轨迹里的 Agent 卡没有 `onOpenAgent`，点击后无反应；
- 左侧打开子会话时轨迹先出现，随后被摘要壳覆盖而消失；
- 主会话、子会话、右侧会话预览的实时与历史行为不一致。

本次目标不是继续给子 Agent 加特殊分支，而是统一建模为会话：

```text
sessionId
  -> history summary / canonical timeline / live run
  -> session-level timeline view
  -> buildSessionTimelineRounds
  -> groupChatsIntoTurns
  -> Dialogue
```

入口差异只保留展示位置、发送权限、会话树入口和 Agent 身份来源；轨迹加载、投影、运行态、回放、渲染和交互统一复用。

## 2. 根因确认

### 2.1 运行球体缺失

`ui/src/components/Dialogue/index.tsx` 的普通运行态只渲染 `TurnWorkStatus`。`ui/src/components/Dialogue/TurnWorkStatus.tsx` 只显示工作时长，没有使用 `AnimatedOrb`。

品牌球体只出现在：

- `ui/src/components/Dialogue/RunPresenceBar.tsx`；
- `ui/src/components/chat/AnimatedOrb.tsx`；
- `ui/src/components/Dialogue/ThinkingMessage.tsx`。

结论：这是共享运行态组件漏接品牌球体，不是右侧面板的 CSS 问题。

### 2.2 右侧会话轨迹点击 Agent 卡无反应

`ui/src/components/Dialogue/SessionTimelinePreview.tsx` 当前传给 `Dialogue` 的只有 `chat`、回放加载函数和回放状态，没有传 `onOpenAgent`。

`ui/src/components/Dialogue/tools/SubAgentToolCall.tsx` 的行为是：

```text
有 onOpenAgent -> 打开 Agent 预览
没有 onOpenAgent -> 尝试 changeActiveChat
```

右侧会话轨迹同时没有可用的 `changeActiveChat`，所以点击卡片没有有效动作。之前修复的 `AgentDetailPanel` 下钻不覆盖这个入口。

### 2.3 左侧轨迹先出现后消失

左侧会话切换经过：

```text
Home.handleSelectRecentSession
  -> getSessionBootstrap(includeReplays=false)
  -> hydrateConversationFromSummaryPage
  -> setCurrentConversation
```

`hydrateConversationFromSummaryPage` 只生成轻量 summary shell，不含完整 `timelineItems / replayFrames`。如果本地已有同一 `requestId` 的实时轨迹，后续直接用 summary shell 替换，就会清空 `tasks / timeline / response / conclusion`，形成“出现后消失”。

### 2.4 主会话与右侧预览仍是两条生命周期

主区：

```text
Home -> bootstrap -> currentConversation -> useConversationStream -> ChatView -> Dialogue
```

右侧会话预览：

```text
SessionTimelinePreview -> useSessionTimelineView -> buildSessionTimelineRounds -> Dialogue
```

右侧 Agent 预览：

```text
AgentDetailPanel -> useSessionTimelineView(childSessionId) -> turns -> Dialogue
```

右侧两条链已经共享部分投影，但主区切换还单独维护摘要壳、实时跟随、回放合并和本地快照，因此同一 `sessionId` 的行为仍可能分叉。

## 3. 设计约束

### 3.1 统一会话模型

主 Agent 和子 Agent 都按以下模型处理：

```ts
SessionView = {
  sessionId: string;
  runs: ConversationRunSummary[];
  timelineSources: Record<string, SessionRunTimelineSource>;
  turns: Array<{ key: string; chat: CHAT.ChatItem }>;
}
```

### 3.2 共享运行态

运行中统一由 `TurnWorkStatus` 表达：

```text
TurnWorkStatus -> AnimatedOrb + 工作中 X 分钟
```

不在 `SessionTimelinePreview` 或 `AgentDetailPanel` 复制专属加载组件。

### 3.3 共享点击上下文

所有 Agent 卡入口必须传：

```text
onOpenAgent(task, 当前卡所在的 turn.chat)
```

不能传外层宿主 chat、上一轮 chat 或 fallback chat。

### 3.4 摘要不能覆盖事实轨迹

summary 只能补充标题、状态、时间、query、run 顺序、分页游标和模型元数据。若同一 `sessionId + requestId` 的本地 ChatItem 已有 `tasks / timeline / response / conclusion`，必须保留事实内容。

### 3.5 实时与重建同构

```text
live timeline / canonical timelineItems / legacy replayFrames
  -> 同一事件 envelope
  -> 同一 timeline projection
  -> 同一 ChatItem
  -> 同一 Dialogue
```

不从 observation 文本猜身份，不为子 Agent 重建另一套渲染链。

## 4. 分阶段实施

### P0：先写回归测试

#### P0-1 运行态品牌球体

新增或补充 `ui/src/components/Dialogue/TurnWorkStatus.test.tsx`：

- 有 `startedAt` 时渲染运行态、球体稳定标识和时长文字；
- 没有 `startedAt` 时不渲染；
- 完成态、失败态、等待用户输入态不误显示运行球体。

#### P0-2 右侧会话预览 Agent 点击

补充 `ui/src/components/Dialogue/SessionTimelinePreview.test.tsx`：

- 带 Agent 卡的 `turn.chat` 能接收到 `onOpenAgent`；
- 点击最终把当前 task 和当前 `turn.chat` 交给统一打开函数；
- 打开的子会话身份与主入口一致；
- 若 Node 测试环境不适合 DOM，抽取纯函数测试 props 透传，不跳过该契约。

#### P0-3 左侧切换保留轨迹

补充 `ui/src/utils/conversationHistory.test.ts`，必要时新增 `ui/src/pages/Home/sessionSwitchMerge.test.ts`：

- 本地完整 ChatItem + 远端 summary 合并后仍保留任务、时间线、回复和结论；
- 远端新增 requestId 正常追加 summary shell；
- 同 requestId 的 summary 不清空运行态；
- 快速切换时旧请求结果不能覆盖当前 session；
- 合并操作幂等。

#### P0-4 三入口一致性

使用同一份 canonical timeline，比较主区、SessionTimelinePreview、AgentDetailPanel 的：

```text
requestId / toolCallId / childSessionId / childRequestId
任务顺序 / 运行状态 / 结论
```

### P1：统一运行态

修改 `ui/src/components/Dialogue/TurnWorkStatus.tsx`：

- 复用 `AnimatedOrb`，不复制 CSS；
- 保留现有时长计算和每秒刷新；
- 添加稳定 `data-testid` 或 aria 语义；
- 固定紧凑尺寸，避免右侧窄面板布局跳动；
- 遵守已有 reduced-motion 规则。

### P2：接通右侧会话预览下钻

修改 `ui/src/components/Dialogue/SessionTimelinePreview.tsx`：

- 增加并复用 `Dialogue` 的 `onOpenAgent` 类型；
- 按每个 `turn` 向 `Dialogue` 透传统一回调；
- 工具文件、任务切换等回调如果需要传入，也必须以 `turn.chat` 为上下文。

修改 `ui/src/components/ChatView/index.tsx` 的 `renderSessionTab`：

- 传入已有 `openAgentPanel`、`openToolDiffPanel`、`onOpenTaskFiles`；
- `sourceSessionId / sourceRequestId / toolCallId` 来自当前 turn 和结构化身份；
- 继续使用上一计划的 `resolveAgentPreviewIdentity()`；
- 不恢复旧工作区 Tab 语义。

验证完整链路：

```text
SessionTimelinePreview -> Agent card -> openAgentPanel
  -> AgentDetailPanel -> nested Dialogue -> openAgentPanel
```

### P3：修复左侧切换覆盖

在 `ui/src/utils/conversationHistory.ts` 增加纯合并函数，例如：

```ts
mergeConversationSummaryPreservingTrace(existing, summary)
```

规则：

1. 精确按 `sessionId + requestId` 合并；
2. 同 requestId 远端只补元数据，本地事实字段优先；
3. 远端独有 requestId 创建 summary shell；
4. 本地独有但属于当前 session 的非临时 run 保留；
5. 顺序采用远端 run 顺序；
6. 不跨 session 猜测，不按数组位置合并；
7. 结果幂等。

修改 `ui/src/pages/Home/index.tsx` 的 `handleSelectRecentSession`：

```text
检查 selectionVersion
  -> 检查当前 sessionId
  -> 合并 summary 与本地快照
  -> 保留已加载完整轨迹
  -> 应用 HITL / sessionTasks 元数据
```

同一规则还要覆盖近期会话、会话树、外部渠道刷新、后台唤醒和历史分页。保留现有旧请求防覆盖、输入草稿、文件状态、分页游标和运行中跟随流。

`mergeRunReplayIntoConversation` 继续只负责目标 run 的回放补全；summary 合并不能退化成 replay replacement。

### P4：扩大统一时间线视图

评估主聊天区共享：

```text
buildSessionTimelineRounds
groupChatsIntoTurns
mergeTurnChats
```

主区仍保留 `useConversationStream` 的发送、停止和 SSE 控制，但历史回放、会话切换和 ChatItem 投影必须复用会话级投影规则。

抽取 `hasRenderableSessionTrace(chat)`，统一检查：

```text
tasks / multiAgent.tasks / timeline / response / conclusion / replayAvailable
```

统一状态规则：RUNNING 显示运行球体并默认展开；WAITING_INPUT 保留 HITL；SUCCESS 显示结论或可展开回放；FAILED / STOPPED 保留过程；回放加载中不替换已有实时轨迹。

### P5：身份契约回归

验证主 Agent 卡、右侧会话轨迹 Agent 卡、Agent 预览内嵌套卡和会话树节点打开同一子会话时，以下字段一致：

```text
childSessionId
childRequestId
toolCallId
sourceSessionId
sourceRequestId
```

同一事件分别经过 `applyAgentEventToChat`、`applyTimelineFrameToChat`、`applyTimelineSourcesToChat` 后，`resolveSubAgentDisplay` 读到的身份、状态和顺序必须一致。

## 5. 验证与验收

### 5.1 定向验证

```powershell
cd ui
pnpm exec vitest run `
  src/components/Dialogue/TurnWorkStatus.test.tsx `
  src/components/Dialogue/SessionTimelinePreview.test.tsx `
  src/components/Dialogue/AgentDetailPanel.test.tsx `
  src/utils/conversationHistory.test.ts `
  src/utils/chat/sessionTimelineChat.test.ts `
  src/utils/chat/agentEventContract.test.ts `
  src/utils/chat/agentEventProjection.test.ts `
  src/utils/chat/timelineFrameProjection.test.ts `
  src/utils/chat/agentPreviewIdentity.test.ts
```

### 5.2 全量验证

```powershell
cd ui
pnpm exec tsc -b --pretty false
pnpm test
pnpm check:tokens
pnpm build
```

### 5.3 手工验收

1. 主会话运行中显示球体和工作时长；
2. 右侧会话轨迹运行中显示同样的球体和时长；
3. 右侧会话轨迹点击 Agent 卡能打开 Agent 预览；
4. Agent 预览继续点击下一层卡能稳定下钻；
5. 左侧点击根会话或子会话后轨迹不消失；
6. 快速切换会话时旧请求不污染当前会话；
7. 刷新后历史轨迹与实时打开结果一致；
8. 后台任务完成后旧 run 保留，新 run 追加；
9. 真正无轨迹的会话才显示空态。

## 6. 成功标准、非目标与风险

成功标准：

- 所有会话入口共享同一运行态球体、时长、轨迹和回放逻辑；
- 右侧会话预览 Agent 卡可点击并能继续下钻；
- 左侧会话切换不会清空已有完整轨迹；
- 实时、canonical timeline 和旧 replayFrames 行为一致；
- 定向测试、全量测试、类型检查、token 检查、构建和 `git diff --check` 通过。

非目标：

- 不从 observation 自由文本猜 `childSessionId`；
- 不修改 Agent 调度、子会话创建和会话树后端接口；
- 不新增第三套子 Agent 渲染组件；
- 不改变后台任务追加新 run 的语义；
- 不清理工作区已有无关改动；
- 不提交、不推送。

风险控制：

- 摘要覆盖事实：只按精确 sessionId + requestId 合并，事实字段已有内容优先；
- 回调重复开 tab：复用现有 `openAgentPanel` 与 toolCallId 幂等规则；
- 异步乱序：保留 sessionId + selectionVersion 检查；
- 全量测试并行超时：先跑定向，失败文件单独重跑，不提高全局超时掩盖问题。

## 7. 预计修改范围与顺序

主要文件：

- `ui/src/components/Dialogue/TurnWorkStatus.tsx`
- `ui/src/components/Dialogue/SessionTimelinePreview.tsx`
- `ui/src/components/Dialogue/AgentDetailPanel.tsx`
- `ui/src/components/ChatView/index.tsx`
- `ui/src/utils/conversationHistory.ts`
- `ui/src/pages/Home/index.tsx`

主要测试：

- `ui/src/components/Dialogue/TurnWorkStatus.test.tsx`
- `ui/src/components/Dialogue/SessionTimelinePreview.test.tsx`
- `ui/src/components/Dialogue/AgentDetailPanel.test.tsx`
- `ui/src/utils/conversationHistory.test.ts`
- `ui/src/utils/chat/sessionTimelineChat.test.ts`
- 必要时新增 `ui/src/pages/Home/sessionSwitchMerge.test.ts`

实施顺序：

```text
P0 回归测试
  -> P1 共享运行态球体
  -> P2 右侧会话预览 Agent 下钻
  -> P3 摘要合并保护完整轨迹
  -> P4 主/子会话时间线投影统一
  -> P5 身份回归
  -> 全量验证与手工验收
```

每阶段先跑对应定向测试，再进入下一阶段；失败先判断是否由本计划引入，不修改无关代码。

## 10. 实施验证记录

- 定向测试：10 个测试文件、114 项通过；覆盖运行态、会话预览、Agent 预览、summary 合并、sessionBootstrap、sessionTimelineChat 与身份契约。
- 全量测试：`pnpm test`，232 个测试文件、2076 项通过。
- 类型检查：`pnpm exec tsc -b --pretty false` 通过。
- 设计 token：`pnpm check:tokens` 通过，472 个文件无违规。
- 生产构建：`pnpm build` 通过；仅有仓库既存大 chunk 警告。
- 差异检查：`git diff --check` 通过。

复审前补充实现：

- `mergeConversationSummaryPreservingTrace()` 增加跨 session 防护与回放元数据保留；
- 会话切换、外部渠道刷新、历史分页统一使用 summary-preserving 合并；
- `hydrateSessionWithRunningReplay()` 从只补最后/运行 turn 改为补齐整会话所有非 RUNNING 的待回放 run；
- 主区 `visibleChatList` 使用共享 `hasRenderableSessionTrace()` 判定；
- 跨入口身份快照通过 `buildAgentPreviewIdentity()` 统一生成，并加入一致性测试；
- 补入跨 session、幂等、整会话回放和共享身份快照测试。
