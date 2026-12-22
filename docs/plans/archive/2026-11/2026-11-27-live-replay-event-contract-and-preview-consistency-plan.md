# 实时链路与回放重建链路事件契约统一修复计划

> 2026-12-22 核查确认已实现/已被后续重构覆盖（文档状态未回填），归档。

日期：2026-11-27  
范围：`D:\Java Code\ai-agent\Cute-agent`  
状态：待实施  
优先级：P0  
目标问题：子 Agent 预览下钻、会话树根节点预览、实时与刷新回放行为分叉、右侧会话轨迹预览可发送消息

## 1. 背景

当前项目反复出现一类问题：实时链路看起来正常，但刷新、打开历史预览、从预览面板继续下钻时，界面拿不到完整事件信息，于是出现：

- 子 Agent 已经实际运行，但从父 Agent 预览面板里的派发卡点进去，右侧只显示“正在建立子会话…”；
- 会话树中点击最上面的根 Agent / 主会话节点，右侧也显示“正在建立子会话…”；
- 从会话树节点点子 Agent 预览可以打开，因为树接口直接提供了真实 `sessionId`；
- 从预览面板里的派发卡点不开，因为该入口依赖 `toolCallId` 回找卡片，而不是直接携带 `childSessionId/childRequestId`；
- 实时链路里某些字段齐全，但回放重建后字段缺失，导致同一条历史会话在不同入口表现不同。

这些问题不是单点 UI bug，而是同一类架构问题：

> 实时链路和回放重建链路没有共享一个稳定的、前端可消费的事件数据契约；同时会话树节点和 Agent 派发卡被错误地塞进了同一个子 Agent 详情入口。

## 2. 已确认决策

以下决策已经通过 grilling 明确：

1. 按根因方案实施，而不是局部补丁；分阶段验收。
2. 前端新逻辑只消费规范化事件 envelope；顶层 `resultMap` / 兼容字段只给旧逻辑兜底。
3. 历史数据如果确实没有 `childSessionId/childRequestId`，显示“历史身份缺失”，不猜测、不拿父会话 ID 兜底。
4. 右侧 tab 身份从单一 `toolCallId` 扩展为完整 `AgentPreviewIdentity`。
5. 新增会话轨迹预览能力；会话树节点不再进入 `AgentDetailPanel`。
6. 右侧目录语义从“子智能体目录”改成“会话树 / 会话目录”；所有会话节点都能点。
7. 会话树节点全部按 `sessionId` 打开会话轨迹。
8. Agent 派发卡仍按 `childSessionId/childRequestId` 打开。
9. 右侧会话轨迹预览必须可发消息，不是只读。
10. 右侧输入消息发到当前打开的 `sessionId`，包括根节点主会话。
11. 如果从右侧给根节点主会话发消息，主聊天区需要同步刷新。
12. 如果从右侧给子会话发消息，会话树状态需要刷新，但不清空右侧预览、不跳走当前节点。
13. 输入框组件泛化：`SubAgentSessionComposer` 改造成 `SessionComposer`，文案改成“在这个会话里继续对话…”。
14. 旧工作区 tab 不兼容、不迁移。
15. 点击会话树节点后，每个 `sessionId` 开一个独立会话轨迹 tab；key 为 `session:<sessionId>`。
16. 内部类型也从 `agent-directory` 系列改成 `session-tree` 系列。
17. `subagent_start/end` 写父卡字段只是兼容层，不是新架构事实源。
18. `AgentDetailPanel` 内输入框保留。
19. 用 `window CustomEvent` 做轻量刷新通知，`session-run-submitted` 携带 `sessionId/requestId/source`。
20. 先写契约测试，允许短期红，但不能把红测试留到阶段交付；P0 内必须修到绿。

## 3. 根因判断

### 3.1 派发时确实已经有子会话 ID

后端创建子 Agent 时会确定性生成：

- `agentId`
- `childSessionId`
- `childRequestId`
- `parentToolUseId`
- `rootSessionId`

