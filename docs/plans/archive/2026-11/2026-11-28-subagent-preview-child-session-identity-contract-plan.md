# 子 Agent 预览派发卡“历史身份缺失”修复计划

> 2026-12-22 王确认免验收，直接归档。

日期：2026-11-28  
范围：`D:\Java Code\ai-agent\Cute-agent`  
状态：已实施  
优先级：P0  
目标问题：从子 Agent 预览面板里点击它派发出的子 Agent 卡，右侧工作区显示“历史身份缺失”；但同一个子会话从会话树打开正常，说明子会话本身存在，是预览链路的身份契约和点击上下文出了问题。

> 2026-11-30 后续：身份优先级已由
> `2026-11-30-subagent-identity-preview-and-run-boundary-root-fix-plan.md` 收敛为
> 「来源会话优先、快照兜底、五态空态」。本文中“previewIdentity 优先”的描述视为历史方案，
> 以新计划和 `docs/reference/agent-preview-identity-snapshot-contract.md` 为准。

说明：用户口述“统一身份、统一性别”按上下文理解为“统一身份语义与预览链路”。本计划不涉及任何性别字段。

---

## 1. 目标行为

无论从哪里点击 Agent 派发卡：

- 主对话里的 Agent 卡；
- 右侧工作区里的 Agent 卡；
- 子 Agent 预览面板里继续下钻出来的 Agent 卡；
- 会话树节点；

只要这张卡代表一个真实子 Agent，就必须按同一套身份规则找到：

```text
childSessionId
childRequestId
```

然后打开对应的会话轨迹预览，而不是显示“历史身份缺失”。

如果身份确实不存在，才显示错误态。

---

## 2. 当前根因

### 2.1 “历史身份缺失”只是守卫结果，不是事实

`ui/src/components/ChatView/index.tsx:1620` 会在下面条件成立时直接短路：

```ts
tab.previewIdentity?.previewKind === "agent" && !resolvedChildSessionId
```

也就是说，只要要打开的 tab 是 Agent 预览，但最终拿不到 `childSessionId`，就会显示“历史身份缺失”。

这不是后端没有子会话，也不是会话树数据不对，而是前端打开 tab 时没拿到结构化身份。

### 2.2 二次投影卡缺少结构化身份

`ui/src/utils/chat/subagent.ts:378` 只读取：

```text
resultMap.childSessionId
resultMap.resultMap.childSessionId
```

它不再从 observation 文本里的 `childSessionId=sub_xxx` 猜身份。这个方向本身是对的，避免从自由文本乱猜。

但实时链路和历史回放链路没有保证把 `childSessionId / childRequestId` 写回最终卡片的 `resultMap`，于是从子会话预览里读到的二次投影卡可能只有展示文本，没有结构化身份。

### 2.3 共享 envelope 能读到身份，但没有写回卡

`ui/src/utils/chat/agentEventContract.ts` 的 `normalizeAgentUiEvent()` 已经会读取：

```text
childSessionId
childRequestId
```

但这只是生成 envelope。`applyAgentEventToChat()` / `applyTimelineFrameToChat()` 没有把 envelope 里的身份字段稳定写回参与渲染的 task 卡片。

结果是：

- 语义层“知道”身份；
- 展示层卡片“没有”身份；
- 点击卡片时又只从展示层卡片读身份；
- 所以守卫误判为身份缺失。

这正是实时链路和重建投影链路分叉造成的 bug。

### 2.4 子预览内继续下钻时传错了 chat 上下文

`ui/src/components/Dialogue/AgentDetailPanel.tsx:321`：

```ts
onOpenAgent?.(task, chat);
```

这里的 `chat` 是 `AgentDetailPanel` 外层宿主的 `chat`，不是当前被点击的 `turn.chat`。

主对话入口传的是当前轮次：

`ui/src/components/ChatView/index.tsx:2157`

```tsx
onOpenAgent={openAgentPanel}
```

而 `AgentDetailPanel` 在渲染子会话轮次时本来有：

`ui/src/components/Dialogue/AgentDetailPanel.tsx:630`

