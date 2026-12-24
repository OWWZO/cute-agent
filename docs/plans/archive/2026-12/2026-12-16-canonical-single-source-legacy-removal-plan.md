---
title: 会话展示单一事实源与旧 chatList/CHAT.Task 链路彻底移除计划
type: plan
status: active
owner: wwz
created: 2026-12-16
last_reviewed: 2026-12-16
scope: ui + docs
supersedes:
superseded_by:
---

# 会话展示单一事实源与旧 chatList/CHAT.Task 链路彻底移除计划

> 2026-12-22 王确认免验收，直接归档。

日期：2026-12-16
范围：`ui/`、`docs/`
关联计划：

- `docs/plans/active/2026-12-16-tool-card-display-protocol-and-legacy-removal-plan.md`
  （工具卡 display 协议；本计划接管它未覆盖的“会话级旧状态源”）

## 1. 一句话

把前端会话展示收敛成**一条链路**：

```text
Execution Ledger / live event
  -> ConversationRow（服务端 canonical 行）
  -> conversationProjectionStore（唯一客户端状态）
  -> TurnRenderUnit / ToolCardModel
  -> Renderer
```

`conversation.chatList`、`CHAT.Task`、`CHAT.ChatItem`、`CHAT.SessionTurnSummary`
以及所有“canonical 行 -> 旧任务树”的适配器、兼容分支、双读兜底，全部删除，
不保留开关、不保留灰度回退。

这不是“再补一层适配”，而是**拆掉第二套状态源**。

## 2. 背景与问题

### 2.1 三个用户可见 Bug 的共同根因

| 现象 | 直接原因 | 共同根因 |
|---|---|---|
| TodoWrite 同时出现 `Todo 5 todos` 和 `开始「…」` | 同一事实被 `toolCall` 行和 `session_tasks` 行各渲染一次 | 展示层没有唯一事实源 |
| 子 Agent 面板卡在“正在建立子会话…” | canonical `subagent` 行转 `CHAT.Task` 时丢了 Agent 身份，旧分类器找不到实时父卡 | 任务身份仍走旧适配层 |
| 后台结果轮正文已结束，加载球仍转 | `canonicalRunSettled` 要求旧 `chatList` 的 `activeMainRequestId` 与 canonical 最后一轮 runId 对齐；一次性 `background.wake` notice 没补上旧壳时永远对不齐 | 运行态仍由旧状态机决定 |

三个 Bug 不是三处独立缺陷，而是同一个架构问题的三个出口：

```text
canonical 行：服务端权威，内容最准
chatList / CHAT.Task：旧控制壳，仍承担轮次列表、任务身份、loading、发送判定
```

只要两套状态同时存在，就一定会在某个时序窗口对不上。

### 2.2 旧状态源当前承担的职责

`CHAT.ConversationHistory.chatList`（`ui/src/types/chat.ts:272`）现在同时承担：

1. **轮次列表**：`Home` 用它判断会话是否为空、统计 runCount
   （`ui/src/pages/Home/homeState.ts:50`、`:200`、`:214`）。
2. **会话壳状态**：`loading`、`metrics.status`、`tip`、`forceStop`。
3. **任务树**：`tasks: Task[][]`，供右侧面板、Agent 预览、文件侧栏读取。
4. **发送/注入判定**：`useConversationStream` 用 `isChatItemRunning`、
   `isParentLoopLive`、`activeMainRequestId` 决定是 guide、enqueue 还是 new run。
5. **后台唤醒占位**：`handleBackgroundRunWake` 向 `chatList` 追加 `wakeChat`
   （`ui/src/components/ChatView/useConversationStream.ts:1612`）。
6. **历史恢复**：`hydrateConversationFromSummaryPage` 把账本摘要灌成 `chatList`
   （`ui/src/utils/conversationHistory.ts:65`）。

canonical 行投影已经能回答第 1、2、3、5、6 项；第 4 项也已由服务端
`sessionState.inputRouting` 裁决（`useConversationStream.ts:2646` 注释已明确
“前端不再用 isParentLoopLive 预判 inject”）。也就是说，旧壳的职责已经全部有
新的事实来源，继续保留只会制造双读。

### 2.3 当前已存在的兼容层清单

| 兼容层 | 位置 | 作用 |
|---|---|---|
| `conversationRowToTask` | `ui/src/conversation/render/conversationRowTask.ts:62` | canonical 行 -> `CHAT.Task` |
| `conversationUnitsToTurnSummaries` | `ui/src/conversation/render/rowsToChatItems.ts:91` | canonical 轮次 -> `CHAT.SessionTurnSummary[]` |
| `conversationUnitsToTaskList` | `ui/src/conversation/render/rowsToChatItems.ts:155` | canonical 轮次 -> 扁平任务树 |
| `toToolCardModelFromTask` | `ui/src/components/ChatView/legacyToolCardModel.ts` | 旧 `CHAT.Task` -> `ToolCardModel` |
| `toPanelTaskModel` | `ui/src/components/ActionPanel/panelTaskModel.ts:216` | 旧任务 -> 右侧面板模型，仍读 `resultMap` |
| `visibleChatList` | `ui/src/components/ChatView/index.tsx:616` | 把 canonical 轮次再包一层旧壳 |
| `findDerivedAgentTaskByToolCallId` | `ui/src/utils/chat/taskIdentity.ts:171` | 按 `toolCallId` 在旧任务树里找 Agent 父卡 |
| `isSubAgentParentTask` / `isAgentDispatchTask` | `ui/src/utils/chat/subagent.ts:223`、`:245` | 用旧字段猜“是不是 Agent 派发卡” |
| `handleBackgroundRunWake` | `ui/src/components/ChatView/useConversationStream.ts:1612` | 给旧 `chatList` 追加唤醒占位 |
| `VITE_CANONICAL_STREAM_ONLY` 开关 | `ui/src/conversation/data/canonicalStreamMode.ts:7` | 允许回退旧控制流 |