例如 `BackgroundSubAgentExecutor` 在创建后台子 Agent 时已经计算并写入 `childSessionId/childRequestId`。

所以问题不是“派发时没有 ID”，而是这些身份字段经过多层传递后，未必能稳定到达最终打开预览面板的那张卡。

### 3.2 后端已经有共享投影入口，但字段契约没有被约束

当前后端实时与回放都在调用同一个投影函数：

- 实时：`AgentTimelineFrameEnricher`
- 回放：`ConversationHistoryReplayService.buildTimelineItems`
- 共享投影：`TimelineItemProjection.projectEvent(...)`

这是正确方向，但目前只共享了“生成时间线项”的函数，没有明确约束：

- 哪些字段是 UI 必须消费的身份字段；
- 这些字段必须出现在 `payload.eventData` 的哪一层；
- 实时帧与回放帧的关键字段必须一致；
- 后续改写是否允许删除或裁剪这些字段。

因此只要某条链路补字段、另一条链路没补，实时与刷新后就会分叉。

### 3.3 前端仍有两套“应用事件到 ChatItem”的路径

当前前端存在两条路径：

1. 实时 SSE：
   - `combineData(eventData, chat)`
   - `applySubAgentLifecycle(...)`
   - `handleSubAgentProgressMessage(...)`

2. 回放重建：
   - `timelineItems -> replayFrames`
   - `timelineItemsToReplayFrames(...)`
   - `detachExternalParentTags(...)`
   - `withFrameStatusFallback(...)`
   - `combineData(projected, chat)`

虽然两边最终都调用 `combineData`，但中间存在多个独立改写点。每个改写点单独看都合理，但叠加后会导致实时与重建行为不一致。

### 3.4 右侧预览 tab 只保存了 `toolCallId`

当前右侧 tab 打开子 Agent 详情时，核心身份是 `toolCallId`。渲染时再按 `toolCallId` 回到主会话 `conversation.chatList` 里找卡片。

这在“主聊天时间线里点 Agent 卡”时大体可用，但在“子 Agent 预览面板里点嵌套派发卡”时不可靠：

- 被点击卡片来自子会话预览，不一定存在于主会话 `chatList`；
- 二次投影出来的卡片可能是副本，身份字段可能不完整；
- 即使卡片显示正常，也可能只剩展示字段，没有 `childSessionId`。

因此预览面板拿不到真实子会话 ID，就会误判为“正在建立子会话”。

### 3.5 会话树根节点本来就不是子 Agent

会话树根节点是主会话，它没有 `childSessionId` 是正常现象。

之前把根节点包装成 `ConversationSession` 预览任务，但最终仍进入 `AgentDetailPanel`。`AgentDetailPanel` 只认 `childSessionId`，所以根节点仍然会走“正在建立子会话”分支。

根问题不是“给根节点补一个特殊字段”，而是“会话树节点”和“Agent 派发卡”不应该共用同一个子 Agent 详情入口。

## 4. 修复目标

### 4.1 总目标

建立一个统一的 UI 事件契约，使实时链路和回放重建链路在前端消费层看到的是同一种事件：

> 同一个 Agent 事件，无论来自实时 SSE、历史回放、会话树预览，还是预览面板下钻，都必须携带一致的身份字段与状态字段。

同时把右侧工作区的语义拆清楚：

- **会话树**：展示根 + 全部子会话节点；
- **会话轨迹预览**：按 `sessionId` 打开任意会话，可查看、可发消息；
- **Agent 派发卡详情**：按 `childSessionId/childRequestId` 打开派发产生的子会话，可查看、可发消息。

### 4.2 具体验收目标