```tsx
chat={turn.chat}
```

但点击时被包装层丢掉了。于是新 tab 的 `sourceSessionId / sourceRequestId / fallbackChat` 可能指向外层宿主，而不是当前子会话轮次。后续按 toolCallId 回找原卡时更脆弱。

### 2.5 打开 tab 的兜底顺序不够稳

`renderAgentTab` 当前主要依赖：

```text
tab.previewIdentity.childSessionId
  || resolveSubAgentDisplay(resolved.tool).childSessionId
```

如果实时卡已经找不到，而 fallbackTool 也没有结构化身份，就直接报错。

实际上此时还可以从：

- fallbackTool；
- 规范化 envelope 写回后的卡；
- 会话树身份；

继续恢复，不应该过早短路。

---

## 3. 设计原则

### 3.1 身份字段是会话协议，不是展示文本

统一声明：

```text
Agent 派发卡的身份字段 = childSessionId + childRequestId
```

这些字段必须同时存在于：

- 实时事件写出的卡；
- canonical timeline 投影出的卡；
- 旧 replay frame 投影出的卡；
- 预览 tab 的 `previewIdentity`。

不能只在 envelope 里有，不能只靠 observation 文本。

### 3.2 实时与重建共用同一身份写入函数

新增一个共享 helper，负责把 envelope 里的身份字段写回 task 的结构化字段：

```ts
applyAgentIdentityToEventData(envelope, eventData)
```

调用点必须覆盖：

- `applyAgentEventToChat()`：实时事件；
- `applyTimelineFrameToChat()`：历史 replay / canonical 帧。

这样新增或修改身份语义时，只改一处。

### 3.3 禁止从自由文本猜身份

继续保留 `resolveSubAgentDisplay()` 当前规则：

- 不从 observation 文本猜 `childSessionId`；
- 只消费结构化字段。

修复方向是补齐结构化字段，不是重新放开文本猜测。

### 3.4 点击入口只负责传当前上下文

点击 Agent 卡时：

- `task`：被点击的卡；
- `chat`：这张卡所在的那一轮会话轨迹；
- `identityOverride`：仅用于会话树等没有工具卡的场景。

入口不能把外层宿主 chat 当作当前子轮次 chat。

### 3.5 “历史身份缺失”是最后兜底，不是第一反应

显示前必须依次尝试所有合法来源，全部失败才显示。

---

## 4. 分阶段实施

## P0：先写回归测试

### P0-1：envelope 身份写回测试

位置：

`ui/src/utils/chat/agentEventContract.test.ts`

新增场景：

1. eventData 顶层带 `childSessionId / childRequestId`；
2. `normalizeAgentUiEvent()` 能读到；
3. 调用共享写回 helper 后，结构化 `resultMap` 也有这两个字段。

断言：

- 不修改原对象；
- 不拿父会话 ID 兜底；
- 没有身份时保持为空。

### P0-2：实时事件投影写回测试

位置：

`ui/src/utils/chat/agentEventProjection.test.ts`（如不存在则新建）

场景：

- live `subagent_start` 事件带身份；
- `applyAgentEventToChat()` 后，命中的 Agent 卡能被 `resolveSubAgentDisplay()` 读到 `childSessionId / childRequestId`。

### P0-3：回放帧投影写回测试

位置：

`ui/src/utils/chat/timelineFrameProjection.test.ts`

场景：

- replay frame 的 eventData 顶层或 envelope 带身份；
- `applyTimelineFrameToChat()` 后，渲染卡能被 `resolveSubAgentDisplay()` 读到身份。

### P0-4：子预览内下钻 chat 上下文测试

位置：

`ui/src/components/Dialogue/AgentDetailPanel.test.tsx`

场景：

- `AgentDetailPanel` 渲染一个子会话轮次；
- 内部派发卡点击；
- 断言 `onOpenAgent` 收到的第二个参数是当前 `turn.chat`，不是外层宿主 `chat`。

### P0-5：打开 tab 的身份兜底测试

位置：

`ui/src/components/ChatView/index.test.tsx`（若现有测试不便，则抽取纯函数到可测文件）