这些就是本次要删除的对象。

## 3. 目标与非目标

### 3.1 目标

1. **单一状态源**：前端会话展示只读 `conversationProjectionStore` +
   `mainProjection.sessionState`，不再读 `conversation.chatList`。
2. **单一轮次模型**：轮次只由 `TurnRenderUnit` 表达，不再生成
   `CHAT.SessionTurnSummary` / `CHAT.ChatItem`。
3. **单一任务身份**：工具卡 / Agent 卡只由 `ToolCardModel` /
   `AgentToolCardModel` 表达，不再构造 `CHAT.Task`。
4. **单一运行态**：`loading` 由 `sessionState.control.canStop` +
   最后一轮 `isTurnRunSettled` 推导，不再由旧 `chatList` 的 `requestId` 对齐。
5. **单一发送入口**：发送 / 注入 / 排队一律交给服务端
   `inputRouting`，前端不再用旧壳预判。
6. **TodoWrite 只保留一种展示**：保留 `session_tasks` 状态变化组件，
   删除 TodoWrite 普通工具卡展示。
7. **彻底删除兼容层**：不保留开关、双读、字段兜底、旧适配器。

### 3.2 非目标

- 不修改后端账本表结构、`ConversationRow` wire 协议、工具执行语义。
- 不删除账本里的完整 `tool_result` / structuredOutput / artifacts。
- 不重做视觉语言、Tailwind token、动画系统。
- 不新增 `ai_agent_display_event` 一类新表。
- 不为旧前端保留任何运行时回退路径。

## 4. 目标架构

### 4.1 四层职责

```text
账本面：ai_agent_dialogue_run / llm / tool / artifact
  - 完整事实，供审计、回放、排障

协议面：ConversationRow（服务端投影）
  - 行自包含：turnHeader / userInput / toolCall / subagent /
    systemNotice / hitl / plan / artifact / assistantText
  - 每行只带展示所需字段

客户端状态：conversationProjectionStore
  - rowsById / seq / logEpoch / sessionState / optimisticCommands
  - 唯一客户端事实源

展示面：TurnRenderUnit / ToolCardModel
  - 纯派生，不落库、不回写、不反向影响协议
```

### 4.2 会话壳的新定义

`CHAT.ConversationHistory` 收窄为“会话元数据”，不再包含 `chatList`：

```ts
export type ConversationSession = {
  id: string;
  sessionId: string;
  title: string;
  titleSource?: SessionTitleSource | null;
  productType: string;
  collaborationMode: CollaborationMode;
  mainAgentKey?: string | null;
  mainAgentDisplayName?: string | null;
  sessionModel?: string | null;
  sessionThinking?: boolean | null;
  sessionThinkingEffort?: string | null;
  createdAt: number;
  updatedAt: number;
  chatTitle: string;
  historyNextCursor?: string | null;
  historyHasMore?: boolean;
  sessionTasks?: ConversationSessionTaskSnapshot | null;
};
```

明确删除：

- `chatList: ChatItem[]`
- 依赖 `chatList` 的 `isConversationDraftEmpty` / `conversationRunCount`
- `resolveConversationStatus` / `resolveLatestQueryText` 里的 `latestChat` 读取

### 4.3 运行态的唯一推导

```ts
const control = mainProjection.sessionState?.control;
const lastTurn = mainProjection.turns.at(-1);

const runSettled =
  mainProjection.ready &&
  !control?.canStop &&
  isTurnRunSettled(lastTurn);

const loading = !runSettled;
```

不再有：

- `activeMainRequestId`
- `projectedTurnRequestIds.at(-1)?.includes(activeMainRequestId)`
- `canonicalRunSettled` 的旧壳对齐分支
- `latestChatTerminal` 回写
- `handleBackgroundRunWake` 追加占位

### 4.4 待发送轮的唯一表达

已提交但服务端还没回行的消息，只由两处表达：

1. `optimisticCommands` -> `buildOptimisticRows`（`ui/src/conversation/data/optimisticCommands.ts:98`）
2. `pendingSubmissions`（仅用于展示“刚发出的文本”）

`pendingRowTurn` 直接由 canonical 行 + 乐观行推导，不再从
`conversation.chatList` 取 `activeChat?.query`。

### 4.5 任务身份的唯一表达

```text
toolCall 行 -> ToolCardModel
subagent 行 -> AgentToolCardModel
```

`ToolPreviewRef` 的 `toolCallId` / `childSessionId` 直接来自行 payload，
不再经过 `CHAT.Task`，也不再调用 `isSubAgentParentTask` 猜身份。

### 4.6 数据流前后对比

当前：

```text
ConversationRow
  -> conversationRowToTask
  -> CHAT.Task / CHAT.SessionTurnSummary
  -> visibleChatList
  -> ToolCardModel / AgentDetailPanel / ActionPanel
```

目标：

```text
ConversationRow
  -> ToolCardModel / TurnRenderUnit（直接派生）
  -> Renderer / AgentDetailPanel / ActionPanel
```

## 5. 实施步骤

### Phase 0：冻结新契约（0.5 天）

任务：

1. 在 `ui/src/types/chat.ts` 定义 `CHAT.ConversationSession`（无 `chatList`）。
2. 定义 `CHAT.SessionRuntime`：

```ts
export type SessionRuntime = {
  loading: boolean;
  canStop: boolean;
  waitingInput: boolean;
  lastTurn?: TurnRenderUnit;
};
```

3. 定义 `ToolPreviewModel`（工具卡 / 右侧面板共用），字段只来自
   `ToolCardModel` + `AgentToolCardModel`。
4. 写 wire fixture：一个包含 `turnHeader`、`userInput`、`toolCall`、
   `subagent`、`session_tasks`、`artifact` 的最小快照。

验证：