1. 从父 Agent 预览面板点击嵌套派发卡，能打开对应子 Agent 的真实轨迹。
2. 从会话树点击根节点，能打开主会话完整轨迹，不再显示“正在建立子会话…”。
3. 从会话树点击任意子节点，能打开对应子会话轨迹。
4. 会话树节点打开的右侧面板显示会话级信息，而不是“子智能体”。
5. 会话轨迹预览可以直接发消息到当前打开的 `sessionId`。
6. 右侧给主会话发消息后，主聊天区同步刷新。
7. 右侧给子会话发消息后，会话树状态刷新，但右侧预览不被清空或跳走。
8. 实时打开一个 Agent 预览与刷新后从回放重建同一个预览，关键身份字段一致。
9. 若 `childSessionId` 已存在，界面不得再显示“正在建立子会话…”。
10. 若 `childSessionId` 确实不存在，显示“历史身份缺失”，不猜、不兜父会话。

## 5. 非目标

本计划不处理以下事项：

- 不改变 Agent 调度、执行、并发、深度、quota 等后端运行语义；
- 不新增数据库表，不引入第二套内容源；
- 不重写会话树画布布局；
- 不调整设计 token、视觉样式、动效体系；
- 不兼容旧工作区 tab；
- 不顺手清理工作区中已有的大量无关改动；
- 不执行 `git commit`、`git push`。

## 6. 架构原则

### 6.1 一个事实源

Execution Ledger 仍是唯一执行事实源。  
Timeline item 是账本事实的投影目录，不是第二套内容源。

### 6.2 一个投影函数

实时帧与回放帧必须共用同一个后端投影函数：

```text
TimelineItemProjection.projectEvent(...)
```

任何 UI 关键字段的解析、归一化、补齐，只允许发生在这个共享投影层或其明确调用的 helper 中。

### 6.3 一个事件契约

定义稳定的 `AgentUIEventEnvelope`，作为后端投影产物和前端消费入口之间的契约。

关键字段包括但不限于：

```text
eventId
runId
sessionId
itemId
parentItemId
agentId
kind
status / itemStatus
messageType
toolCallId
parentToolUseId
subAgentId
subAgentType
childSessionId
childRequestId
delta / responseAll
payload.eventData
```

其中 `childSessionId`、`childRequestId`、`parentToolUseId` 是防止预览下钻丢失身份的关键字段。

### 6.4 一个前端入口

实时事件和回放事件最终必须落到同一个前端函数：

```ts
applyAgentEventToChat(chat, event)
```

禁止在实时链路和回放链路分别维护不同的字段补丁。

### 6.5 预览身份不能只靠 `toolCallId`

右侧工作区 tab 必须保存完整预览身份：

```ts
type AgentPreviewIdentity = {
  previewKind: "agent" | "session";
  sourceSessionId?: string;
  sourceRequestId?: string;
  toolCallId?: string;
  childSessionId?: string;
  childRequestId?: string;
  sessionId?: string;
};
```

打开 tab 时优先使用身份字段，不再只靠 `toolCallId` 回找卡片。

### 6.6 会话节点与派发卡片分离

- 会话树节点：按 `sessionId` 打开会话轨迹；
- Agent 派发卡：按 `childSessionId/childRequestId` 打开子 Agent 轨迹；
- 两者共享底层 `SessionTimelinePreview`，但不得共用“猜子会话 ID”的逻辑。

### 6.7 会话轨迹预览可发消息

会话轨迹预览不是只读。  
它必须能发消息到当前 `sessionId`，并复用 / 泛化现有 `SubAgentSessionComposer` 的提交与恢复能力。

### 6.8 旧 tab 不做兼容

旧工作区 tab（`agent-directory`、只有 `toolCallId` 的旧 agent tab）不迁移、不兼容。  
这次可以直接切换内部类型和 key，避免长期背着旧语义。

## 7. 当前工作区注意事项

工作区已有大量未提交改动。实施前必须：

1. 先运行 `git status --short`，记录当前文件状态；
2. 不顺手 revert、stash、commit、push 用户原有改动；
3. 本计划涉及的文件只允许按任务清单修改；
4. 前一轮临时方案 `ui/src/utils/chat/sessionPreviewTask.ts` 必须移除，不能保留“伪 Agent 卡”语义；
5. 旧的 `resolveHostChildSessionId(tool.children)` 必须移除，不再从 `tool.children` 猜宿主会话。