建议抽出纯函数：

```ts
resolveAgentPreviewIdentity(tab, resolvedTool, resolvedChat)
```

测试来源优先级：

1. `previewIdentity.childSessionId`；
2. 实时解析卡；
3. fallbackTool；
4. resolvedChat 内同 toolCallId 的卡。

断言：

- 任一来源有身份时都不显示“历史身份缺失”；
- 全部没有时才显示。

### P0-6：多入口一致性测试

位置：

`ui/src/components/Dialogue/SessionTimelinePreview.test.tsx` 或新增一致性测试文件。

同一份 canonical timeline：

- 主对话入口；
- 右侧会话预览入口；
- 子会话预览下钻入口；

最终都应得到相同：

```text
childSessionId
childRequestId
toolCallId
turn 顺序
```

## P1：统一身份写回契约

### P1-1：新增共享身份写回 helper

位置：

`ui/src/utils/chat/agentEventContract.ts`

职责：

- 输入 `AgentUIEventEnvelope` 和 `MESSAGE.EventData`；
- 把 `childSessionId / childRequestId` 写到：
  - eventData 顶层；
  - eventData.resultMap；
- 只写非空值；
- 不产生新身份；
- 不改原始对象。

### P1-2：实时事件应用时写回

位置：

`ui/src/utils/chat/agentEventProjection.ts`

在 `combineData(eventData, chat)` 之前，对 eventData 应用身份写回。

要求：

- 所有实时事件都走这里；
- `subagent_start / subagent_end / tool_result / agent_stream / result` 都不是特例分支；
- 共用同一 envelope。

### P1-3：回放帧应用时写回

位置：

`ui/src/utils/chat/timelineFrameProjection.ts`

在 `applyAgentEventToChat()` 之前或内部复用同一写回 helper。

要求：

- canonical timelineItems 和旧 replayFrames 都覆盖；
- 历史刷新后仍能拿到身份。

### P1-4：后端契约复核

位置：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/handler/BaseAgentStreamEventHandler.java:443`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/timeline/TimelineItemProjection.java:201`

复核：

- 实时 `subagent_start / subagent_end` 已经写入 `childSessionId / childRequestId`；
- canonical timeline 投影已经写入并回填到 task/source；
- 如果测试发现缺口，只补最小字段，不改消息结构。

## P2：修复预览内下钻的 chat 上下文

### P2-1：AgentDetailPanel 保留当前轮次 chat

位置：

`ui/src/components/Dialogue/AgentDetailPanel.tsx`

当前：

```ts
const handleOpenAgent = useCallback(
  (task: CHAT.Task) => {
    onOpenAgent?.(task, chat);
  },
  [onOpenAgent, chat]
);
```

改为按渲染轮次传入：

```ts
const handleOpenAgentForTurn = (turnChat: CHAT.ChatItem) =>
  (task: CHAT.Task) => onOpenAgent?.(task, turnChat);
```

在 `visibleChildSessionTurns.map()` 内使用该 turn 自己的 chat。

要求：

- 不改变外部 `onOpenAgent` 签名；
- 不影响主对话入口；
- 只修预览内下钻。

## P3：修复 tab 身份兜底顺序

### P3-1：抽取身份解析纯函数

位置：

`ui/src/components/ChatView/index.tsx` 或独立 helper 文件。

目标：

```ts
resolveAgentPreviewIdentity({
  previewIdentity,
  resolvedTool,
  resolvedChat,
  fallbackTool,
  fallbackChat,
  toolCallId,
})
```

### P3-2：renderAgentTab 使用统一解析

位置：

`ui/src/components/ChatView/index.tsx:1614`

把当前两段读取替换为统一解析结果。

兜底顺序：

```text
previewIdentity.childSessionId
  -> resolvedTool 的结构化身份
  -> fallbackTool 的结构化身份
  -> resolvedChat 内同 toolCallId 的卡
  -> fallbackChat 内同 toolCallId 的卡
```

### P3-3：不要过早短路

只有统一解析仍拿不到 `childSessionId` 时，才显示“历史身份缺失”。