- `tsc -b` 通过。
- fixture 能被 `normalizeConversationSnapshot` 解析。
- 新类型中不出现 `chatList` / `CHAT.Task`。

### Phase 1：TodoWrite 展示收口（0.5 天）

目标：只保留 `session_tasks` 状态变化组件。

修改：

- `ui/src/conversation/render/ConversationRowView.tsx:257`

改法：

```ts
const isTodoWriteRow =
  row.kind === "toolCall" &&
  normalizeToolName(row.payload.toolName) === "todowrite";

if (isTodoWriteRow) {
  return null;
}
```

保留：

- `ConversationRowView.tsx:296` 的 `session_tasks` -> `SessionTaskList`
- `SessionTaskList` 的“开始 / 完成”差异渲染

同时删除：

- `ui/src/components/Dialogue/tools/toolMeta.ts:26` 的 todo 工具族映射
- `toolMeta.ts:343` 的 `items.length + " todos"` 摘要分支
- `GenericToolCall.tsx:60` 的 `ListTodoIcon` 分支

注意：

- 不删除 `TodoWriteTool`，模型仍然要能写任务清单。
- 不删除 `session_tasks` 行，否则时间线会失去状态变化。

验证：

- 新增 `ConversationRowView.test.tsx` 用例：TodoWrite `toolCall` 行返回 `null`，
  `session_tasks` 行仍渲染 `session-task-transitions`。
- 真实会话中只出现 `开始「…」`，不再出现 `Todo 5 todos`。

### Phase 2：运行态收口（1 天）

目标：加载球、停止按钮、发送判定只认 canonical。

修改：

- `ui/src/components/ChatView/index.tsx:555-609`
- `ui/src/components/ChatView/useConversationStream.ts:703-793`

改法：

1. 删除 `activeMainRequestId`、`activeControlQuery`、
   `projectedTurnRequestIds.at(-1)?.includes(...)` 分支。
2. `canonicalRunSettled` 改为：

```ts
const canonicalRunSettled = Boolean(
  mainProjection.ready &&
  !mainProjection.sessionState?.control.canStop &&
  isTurnRunSettled(mainProjection.turns.at(-1))
);
```

3. 删除 `latestChatTerminal` effect（`useConversationStream.ts:711-719`）。
4. 删除 `handleBackgroundRunWake` 里向 `chatList` 追加 `wakeChat` 的逻辑
   （`useConversationStream.ts:1642-1660`）。
5. `background.wake` notice 只做两件事：

```ts
resyncSessionConnection(sessionId);
dispatchSessionRunWake({ sessionId, requestId, ... });
```

不再创建本地 chat 壳。

6. `pendingSubmissions` 回收只看 canonical requestIds，
   删除对 `conversation.chatList` 的依赖（`useConversationStream.ts:353-371`）。

验证：

- 新增 `useConversationStream.canonicalSettle.test.tsx`：
  - 后台 wake 后 canonical 最后一轮 `COMPLETED` + `canStop=false`，
    即使没有旧 `chatList` 占位，`loading` 也必须为 false。
  - `background.wake` notice 丢失时，快照收敛后 `loading` 仍能落。
- `layout.test.tsx` 现有 `control.canStop=false` 用例保持通过。
- 真实会话：后台任务回传后正文结束，加载球立即消失。

### Phase 3：会话壳去 `chatList`（2 天）

目标：`Home` / `ChatView` / `sessionBootstrap` 不再持有旧轮次列表。

修改：

- `ui/src/types/chat.ts:252`
- `ui/src/pages/Home/index.tsx`
- `ui/src/pages/Home/homeState.ts`
- `ui/src/pages/Home/sessionBootstrap.ts`
- `ui/src/utils/conversationHistory.ts`

改法：

1. `ConversationHistory` 删除 `chatList`，改名为 `ConversationSession`。
2. `Home` 的“是否有内容”改由 canonical 轮次回答：

```ts
const hasContent = mainProjection.turns.length > 0 || sessionCommitted;
```

3. `isConversationDraftEmpty` / `conversationRunCount` 删除；
   侧边栏统计改用 `ConversationSessionItem` 的账本字段
   （`runCount` / `finishedRunCount` / `failedRunCount`）。
4. `sessionBootstrap` 不再 `hydrateConversationFromSummaryPage`；
   只保留会话元数据 + `sessionTasks` + 分页游标。
5. `mergeConversationSummaryPreservingTrace` /
   `mergeRunReplayIntoConversation` 删除 `chatList` 合并逻辑；
   回放统一走 `conversationProjectionStore`。

验证：

- `rg -n "chatList" ui/src` 只剩类型迁移脚本或 0 命中。
- `homeState.test.ts`、`sessionBootstrap.test.ts` 改写为
  “只校验会话元数据，不校验 chatList”。
- 刷新页面、切换会话、新建会话、首条消息提交四条路径正常。

### Phase 4：删除 canonical -> 旧任务适配层（2 天）

目标：`CHAT.Task` / `CHAT.SessionTurnSummary` 从展示链路消失。

删除文件：

- `ui/src/conversation/render/conversationRowTask.ts`
- `ui/src/conversation/render/rowsToChatItems.ts`
- `ui/src/components/ChatView/legacyToolCardModel.ts`

修改：

- `ui/src/components/ChatView/index.tsx:616` 删除 `visibleChatList`
- `ui/src/components/ChatView/index.tsx:1374` 的 `renderAgentTab`
  改为直接按 `toolCallId` 在 canonical 行中查找
- `ui/src/components/ChatView/index.tsx:1490` 的自动展开
  改为从 `mainProjection.turns` 找最新 `subagent` 行
- `ui/src/components/Dialogue/AgentDetailPanel.tsx:123`
  改为只读 `model.presentation.view.childSessionId`
- `ui/src/components/ChatView/SubAgentsPanel.tsx`
  改为读 `mainProjection.sessionState?.subagents` + canonical 行