## 8. 分阶段实施计划

## P0：契约测试先行

目标：先把“实时与回放关键字段必须一致”写成测试，确认当前分叉点，并在 P0 内修到绿。

### P0-1：定义 UI 关键字段清单

位置：

- 本文件
- `ui/src/types/timeline.ts`

动作：

- 明确身份字段、状态字段、内容字段；
- 明确哪些字段必须来自 `payload.eventData`；
- 明确哪些字段可从目录读取但不得覆盖身份字段；
- 新增 `AgentUIEventEnvelope` 类型定义。

验收：

- 字段清单写入本计划；
- 类型定义存在并通过编译。

### P0-2：后端 live/replay 等价性测试

位置：

- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/timeline/TimelineItemProjectionContractTest.java`

动作：

构造同一组事件样例：

- `tool_call` Agent 派发；
- `subagent_start`；
- `subagent_progress`；
- `subagent_end`；
- `tool_result`；
- 失败 / 停止 / 超时终态；
- 嵌套子 Agent 派发。

对每个样例断言：

- live projection 与 replay projection 的 `payload.eventData` 中关键字段一致；
- `childSessionId`、`childRequestId`、`parentToolUseId`、`subAgentId` 不被裁剪；
- `itemId`、`runId`、`sessionId`、`parentItemId` 稳定。

验收：

- 测试应先暴露当前不一致字段；
- P1 完成后全部通过。

### P0-3：前端归一化契约测试

位置：

- `ui/src/utils/chat/agentEventContract.test.ts`

动作：

- 定义 `normalizeAgentUiEvent(input)`；
- 对 live event 与 replay frame 两种输入做归一化；
- 断言输出结构一致；
- 断言缺失 `childSessionId` 时不会被错误补齐到其他会话。

验收：

- live/replay 样例归一化后关键字段完全一致；
- 不存在的身份字段不会被猜测或伪造。

## P1：后端建立统一事件信封

目标：让实时和回放都从同一个完整 envelope 出发。

### P1-1：在 `TimelineItemProjection` 中抽取归一化函数

位置：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/timeline/TimelineItemProjection.java`

动作：

新增：

```java
public static Map<String, Object> normalizeUiEvent(Map<String, Object> eventData)
```

职责：

- 从顶层 `resultMap` 和嵌套 `resultMap` 中读取身份字段；
- 补齐到契约规定的固定位置；
- 不删除原始字段；
- 不猜测不存在的 `childSessionId`；
- 保持旧字段兼容。

验收：

- `projectEvent(...)` 的 `payload.eventData` 始终来自 `normalizeUiEvent(...)`；
- P0-2 后端契约测试通过。

### P1-2：回放链路不得裁剪 payload 身份字段

位置：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ConversationHistoryReplayService.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/TimelineFactAssembler.java`

动作：

- `detachParentOutsideRun(...)` 只允许修正目录字段 `parentItemId`，不得改 `payload.eventData` 身份字段；
- `TimelineFactAssembler.enrich(...)` 只允许补缺失事实，不得用空 `eventData` 覆盖已有完整 payload；
- 所有回放增强后再次验证关键字段仍存在。

验收：

- 回放 timeline item 的关键字段与 live frame 一致；
- 老数据缺字段时保持缺字段语义，不伪造。

### P1-3：实时兼容字段改为兼容层

位置：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/handler/BaseAgentStreamEventHandler.java`

动作：

- 保留 `appendSubAgentNestingTags(...)` 对旧前端字段的兼容拷贝；
- 在注释和测试中明确：这些字段是兼容层，真正 UI 契约来自 `TimelineItemProjection` 的 envelope；
- 新增测试确认 envelope 与顶层兼容字段一致。

验收：

- 旧 SSE 消费不被破坏；
- 新 UI 契约字段在实时帧中完整存在。

## P2：前端统一事件应用入口