## P4：架构约束与防分叉

### P4-1：身份读取只允许一个入口

约束：

- 业务组件不再直接拼 `resultMap.childSessionId || nested.childSessionId`；
- 统一通过 `resolveAgentPreviewIdentity()` 或 `resolveSubAgentDisplay()`。

### P4-2：身份写入只允许一个入口

约束：

- 实时事件和回放帧都通过 `applyAgentEventToChat()` / `applyTimelineFrameToChat()`；
- 两者共享 `normalizeAgentUiEvent()` 和身份写回 helper。

### P4-3：预览 tab 只消费身份，不重新推导身份

约束：

- `openAgentPanel` 负责生成一次 `previewIdentity`；
- `renderAgentTab` 负责按兜底顺序恢复；
- 不在渲染过程中重新解释 observation 文本。

### P4-4：入口差异只允许在 UI 外壳

保持前面已确定的统一模型：

```text
sessionId
  -> history/live/replay
  -> 统一 envelope
  -> 统一身份写回
  -> buildSessionTimelineRounds
  -> groupChatsIntoTurns
  -> Dialogue
```

主对话、右侧预览、会话树、子会话下钻只传：

```text
sessionId
toolCallId
当前 turn.chat
previewIdentity
```

不得各自实现一套身份恢复。

## P5：验证

### P5-1：前端定向测试

```powershell
cd ui
pnpm exec vitest run src/utils/chat/agentEventContract.test.ts src/utils/chat/timelineFrameProjection.test.ts src/components/Dialogue/AgentDetailPanel.test.tsx src/components/Dialogue/SessionTimelinePreview.test.tsx src/components/ChatView/useConversationStream.test.ts
```

若新增测试文件，加入同一命令。

### P5-2：前端全量

```powershell
pnpm exec tsc -b --pretty false
pnpm test
pnpm check:tokens
pnpm build
```

### P5-3：后端定向

若 P1-4 发现后端缺口：

```powershell
mvn -pl Cute-agent-domain test '-Dtest=AgentStreamEventHandlerNullSafetyTest,ReplayProjectorFinalAnswerTest,*SubAgent*Test' -DskipTests=false
```

未发现缺口则记录“后端只读复核，无改动”。

### P5-4：差异检查

```powershell
git diff --check
```

---

## 6. 非目标

本计划不做：

- 不重新放开从 observation 文本猜 `childSessionId`；
- 不改子 Agent 调度逻辑；
- 不改会话树 UI；
- 不清理工作区既存无关脏改动；
- 不提交、不推送。

---

## 7. 风险与控制

### 7.1 身份写回可能污染主会话卡

风险：把 envelope 里的身份写到不相关卡片。  
控制：只写当前 `eventData.resultMap` 对应卡；没有明确身份时不写；不做跨卡片推断。

### 7.2 旧历史数据仍然没有身份

风险：修复只对新事件生效。  
控制：回放帧也走同一写回；对于确实没有身份的历史数据，仍显示明确错误态，不伪造 sessionId。

### 7.3 兜底顺序过宽导致打开错误子会话

风险：从 fallbackChat 找同 toolCallId 的卡时命中错误轮次。  
控制：必须以 toolCallId 精确匹配；`previewIdentity` 优先；不按“最近一张 Agent 卡”兜底身份。

---

## 8. 最终验收标准

1. 从子 Agent 预览面板点击其内部派发卡，不再显示“历史身份缺失”；
2. 从主对话、右侧会话预览、会话树下钻、子会话预览下钻打开同一个子 Agent，得到的 `childSessionId / childRequestId` 一致；
3. 实时事件和回放帧都能让 `resolveSubAgentDisplay()` 读到结构化身份；
4. `AgentDetailPanel` 内部下钻传的是当前 `turn.chat`；
5. 真正的无身份旧数据仍显示“历史身份缺失”，不会伪造 sessionId；
6. 前端定向测试、全量测试、类型检查、token 检查、构建通过；
7. `git diff --check` 通过；
8. 不提交、不推送，不清理无关脏改动。