- `ui/src/components/ActionView/workspaceFiles.ts:541`
  改为消费 `ToolCardModel.artifacts` / `artifact` 行

Agent tab 的实时父卡解析改为：

```ts
function findAgentCardByToolCallId(
  turns: TurnRenderUnit[],
  toolCallId: string
): AgentToolCardModel | undefined {
  for (let i = turns.length - 1; i >= 0; i -= 1) {
    for (const row of turns[i].rows) {
      if (row.kind !== "subagent") continue;
      if (row.payload.toolCallId !== toolCallId) continue;
      return toAgentToolCardModel(row);
    }
  }
  return undefined;
}
```

同时删除：

- `isSubAgentParentTask` / `isAgentDispatchTask` / `isSendMessageResumeTask`
  在展示链路中的调用（`ui/src/utils/chat/subagent.ts:223`、`:245`）
- `findDerivedAgentTaskByToolCallId` / `findLatestRunningAgentTask`
  （`ui/src/utils/chat/taskIdentity.ts:171`、`:202`）
- `taskIdentity.ts` 中只服务旧任务树的 `walkChatTasks` 分支

验证：

- `rg -n "CHAT\\.Task|CHAT\\.SessionTurnSummary|CHAT\\.ChatItem" ui/src` 为 0。
- `rg -n "conversationRowToTask|rowsToChatItems|legacyToolCardModel|toToolCardModelFromTask" ui/src` 为 0。
- 新增 `AgentPreviewTab.test.tsx` 用例：
  - 自动打开时父卡尚无 `childSessionId`，随后 canonical `subagent` 行补齐，
    面板必须自动恢复，不显示“正在建立子会话…”。
  - 重新点击卡片与自动打开结果一致。

### Phase 5：右侧面板与文件消费去旧任务（1.5 天）

目标：`ActionPanel` / `ActionView` 不再读 `CHAT.Task` 和 `resultMap`。

修改：

- `ui/src/components/ActionPanel/type.ts:12`
- `ui/src/components/ActionPanel/panelTaskModel.ts:216`
- `ui/src/components/ActionView/ActionView.tsx`
- `ui/src/components/ActionView/FilePreview.tsx`

改法：

1. `PanelItemType = CHAT.Task | MESSAGE.Task` 删除，改为
   `PanelItemType = ToolCardModel | AgentToolCardModel`。
2. `toPanelTaskModel` 删除 `resolveTaskFields` / `resolveTaskToolResult` /
   `resolveTaskToolResultText` 读取，只从 `ToolCardModel` 取值。
3. `deep_search` / `browser` / `artifacts` 专用面板直接读
   `presentation.view`，不再解析 `stage` / `resultMap`。
4. 文件侧栏统一由 `artifact` 行 + `display.artifacts` 生成。

验证：

- `rg -n "resolveTaskFields|resolveTaskToolResult|resolveTaskToolResultText" ui/src/components/ActionPanel ui/src/components/ActionView` 为 0。
- 面板打开、文件预览、产物列表、深搜报告四条路径回归通过。

### Phase 6：删除旧传输与旧控制流（2 天）

目标：`useConversationStream` 只剩命令 + canonical 状态，不再维护旧 SSE 生命周期。

删除：

- `VITE_CANONICAL_STREAM_ONLY` 开关与 `isCanonicalStreamOnly` / `shouldOpenFollowStream`
  （`ui/src/conversation/data/canonicalStreamMode.ts`）
- `followActiveRun` / `followReconnect*` / `liveStreamsRef` /
  `backgroundControlStreamsRef` / `ensureBackgroundControlStream`
- `applySessionObservationRef` / `planSessionObservation`
- `patchChatByRequestId` / `applyStopAcceptedToChatList`
- `regenerateLastMessage` 对 `conversation.chatList` 的读取

保留并改名：

- `useConversationStream` -> `useSessionCommands`
- 只保留：`sendMessage` / `stopActiveRun` / `injectActiveRun` /
  `pendingSubmitText` / `pendingSubmissions`

发送判定：

- 入站路由只读 `mainProjection.sessionState.inputRouting`。
- 删除 `isChatItemRunning` / `isParentLoopLive` / `isChatItemFollowable`
  在发送路径中的使用（`ui/src/components/ChatView/streamState.ts:43`、`:85`）。

验证：

- `rg -n "followActiveRun|liveStreamsRef|backgroundControlStreamsRef|VITE_CANONICAL_STREAM_ONLY" ui/src` 为 0。
- 发送、停止、注入、排队、清空队列、恢复队列六条路径回归通过。
- 断网重连只依赖 canonical 行连接租约（`sessionConnection.ts`）。

### Phase 7：Featured / 只读入口迁移（1 天）

目标：精品对话不再构造 `chatList`。

修改：

- `ui/src/pages/FeaturedConversationDetail/view.tsx:32`
- `ui/src/utils/conversationHistory.ts:76`

改法：

1. 删除 `hydrateConversationFromReplayFrames`。
2. 精品详情用 `replayFrames` 走 `replayProjection` 生成
   `ConversationRow[]`，灌入只读 projection store。
3. `ChatView` 只读模式直接消费 rows。

验证：

- 精品详情能展示轮次、工具卡、终答。
- `rg -n "hydrateConversationFromReplayFrames" ui/src` 为 0。

### Phase 8：清理与文档（1 天）

删除残留：

- `ui/src/types/chat.ts` 中 `ChatItem` / `Task` / `SessionTurnSummary`
- `ui/src/utils/chat/toolCalls.ts` 中只服务旧任务树的解析函数
- `ui/src/utils/taskArtifacts.ts` 中从 `toolResult` 猜文件的路径
- `ui/src/components/ChatView/streamState.ts` 中旧任务状态判断

同步文档：

- `docs/architecture/frontend-architecture.md`
- `docs/architecture/timeline-render-contract.md`
- `docs/reference/test-suite-map.md`
- `docs/architecture/known-drift.md`