目标：实时和回放不再各自做字段补丁。

### P2-1：新增事件契约类型和归一化函数

位置：

- `ui/src/types/timeline.ts`
- `ui/src/utils/chat/agentEventContract.ts`

动作：

新增：

```ts
export type AgentUIEventEnvelope = { ... }

export function normalizeAgentUiEvent(input: {
  eventData?: MESSAGE.EventData;
  frame?: ConversationReplayFrame;
  item?: AgentTimelineItem;
}): AgentUIEventEnvelope
```

归一化职责：

- 读取顶层与嵌套 `resultMap`；
- 统一 `status/itemStatus`；
- 统一 `childSessionId/childRequestId`；
- 统一 `parentToolUseId/toolCallId/subAgentId`；
- 统一内容文本；
- 保留 source 信息用于调试，但不参与 UI 行为分支。

验收：

- P0-3 测试通过。

### P2-2：新增统一 `applyAgentEventToChat`

位置：

- `ui/src/utils/chat/agentEventProjection.ts`

动作：

把当前分散逻辑收敛到统一入口：

- `combineData(...)`
- `applySubAgentLifecycle(...)`
- `handleSubAgentProgressMessage(...)`
- `withFrameStatusFallback(...)`

函数职责：

```ts
applyAgentEventToChat(chat, envelope, options)
```

要求：

- 实时与回放都调用它；
- 不再根据来源决定是否补身份字段；
- 只在事件契约层处理字段补丁；
- 保持幂等与顺序稳定。

验收：

- `timelineFrameProjection.ts` 改为调用统一入口；
- 实时事件应用处改为调用统一入口；
- 现有 chat 投影测试不回归。

### P2-3：回放链路移除专属字段补丁

位置：

- `ui/src/utils/chat/timelineProjection.ts`
- `ui/src/utils/chat/timelineFrameProjection.ts`

动作：

- `detachExternalParentTags` 只处理跨会话父链，不处理身份；
- `withFrameStatusFallback` 只做状态降级，不补身份；
- 所有身份补丁交给 `normalizeAgentUiEvent`。

验收：

- 回放与实时卡片字段一致；
- 旧 failed/stopped 状态测试仍通过。

## P3：右侧预览保存完整身份

目标：预览面板不再只靠 `toolCallId` 回找卡片。

### P3-1：定义 `AgentPreviewIdentity`

位置：

- `ui/src/components/ActionView/workspaceFiles.ts`

动作：

新增：

```ts
type AgentPreviewIdentity = {
  previewKind: "agent" | "session";
  sourceSessionId?: string;
  sourceRequestId?: string;
  toolCallId?: string;
  childSessionId?: string;
  childRequestId?: string;
  sessionId?: string;
};
```

验收：

- 类型定义存在；
- `WorkspaceAgentTab` 和新的会话轨迹 tab 都能承载身份。

### P3-2：扩展 `WorkspaceAgentTab`

位置：

- `ui/src/components/ActionView/workspaceFiles.ts`
- `ui/src/components/ActionView/ActionView.tsx`

动作：

- `WorkspaceAgentTab` 增加 `previewIdentity?: AgentPreviewIdentity`；
- 打开 tab 时把点击当下的完整身份写入；
- 旧 tab 不兼容，不迁移。

验收：

- 新打开的 tab 自带 `childSessionId/childRequestId`；
- 代码中不存在旧 tab 迁移逻辑。

### P3-3：`openAgentPanel` 接受身份参数

位置：

- `ui/src/components/ChatView/index.tsx`

动作：

- `openAgentPanel(task, chat, identity?)`；
- 点击派发卡时显式传身份；
- 从 roster 点开时也显式传 `childSessionId/childRequestId`；
- 自动跟随打开时同样构造身份。

验收：

- 预览 tab 不再依赖重新找卡才能获得 child 身份；
- fallback card 即使不完整，也能靠身份打开。

### P3-4：`renderAgentTab` 按身份解析

位置：