## 6. 测试清单

### 6.1 新增测试

| 测试 | 覆盖 |
|---|---|
| `ConversationRowView.todoWrite.test.tsx` | TodoWrite 工具卡被过滤，`session_tasks` 仍渲染 |
| `useSessionCommands.canonicalSettle.test.tsx` | 后台 wake 后 loading 由 canonical 收口 |
| `AgentPreviewTab.canonicalIdentity.test.tsx` | `childSessionId` 迟到时面板自动恢复 |
| `ConversationSession.metadata.test.ts` | 会话壳不含 `chatList` |
| `ToolPreviewModel.test.ts` | 工具卡 / 面板共用同一模型 |
| `FeaturedConversationRows.test.tsx` | 精品详情走 rows，不构造 `chatList` |

### 6.2 回归测试

- `ui/src/components/ChatView/layout.test.tsx`
- `ui/src/components/ChatView/useConversationStream.test.ts`
- `ui/src/components/ChatView/useConversationStreamWakeFailed.test.tsx`
- `ui/src/conversation/render/ConversationTurnView.test.tsx`
- `ui/src/conversation/data/conversationProjectionStore.test.ts`
- `ui/src/conversation/data/sessionConnection.test.ts`
- `ui/src/pages/Home/homeState.test.ts`
- `ui/src/pages/Home/sessionBootstrap.test.ts`
- `ui/src/components/Dialogue/AgentDetailPanel.test.tsx`
- `ui/src/components/Dialogue/tools/SubAgentToolCall.test.tsx`

### 6.3 代码搜索门禁

```text
rg -n "chatList" ui/src                          -> 0
rg -n "CHAT\.Task" ui/src                        -> 0
rg -n "CHAT\.SessionTurnSummary" ui/src          -> 0
rg -n "CHAT\.ChatItem" ui/src                    -> 0
rg -n "conversationRowToTask" ui/src             -> 0
rg -n "rowsToChatItems" ui/src                   -> 0
rg -n "legacyToolCardModel" ui/src               -> 0
rg -n "toToolCardModelFromTask" ui/src           -> 0
rg -n "VITE_CANONICAL_STREAM_ONLY" ui/src        -> 0
rg -n "followActiveRun" ui/src                   -> 0
rg -n "resolveTaskToolResult" ui/src             -> 0
```

### 6.4 真实会话验收

1. TodoWrite 只出现“开始 / 完成”状态行，不出现 `Todo N todos`。
2. 派发子 Agent 后右侧面板直接进入子会话，不出现“正在建立子会话…”。
3. 后台任务结果回传后，正文结束即收口，加载球不残留。
4. 刷新页面后轮次、工具卡、Todo、Agent 面板与实时一致。
5. 停止、注入、排队、清空队列、恢复队列行为正常。
6. 精品对话详情可正常展示。
7. 旧历史会话（缺新字段）由服务端重投影后正常展示，不出现空卡或原始 JSON。

## 7. 验收命令

```powershell
pnpm -C ui exec tsc -b
pnpm -C ui exec eslint <改动文件>
pnpm -C ui exec vitest run
```

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

通过标准：

- `tsc -b` 0 error。
- eslint 改动文件 0 error。
- vitest 全量通过。
- `check-docs.ps1`：`failures: 0`、`broken links: 0`、
  `broken code anchors: 0`。

## 8. 风险与回滚

| 风险 | 应对 |
|---|---|
| 删除 `chatList` 后首条消息无占位 | 用 `optimisticCommands` + `pendingSubmissions` 生成临时轮 |
| 刷新时 canonical 快照未到，页面空白 | 保留 `mainProjection.ready` 骨架态，不伪造旧壳 |
| 后台 wake notice 丢失 | 不依赖 notice 维护状态；连接重连自动取快照 |
| 子 Agent 身份迟到 | Agent tab 按 `toolCallId` 实时解析，不缓存空身份 |
| 精品详情无 rows | 用 replay frames 生成 rows；失败时展示只读空态 |
| 旧历史会话字段缺失 | 服务端 `ConversationRowMapper` 重投影为最小 `text` / 空态 |
| 大规模删除导致编译面过大 | 按 Phase 顺序提交，每阶段 `tsc -b` 清零后再进入下一阶段 |

回滚策略：

- 本计划是 breaking change，不提供运行时开关。
- 回滚以“整批 revert 对应 Phase 提交”为单位，不允许只回滚一半。
- 后端账本与 wire 协议不在本计划改动范围，回滚不影响历史数据。

## 9. 实施顺序与依赖

```text
Phase 0 契约冻结
  -> Phase 1 TodoWrite 展示收口（可独立上线）
  -> Phase 2 运行态收口（修复加载球）
  -> Phase 3 会话壳去 chatList
  -> Phase 4 删除 canonical -> 旧任务适配层（修复 Agent 面板）
  -> Phase 5 右侧面板去旧任务
  -> Phase 6 删除旧传输与旧控制流
  -> Phase 7 Featured 只读入口迁移
  -> Phase 8 清理与文档
```

依赖关系：

- Phase 3 必须先于 Phase 4：先让会话壳不再持有旧轮次，适配层才没有消费者。
- Phase 4 必须先于 Phase 5：面板改为消费 `ToolCardModel` 后，旧任务模型才能删除。
- Phase 6 最后做：它删除的是传输层，前面阶段仍需要 canonical 连接稳定。

## 10. 结论与遗留项

完成后，前端只剩一条会话展示链路：

```text
ConversationRow -> conversationProjectionStore -> TurnRenderUnit / ToolCardModel -> Renderer
```

不再存在：

- 第二套轮次列表
- 第二套任务树
- 第二套运行态
- canonical 行到旧结构的适配器
- 兼容开关与双读兜底

遗留项（本计划不做）：

- 后端 `ConversationRowMapper` 对历史会话的 display 重投影细节，
  由 `2026-12-16-tool-card-display-protocol-and-legacy-removal-plan.md` 负责。
- 工具 observation 预算与模型可见文本，不在本计划范围。

## 11. 实施进度（2026-12-16）

本轮已完成三个用户可见 Bug 对应的阶段，并补了针对性测试：

- Phase 1 TodoWrite 展示收口：`ConversationRowView` 过滤 `TodoWrite` 工具卡，
  只保留 `session_tasks` 的 `SessionTaskList`；同时删除 `toolMeta` 的 todo
  摘要映射与 `GenericToolCall` 的 todo 图标分支。
- Phase 2 运行态收口：新增 `resolveCanonicalRunSettled`，
  `canonicalRunSettled` 只读 `mainProjection.ready + control.canStop +
  isTurnRunSettled(lastTurn)`；删除 `latestChatTerminal` 回写；
  `background.wake` 不再向旧 `chatList` 追加占位，只做
  `resyncSessionConnection + dispatchSessionRunWake`。
- Phase 4（Agent 身份部分）：Agent tab 自动打开与实时解析改为按
  `toolCallId` 直接查 canonical `subagent` 行；删除已无调用方的
  `findDerivedAgentTaskByToolCallId`、`findLatestRunningAgentTask`。
- Phase 4（名册下钻部分）：`SubAgentsPanel` 不再把名册条目合成为
  `CHAT.Task` 再转模型，改由 `rosterAgentModel.ts` 直接产出
  `AgentToolCardModel`；删除 `resolveRosterAgentTool` 与
  `findAgentTaskByToolCallId`。
- Phase 6 起步：删除 `VITE_CANONICAL_STREAM_ONLY` 灰度开关，
  `isCanonicalStreamOnly()` 恒为 true、`shouldOpenFollowStream()` 恒为 false；
  测试不再保留旧链路夹具。
- Phase 6 连接面：删除 per-session 常驻控制流 `ensureBackgroundControlStream`
  及其重连计时器、`shouldOpenSessionControlStream` 建连条件；删除 resume 与
  发送路径上的 follow SSE 建连块。`liveStreamsRef` 等旧观察流状态仍在，
  留待下一批清理。
- Phase 6 命令面：`sendMessage` 删除旧 SSE 处理器、事件合帧器与观察流绑定；
  `resumeHitlRun` 与 `stopActiveRun` 不再绑定/重连 follow 观察流，失败时改为
  `resyncSessionConnection` 回拉 canonical 快照；`followActiveRun` 已无外部
  入口，函数体待下一批整段删除。

新增测试：

- `ConversationRowView.test.tsx`：TodoWrite 工具卡被过滤，`session_tasks` 仍渲染。
- `buildTurnRenderUnits.test.ts`：`resolveCanonicalRunSettled` 不依赖旧 `chatList`。
- `ChatView/agentCardLookup.test.ts`：`childSessionId` 迟到后 Agent 卡自动恢复。

## 12. 实施进度（2026-12-17 · 全量收口）

本轮把 Phase 3–8 全部做完，并删除所有旧链路与兼容壳：

- **会话壳去 `chatList`**：`CHAT.ConversationHistory` 删除 `chatList` /
  `dataChatList`；`toConversationHistory` 只产出元数据；`Home` 不再合并
  run 列表；`hydrateConversationFromReplayFrames`、`mergeConversationHistoryPage`、
  `mergeRunReplayIntoConversation` 等旧入口全部删除。
- **旧任务适配层**：删除 `conversationRowTask.ts`、`rowsToChatItems.ts`、
  `legacyToolCardModel.ts`、`toolTaskAdapter.ts`、`taskIdentity.ts`、
  `agentRuntimeProjector.ts`、`turnGroups.ts`、`panelTaskModel.ts`、
  `filePreviewModel.ts`、`hitlDockModel.ts`、`streamState.test.ts` 等；
  展示事实只剩 `ConversationRow -> TurnRenderUnit / ToolCardModel`。
- **右侧面板与文件**：`PanelItemType` 收敛为 `ToolCardModel`；
  `WorkspaceItem` 由 canonical 行生成；`useSessionFileTasks`、`sessionFiles.ts`
  删除；文件侧栏统一读 `artifact` 行与 `display.artifacts`。
- **旧传输与控制流**：删除 `VITE_CANONICAL_STREAM_ONLY`、follow SSE、
  `liveStreamsRef`、`backgroundControlStreamsRef`、`applySessionObservationRef`
  等；`useConversationStream` 只剩命令 + canonical 状态。
- **Featured / 只读入口**：新增
  `GET /api/agent/featured-conversations/{featuredId}/rows`，返回与真实会话
  同构的 `ConversationSnapshot`；`FeaturedConversationDetail` 把它灌入只读
  投影并交给 `ChatView.readOnlyProjection`，不再从 `replayFrames` 拼第二套展示。
- **测试开关清理**：`MAIN_SESSION_ROWS_ENABLED` 不再按 `MODE !== "test"`
  分叉，测试与线上都走 canonical 链路；`isTurnSummaryFirst()` 默认开启，
  只保留 `VITE_TURN_SUMMARY_FIRST=0` 显式关闭。
- **死字段清理**：删除已无入口的 `historyNextCursor` / `historyHasMore`、
  `onLoadMoreHistory` / `historyLoading` 与 `load-more-history` 分支。

测试重写：`toolRegistry.test.ts`、`AgentDetailPanel.test.tsx`、
`SubAgentsPanel.test.tsx`、`fileContentRender.test.ts`、`workspaceFiles.test.ts`、
`markdownArtifacts.test.ts`、`contentHelpers.test.ts`、`hitlDockFromRows.test.ts`、
`ReplayDisclosure.test.tsx`、`sessionTaskModel.test.ts`、`AskUserQuestionCard.test.ts`、
`toolPreviewSource.test.ts`、`dataQueryModel.test.ts`、`deepSearch.test.ts`、
`taskArtifacts.preview.test.ts`、`conversationNavigator.test.ts`、
`layout.test.tsx`、`FeaturedConversationDetail/view.test.tsx` 全部改为 canonical
行夹具，不再构造 `CHAT.Task` / `chatList`。