- `ui/src/components/ChatView/index.tsx`

动作：

解析优先级：

1. `previewIdentity.childSessionId`
2. 实时卡中的 `childSessionId`
3. fallback tool

不得使用 `tool.children` 猜宿主子会话 ID；不做旧 tab 兼容回找。

验收：

- 嵌套派发卡点击后可以打开正确子会话；
- 身份缺失时显示明确错误，不猜。

## P4：会话树语义改为会话目录，并新增会话轨迹预览

目标：解决根节点“正在建立子会话”，并支持任意会话节点发消息。

### P4-1：/internal tab 类型与文案改名

位置：

- `ui/src/components/ActionView/workspaceFiles.ts`
- `ui/src/components/ActionView/ActionView.tsx`
- `ui/src/components/ActionView/workspaceTabDisplay.ts`
- `ui/src/components/ActionView/workspaceTabDisplay.test.ts`
- `ui/src/components/Dialogue/SubAgentDirectoryPanel.tsx`
- `ui/src/components/Dialogue/SubAgentDirectoryPanel.test.tsx`
- `ui/src/components/ChatView/SubAgentsPanel.tsx`
- `ui/src/components/ChatView/SubAgentsPanel.test.tsx`

动作：

- `WorkspaceAgentDirectoryTab` → `WorkspaceSessionTreeTab`
- `AGENT_DIRECTORY_TAB_KEY` → `SESSION_TREE_TAB_KEY`
- `agent-directory` → `session-tree`
- `isAgentDirectoryTab` → `isSessionTreeTab`
- UI 文案：`子智能体目录` → `会话树`
- 顶部按钮：`展开会话树`
- 刷新 tooltip：`刷新会话树`

不做旧 tab 兼容。

验收：

- 代码中不再出现 `agent-directory` 旧 key；
- 右侧 tab 显示“会话树”。

### P4-2：新增会话轨迹 tab

位置：

- `ui/src/components/ActionView/workspaceFiles.ts`
- `ui/src/components/ActionView/ActionView.tsx`
- `ui/src/components/ActionView/workspaceTabDisplay.ts`

动作：

新增：

```ts
export type WorkspaceSessionTab = WorkspaceTabMeta & {
  kind: "session";
  key: string;
  sessionId: string;
  title: string;
};
```

规则：

- key：`session:<sessionId>`；
- 每个 `sessionId` 一个独立 tab；
- 重复点击只激活已有 tab；
- 不同节点可并存多个 tab；
- tab 标题显示“会话预览：{title}”。

验收：

- 点击会话树不同节点能打开多个会话轨迹 tab；
- 重复点击同一节点不重复开 tab。

### P4-3：新增 `SessionTimelinePreview`

位置：

- `ui/src/components/Dialogue/SessionTimelinePreview.tsx`
- `ui/src/components/Dialogue/SessionTimelinePreview.test.tsx`

动作：

实现会话级预览：

```tsx
<SessionTimelinePreview
  sessionId={...}
  sessionTitle={...}
  sessionStatus={...}
  onSubmitted={...}
/>
```

内部职责：

- `useSessionTimeline(sessionId)`；
- `buildSessionTimelineRounds(...)`；
- `groupChatsIntoTurns(...)`；
- `Dialogue` 渲染；
- 滚动恢复；
- replay 按需加载；
- 发消息；
- 显示会话级头部，不显示“子智能体”作为主标题。

验收：

- 根节点和子节点都能打开；
- 头部显示会话标题 / 状态 / sessionId；
- 可发消息。

### P4-4：从 `AgentDetailPanel` 抽取共享会话视图

位置：

- `ui/src/components/Dialogue/AgentDetailPanel.tsx`
- `ui/src/components/Dialogue/SessionTimelinePreview.tsx`

动作：

把 `AgentDetailPanel` 中“使用 sessionId 读取 timeline 并渲染 Dialogue”的部分抽成共享组件。

结构：