验证结果：

- `pnpm -C ui exec tsc -b` → 0 error。
- `pnpm -C ui exec vitest run` → 238 files / 1844 tests 全绿。
- `mvn ... -Dtest=FeaturedConversationPublicControllerTest,FeaturedConversationPublicQueryApplicationServiceTest test`
  → 7 tests 全绿。
- `scripts/check-docs.ps1` → `failures: 0`、`broken links: 0`、
  `broken code anchors: 0`。

代码搜索门禁全部为 0：`chatList`、`CHAT.Task`、`CHAT.SessionTurnSummary`、
`CHAT.ChatItem`、`conversationRowToTask`、`rowsToChatItems`、
`legacyToolCardModel`、`toToolCardModelFromTask`、`VITE_CANONICAL_STREAM_ONLY`、
`followActiveRun`、`resolveTaskToolResult`。

## 13. 实施进度（2026-12-17 · 回放残留清尾）

上一轮把会话主链切到 canonical 行，但仍留了两条“旧回放”尾巴。本轮全部删除：

- **前端回放转换器**：删除 `resolveRunReplayFrames`、
  `timelineItemsToReplayFrames`、`isRenderableTimelineItem`、
  `hasRenderableTimelineItems`、`isRunReplay` 及配套 `replayStatus` /
  `withTimelineResponseText`。`timelineItems.ts` 只保留 SSE 信封归一化
  （`timelineEnvelopeToLegacy`）与终态判定（`isRunTerminal`）。
  `timelineItems.test.ts` 中只服务旧转换器的用例一并删除；其中 Deep Search
  多阶段合并的断言改为直接校验 `TimelineStore`，语义不丢。
- **精品 run 回放端点**：删除 `GET /api/agent/featured-conversations/
  {featuredId}/runs/{requestId}/replay`、`queryRunReplay(featuredId, requestId)`
  与前端 `getFeaturedRunReplay`。精品入口只剩 `/{featuredId}/rows` 一份
  展示事实。
- **精品详情载荷去重**：`FeaturedConversationDetailRespVO.historyDetail`
  改名为 `history`，只承载轻量 `ConversationHistoryPage`；后端删除
  `ConversationHistoryDetail` 兼容分支与 `toLegacyRunSummary`。前端同步删除
  `ConversationHistoryDetail` / `ConversationHistoryRunDetail` 类型、
  `isHistoryDetailEmpty` 与 `getRunQuery` 的 replay 分支。
- **孤儿函数**：删除无调用方的 `isFileListOnlyTask`（从 `resultMap` 猜
  `fileListOnly` 的旧路径）。

文档同步：

- `docs/reference/featured-conversation-publication-contract.md` 改为
  “公网发布与只读行边界”，移除 replay 归属校验条款。
- `docs/README.md` 索引、`docs/architecture/known-drift.md` 顶部声明同步。

验证结果：

- `pnpm -C ui exec tsc -b` → 0 error。
- `pnpm -C ui exec vitest run` → 238 files / 1833 tests 全绿
  （减少的 11 个用例全部是已删回放适配器专属断言）。
- `mvn -o -q -DskipTests compile` → 通过。
- `mvn -o -q -pl Cute-agent-app -am "-Dtest=FeaturedConversationPublicControllerTest,
  FeaturedConversationPublicQueryApplicationServiceTest"
  "-Dsurefire.failIfNoSpecifiedTests=false" test` → 通过。

代码搜索门禁新增为 0：`resolveRunReplayFrames`、
`timelineItemsToReplayFrames`、`getFeaturedRunReplay`、`historyDetail`、
`isFileListOnlyTask`。

## 14. 实施进度（2026-12-17 · run 级回放整体下线）

终态确认与 HITL resume 的“ACK 丢失”判断原先仍读
`GET /api/agent/conversation/runs/{requestId}/replay`。本轮改为读 canonical
快照的 `turnHeader.state` 后，run 级回放已无任何消费者，整条链路删除：

- **前端终态确认**：`useConversationStream` 的 `requestRunReplay` 改为
  `requestRunStatus(sessionId, requestId)`，只读
  `conversationProjectionApi.getSnapshot` 里该 run 所属 `turnHeader` 的
  `state/status`；`applyTerminalRunReplay` 改名为 `applyTerminalRunStatus`。
  HITL resume 的 `confirmResumeRunPersisted` 复用同一判定。
- **前端客户端**：删除 `conversationHistoryApi.getRunReplay`、
  `ConversationSessionBootstrap.replays` / `replaysIncluded`、
  `ConversationHistoryQuery.includeReplays`，以及
  `timelineStore.isRunFinalReplayFrame`。
- **后端端点**：删除 `GET /runs/{requestId}/replay`、
  `ConversationRunReplayRespVO`；`ConversationRunReplayVoMapper` 只保留
  `toStatusLabel`。
- **Bootstrap 内联回放**：删除 `includeReplays` 参数、`InlineReplays`、
  `loadTailTurnReplays` / `resolveTailTurn` 与 256KB 预算估算；bootstrap
  只返回历史摘要、文件、Todo 与 HITL pending。
- **测试**：删除 `ConversationHistoryRunningReplayControllerTest` 与
  `ConversationHistoryControllerTest` 中只覆盖 run 回放的用例；
  `ConversationSessionBootstrapApplicationServiceTest` 改为只校验文件裁剪。

文档同步：