```text
SessionTimelinePreview
  - 输入 sessionId
  - 负责 timeline 加载 / 分页 / replay / 渲染 / 发消息

AgentDetailPanel
  - 输入 Agent 派发卡
  - 解析 childSessionId
  - 渲染 SessionTimelinePreview
```

验收：

- 不再重复两套 timeline 渲染逻辑；
- `AgentDetailPanel` 只处理派发卡语义。

### P4-5：会话树点击打开会话轨迹 tab

位置：

- `ui/src/components/ChatView/index.tsx`
- `ui/src/components/ActionView/ActionView.tsx`

动作：

- 删除 `buildRootSessionPreviewTask` 和 `isRootSessionNode` 的使用；
- 删除 `ui/src/utils/chat/sessionPreviewTask.ts`；
- 新增 `openSessionPreview(session)`；
- 会话树节点统一打开 `WorkspaceSessionTab`；
- 根节点不再进入 `AgentDetailPanel`。

验收：

- 点击根节点打开主会话轨迹；
- 点击子节点打开对应子会话轨迹；
- 不再出现“正在建立子会话”。

## P5：会话输入框泛化与发送后同步

目标：右侧会话轨迹预览可发消息，并正确刷新相关区域。

### P5-1：`SubAgentSessionComposer` 泛化为 `SessionComposer`

位置：

- `ui/src/components/Dialogue/SubAgentSessionComposer.tsx`
- `ui/src/components/Dialogue/SessionComposer.tsx`

动作：

- 文件名改为 `SessionComposer.tsx`；
- `SubAgentSubmission` → `SessionSubmission`；
- placeholder 改为“在这个会话里继续对话…”；
- 继续复用 `submitSessionQuery` 与并发恢复逻辑；
- `AgentDetailPanel` 和 `SessionTimelinePreview` 都使用新组件。

验收：

- 根节点主会话和子会话都显示正确文案；
- 发送能力不回归。

### P5-2：新增 `session-run-submitted` 事件

位置：

- `ui/src/events/sessionEvents.ts`（新建）
- 发送侧：`SessionComposer`
- 消费侧：主聊天区 / `SessionTimelinePreview` / 会话树

事件 payload：

```ts
{
  sessionId: string;
  requestId: string;
  source: "session-preview" | "agent-preview";
}
```

动作：

- `SessionComposer` 提交成功后派发事件；
- 右侧会话预览监听同 session 的事件并 `reload/observeRun`；
- 主聊天区监听当前主 session 的事件并刷新；
- 会话树监听任意 session 事件后刷新状态。

验收：

- 右侧给主会话发消息后，主聊天区刷新；
- 右侧给子会话发消息后，会话树状态刷新；
- 右侧预览不清空、不跳走。

### P5-3：临时补丁清理

动作：

- 删除 `resolveHostChildSessionId(tool.children)`；
- 删除 `sessionPreviewTask.ts`；
- 删除根节点伪 Agent 卡；
- 删除旧 tab 兼容逻辑；
- 保留必要的 SSE 兼容字段。

验收：

- 代码中不再从 `tool.children` 猜宿主会话；
- 会话节点不再伪装成 Agent 派发卡。

## P6：清理、回归与文档

### P6-1：更新测试

新增或更新：

- `ui/src/utils/chat/agentEventContract.test.ts`
- `ui/src/utils/chat/timelineProjection.test.ts`
- `ui/src/components/Dialogue/AgentDetailPanel.test.tsx`
- `ui/src/components/Dialogue/SessionTimelinePreview.test.tsx`
- `ui/src/components/Dialogue/SessionComposer.test.tsx`
- `ui/src/components/ChatView/SubAgentsPanel.test.tsx`
- `ui/src/components/ActionView/workspaceTabDisplay.test.ts`
- 后端 `TimelineItemProjectionContractTest`

验收：

- 关键场景全部有测试；
- 不依赖人工点击才能发现字段缺失。

### P6-2：验证命令

前端定向：