- `docs/architecture/session-bootstrap-recovery-contract.md` 去掉内联回放预算。
- `docs/architecture/session-trace-merge-contract.md` 去掉 `replayFrames` 兼容读路径。
- `docs/reference/api-reference.md`、`docs/reference/hitl-decision-and-resume-api-contract.md`、
  `docs/guides/runbooks/replay-missing-events.md`、`docs/architecture/known-drift.md`。

验证结果：

- `pnpm -C ui exec tsc -b` → 0 error。
- `pnpm -C ui exec vitest run` → 238 files / 1832 tests 全绿。
- `mvn -o -q -DskipTests compile`、`mvn -o -q -DskipTests test-compile` → 通过。
- `ConversationHistoryControllerTest`、`ConversationSessionBootstrapApplicationServiceTest`、
  `FeaturedConversationPublicControllerTest`、`FeaturedConversationPublicQueryApplicationServiceTest`、
  `ConversationRunReplayVoMapperTest` → 通过。
- `scripts/check-docs.ps1` → `failures: 0`、`broken links: 0`。

代码搜索门禁新增为 0：`getRunReplay`、`includeReplays`、`replaysIncluded`、
`ConversationRunReplayRespVO`、`/runs/{requestId}/replay`。

### 14.1 类型层收尾

run 级回放下线后，前端还有三个类型声明没有任何消费者，属于同一批旧链残留：

- `ui/src/services/agentConversation.ts`：删除 `ConversationReplayFrame`、
  `ConversationRunReplay`，以及因此不再使用的 `@/types/timeline` 类型导入。
- `ui/src/types/chat.ts`：删除 `CHAT.ConversationRunReplay` /
  `CHAT.ConversationReplayFrame` 别名。
- `ui/src/types/timeline.ts`：`AgentUIEventEnvelope` 删除 `frame?` 字段。

验证：`tsc -b` 0 error、eslint 0 error、vitest 238 files / 1832 tests 全绿。

遗留（未删，仅报告）：`AgentUIEventEnvelope` 整个接口目前没有引用方；
它不属于本次 run 回放链路，按“不删预先存在的无效代码”原则保留。

## 15. 真实浏览器验收（2026-12-17）

用 `scripts/start-all.ps1` 启动整栈，Ego 打开 `http://localhost:3000` 实测：

- 精品案例列表、精品详情通过 `/rows` 正常展示正文、终答和过程入口。
- 登录后首页首次复现 `Cannot read properties of null (reading 'bindingId')`。
  根因不是新链路：`activeChannelSession` 为 null 时，可选链结果 undefined
  与空会话 `sessionId` 相等，旧判断仍继续访问 `bindingId`。
- 修复：新增 `resolveChannelWatcherBindingId`，只有存在已选渠道会话、
  当前视图是 chat、sessionId 精确匹配时才返回 bindingId；
  `useChannelSessionWatcher` 不再收到误判的渠道参数。
- 修复后复测：首页正常；会话切换后 canonical 正文正常；发送“请只回复：
  验收通过”后收到终答且加载球消失；刷新后两轮正文和会话状态都恢复。
- 新增 `channelWatcherBinding.test.ts` 保护该空值判断。

验证：本轮 E2E 观察 + `tsc -b` 0 error + `channelWatcherBinding.test.ts` 2 tests 全绿。

## 16. 真实浏览器补验与只读子会话修复（2026-12-17）

继续按 §6.4 验收时，精品详情子 Agent 面板暴露出新的根因：

- 名册来自权威 `state.subagents.childSessionIds`，所以能显示 11 个子 Agent。
- 但精品 canonical 行里没有 `subagent` 行，面板从 tab 快照拿不到
  `childSessionId`，随后用空 sessionId 订阅实时投影，永久停在
  “正在加载会话轨迹…”。

根因修复：

- 新增 `GET /api/agent/featured-conversations/{featuredId}/sub-sessions/
  {childSessionId}/rows`。服务端先校验父级精选 `ONLINE`，再校验子会话 ID
  出现在父会话 `state.subagents.childSessionIds` 或派发行里，避免公开接口
  被当成任意 session 读取通道。
- `AuthenticationFilter` 放行 `/api/agent/featured-conversations/**`，
  公共详情页和公共行接口不再依赖登录态。
- `AgentPreviewTab` 在只读模式按父级 `featuredId` 加载子会话 canonical 快照；
  `AgentDetailPanel` 收到 `previewProjection` 后不建 SSE、不显示续聊输入框。
- 无行时显示明确空态“该子 Agent 没有可用的独立会话轨迹”，不再无限加载。

Ego 补验结果（`cute full verification 20261217`）：

- 精品详情正文、11 个子 Agent 名册通过。
- 点击 `子 Agent 06429b` 后右侧身份正常；“正在加载会话轨迹…”消失；
  该示例子会话账本无行，显示明确空态；续聊输入框不存在。
- 新发 `FULLVERIFY_OK_1217` 与 `QUEUE_VERIFY_OK`，实时和刷新后 marker 均存在，
  最终无“正在推进任务/任务进行中”残留，页面无原始 `Todo N todos`。
- 停止按钮点击后最终消失，没有转球残留。
- 运行中指导/队列：当前模型响应过快，消息进入后运行已结束，未能形成
  §6.4 第 5 项要求的可见在途窗口，因此该项仍按“环境限制未充分验收”记录，
  不借旧 E2E 结论冒报通过。

新增/更新测试：

- `AuthenticationFilterTest`：公共精品详情与 `/rows` 匿名放行。
- `FeaturedConversationPublicControllerTest`：子会话只读行端点。
- `FeaturedConversationPublicQueryApplicationServiceTest`：非归属子会话拒绝。
- `AgentPreviewTab.test.tsx`：只读模式按 `featuredId` 加载子会话投影。
- `AgentDetailPanel.test.tsx`：传入只读投影时不订阅实时流、不显示输入框。
- `featuredConversation.test.ts`：子会话只读行请求 URL。