```powershell
cd ui
pnpm exec vitest run src/utils/chat/agentEventContract.test.ts src/utils/chat/timelineProjection.test.ts src/components/Dialogue/AgentDetailPanel.test.tsx src/components/Dialogue/SessionTimelinePreview.test.tsx src/components/Dialogue/SessionComposer.test.tsx
```

前端全量：

```powershell
cd ui
pnpm exec tsc -b --pretty false
pnpm test
pnpm lint
pnpm check:tokens
pnpm build
```

后端定向：

```powershell
mvn -pl Cute-agent-domain test -Dtest=TimelineItemProjectionContractTest -DskipTests=false
mvn -pl Cute-agent-case test -Dtest=AgentTimelineFrameEnricherTest -DskipTests=false
```

差异检查：

```powershell
git diff --check
```

## 9. 风险与控制

### 9.1 兼容旧历史数据

风险：旧 run 的 timeline item 可能没有完整 envelope。  
控制：归一化函数允许字段缺失，但必须保持“缺失”语义，不得伪造；旧 replayFrames 只作为兼容兜底。

### 9.2 payload 变大

风险：为了事件完整，payload 可能重复携带字段。  
控制：不新增第二套内容存储；只规范 `payload.eventData` 中已有字段；实时帧已有完整内容时继续做去重压缩。

### 9.3 实时帧补丁与契约层重复

风险：`BaseAgentStreamEventHandler` 与 `TimelineItemProjection` 都补字段，形成两套真相。  
控制：旧字段保留为兼容输出，但测试断言两者一致；新逻辑只读契约字段。

### 9.4 二次投影再次裁剪

风险：后端契约完整，但前端 `timelineItemsToReplayFrames` 或 `detachExternalParentTags` 又删字段。  
控制：前端归一化必须基于完整 `eventData`；所有裁剪逻辑只调整 UI 层级，不删除身份字段；契约测试覆盖裁剪后结果。

### 9.5 右侧发消息导致双订阅

风险：主聊天区与右侧会话预览可能同时订阅同一 session。  
控制：第一版接受短期重叠，但必须保证幂等；后续如出现性能问题再做订阅去重。

### 9.6 工作区已有大量脏改动

风险：误 revert 或误清理用户已有改动。  
控制：实施前先 `git status`；只修改本计划列出的文件；不顺手处理无关改动。

## 10. 最终验收标准

完成后必须满足：

1. 会话树根节点可以直接打开主会话完整轨迹。
2. 会话树任意子节点可以直接打开对应子会话轨迹。
3. 父 Agent 预览面板里的嵌套派发卡可以打开正确子 Agent 轨迹。
4. 同一个 Agent 事件在实时流和刷新回放中拥有相同的身份字段和状态字段。
5. 只要 `childSessionId` 已存在，预览面板不得显示“正在建立子会话…”。
6. 缺失身份字段时，界面显示明确的身份缺失状态，而不是错误地加载父会话或猜子会话。
7. `AgentDetailPanel` 不再从 `tool.children` 猜宿主会话身份。
8. 会话节点不再伪装成 Agent 派发卡。
9. 右侧会话轨迹预览可直接发消息到当前 `sessionId`。
10. 右侧给主会话发消息后，主聊天区同步刷新。
11. 右侧给子会话发消息后，会话树状态刷新，当前右侧预览不跳走。
12. 所有新增测试通过，构建通过，设计 token 检查通过。

## 11. 建议实施顺序

推荐严格按以下顺序执行：

1. P0：先写契约测试，确认当前分叉点。
2. P1：后端统一 envelope 并让测试转绿。
3. P2：前端统一事件应用入口。
4. P3：右侧 tab 保存完整预览身份。
5. P4：会话树语义改名、会话轨迹 tab 与 `SessionTimelinePreview`。
6. P5：输入框泛化与发送后同步。
7. P6：清理临时补丁、全量验证、人工点击验收。

不要在 P0/P1 未完成前继续在 `AgentDetailPanel` 上补字段，否则会重新引入新的分叉。
