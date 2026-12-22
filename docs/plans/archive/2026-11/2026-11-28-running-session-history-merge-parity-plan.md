# 运行中会话历史补齐与预览取数统一修复计划

> 2026-12-22 计划审计确认已完成，归档。

日期：2026-11-28  
范围：`D:\Java Code\ai-agent\Cute-agent`  
状态：已实施并验证  
优先级：P0  
目标问题：从左侧会话列表进入一个正在运行的子会话时，只能看到最新一小段执行轨迹；刷新后仍然只剩最新一段。已结束的 run 能回放，运行中的 run 却被排除在历史回放之外，导致“直播”和“录像”两套数据源继续分叉。右侧会话预览还存在自己的 8 轮分页，和主时间线的分页、过滤、取数规则不一致。

---

## 1. 目标行为

对一个会话的执行轨迹，用户期望的行为只有一种：

```text
打开任意会话（主会话 / 子会话 / 运行中 / 已结束）
  -> 先看到账本里已经落库的完整轨迹
  -> 再接上当前仍在产生的实时内容
  -> 新内容追加在已有轨迹后面，不覆盖、不清空
```

具体验收行为：

1. 从一个已经跑了一段时间的子会话中途点进去，能看到它之前已经完成的步骤；
2. 最新正在执行的步骤继续实时出现；
3. 刷新后重新打开，轨迹和刷新前一致；
4. 左侧会话列表、左侧会话树、右侧会话预览、Agent 派发卡下钻，四个入口看到的同一 `sessionId` 轨迹一致；
5. 点“加载更早记录”后，新加载的那一页也有完整过程，而不是只有提问和最终回复的空壳；
6. 右侧预览不再自己只显示最后 8 轮，分页行为与主时间线一致。

---

## 2. 当前问题

### 2.1 运行中的子会话只显示最新一段

从左侧列表进入一个正在运行的子会话时，首屏会出现：

- 最新的思考 / 最新的一两个工具卡；
- 之前已经完成的工具卡和中间回复缺失；
- 有时看起来像“会话刚开始”，但实际已经运行了很久。

这不是数据没落库，而是前端在切会话时主动跳过了运行中 run 的历史回放。

### 2.2 刷新后仍然只剩最新一段

刷新后走的是同一条恢复路径，仍然会把运行中的 run 排除在历史回放之外，所以问题稳定复现，不是偶发的缓存问题。

### 2.3 “加载更早记录”可能还是空的

历史分页接口只返回 run 摘要壳；当前分页实现只把摘要合并进会话，没有为新加载的 run 补过程回放。结果是“轮次出现了，但轨迹没有出现”。

### 2.4 右侧预览有一套自己的分页

`SessionTimelinePreview` 自己维护 `TURN_PAGE_SIZE = 8` 和 `visibleCount`，只渲染最后 8 轮，并且先过滤掉“当前没有可展示轨迹”的轮次。这个过滤会把尚未补回放的轮次提前排除，导致“显示更早的 N 轮”数量本身也不准确。

### 2.5 入口不同，行为继续分叉

主区、右侧会话预览、Agent 详情面板虽然都在复用 `Dialogue`，但取数入口仍然是：

- 主区：`Home -> getSessionBootstrap -> hydrateSessionWithRunningReplay`；
- 右侧会话预览：`useSessionTimelineView -> useSessionTimeline -> getSessionDetail(limit: 50)`；
- Agent 详情：`AgentDetailPanel -> useSessionTimelineView(childSessionId)`。

入口只应该决定“显示在哪里”，不应该决定“怎么取数、怎么分页、怎么补回放”。

---

## 3. 根因确认

### 3.1 运行中 run 被排除在历史回放之外

`ui/src/pages/Home/sessionBootstrap.ts:134` 的 `hydrateSessionWithRunningReplay` 当前逻辑是：

```ts
const runningRequestIds = new Set(
  conversation.chatList
    .filter((chat) => status === "RUNNING")
    .map((chat) => String(chat.requestId))
);
const replayIds = collectPendingReplayIds(conversation.chatList).filter(
  (requestId) => !runningRequestIds.has(requestId)
);
```

代码注释写的是“RUNNING run 的内容交给 SSE 全量重放”，但实时观察通道并不是稳定的历史回放接口：

- 它只保证从当前连接时刻开始继续推送；
- 服务端内存里的回放缓冲按落库边界清理，不能替代账本历史；
- 中途打开会话时，之前已经落库的步骤不会保证重新发一遍。

所以“运行中只信实时流”这个假设，在中途打开或刷新场景下不成立。

### 3.2 已结束 run 和运行中 run 使用了两套数据源

已结束 run：

```text
summary shell
  -> collectPendingReplayIds
  -> getRunReplay
  -> mergeRunReplayIntoConversation
```

运行中 run：

```text
summary shell
  -> 跳过 getRunReplay
  -> 只等实时 SSE
```

同一个会话里，不同 run 因为状态不同走不同路径，这是行为分叉的直接来源。

### 3.3 分页只补摘要，不补回放

`ui/src/pages/Home/index.tsx:1108` 的 `loadMoreHistory` 当前只做：

```ts
getSessionDetail(sessionId, { limit, after })
  -> mergeConversationSummaryPreservingTrace(previous, page)
```

`mergeConversationSummaryPreservingTrace` 对没有本地轨迹的 requestId 会直接放入 summary shell，见 `ui/src/utils/conversationHistory.ts:353`。分页加载后没有继续调用 `getRunReplay`，新增轮次的过程数据自然是空的。

### 3.4 预览面板的私有分页与过滤

`ui/src/components/Dialogue/SessionTimelinePreview.tsx:19` 定义了独立的 `TURN_PAGE_SIZE = 8`；`:60` 先按“是否已有可展示轨迹”过滤；`:64` 再只取最后 `visibleCount` 轮。

这带来两个问题：

1. 尚未补回放的轮次会被过滤掉，用户看不到，也无法触发“显示更早”；
2. “显示更早的 N 轮”只统计已经可渲染的轮次，不是会话真实剩余轮次。

### 3.5 主区和预览的分页大小不同

- 主区使用 `HISTORY_PAGE_SIZE = 20` 和 `historyNextCursor`；
- 预览使用 `useSessionTimeline` 内的 `limit: 50`，见 `ui/src/hooks/useSessionTimeline.ts:129`；
- 预览再有自己的 8 轮本地分页。

同一个会话在不同入口下，加载边界、可见轮次和补回放时机都不同。

---

## 4. 设计原则

### 4.1 一个会话，一个快照

所有入口都按 `sessionId` 读取同一份 `SessionSnapshot`：

```ts
type SessionSnapshot = {
  sessionId: string;
  history: ConversationHistoryPage;
  runs: Record<string, SessionRunTimelineSource>;
  chatList: CHAT.ChatItem[];
  nextCursor: string | null;
  hasMore: boolean;
};
```

主区和预览不再各自拼一份。

### 4.2 先把录像放进去，再叠直播

统一顺序：

```text
账本摘要 + 账本 run 回放（已落库的完整轨迹）
  -> 实时帧增量覆盖 / 追加
  -> 按 requestId / itemId / eventSeq 幂等合并
```

运行中 run 不再跳过账本回放。账本回放提供“已经确定的过去”，实时帧提供“正在发生的现在”。

### 4.3 合并必须幂等

合并规则：

- 同一 `requestId` 的 run：账本回放替换 summary shell，但不删除本地已有的实时内容；
- 同一 `itemId` 的 timeline item：实时帧覆盖旧版本，不重复追加；
- 同一 `eventSeq` 的帧：只接受更大或相等的版本；
- summary 刷新：只更新标题、状态、时间、分页游标和模型元数据，不覆盖 `tasks / timeline / response / conclusion`。

### 4.4 摘要永远不能覆盖事实轨迹

继续保留并强化 `mergeConversationSummaryPreservingTrace` 的规则：

- 本地已有轨迹的 chat，摘要只能补元数据；
- 本地没有轨迹的 chat，才允许使用 summary shell；
- 跨 session 的摘要直接拒绝合并。

### 4.5 入口差异只保留展示位置

允许不同入口保留：

- 面板位置；
- 是否可发送消息；
- 是否显示 Agent 头部；
- 会话树节点身份。

不允许不同入口保留：

- 不同的历史加载函数；
- 不同的 run 回放策略；
- 不同的轮次分页；
- 不同的“是否有轨迹”过滤规则。

---

## 5. 目标数据流

### 5.1 统一加载

新增/收敛为一个共享入口：

```ts
loadSessionSnapshot({
  sessionId,
  limit,
  after,
  loadRunReplay,
});
```

内部步骤：

```text
getSessionBootstrap / getSessionDetail
  -> hydrateConversationFromSummaryPage
  -> 对当前页所有 hasReplay 的 run 并行 loadRunReplay
  -> mergeRunReplayIntoConversation
  -> 返回 session snapshot
```

关键变化：不再按 `RUNNING` 过滤 `replayIds`。

### 5.2 主区切会话

```text
handleSelectRecentSession
  -> 有本地完整快照：先同步换过去
  -> 无本地快照：loadSessionSnapshot
  -> setCurrentConversation(snapshot)
```

不再出现“先 summary shell、再补回放、补到一半被覆盖”的中间态。

### 5.3 分页

```text
loadMoreHistory
  -> getSessionDetail(after)
  -> 对新页 runs 并行 loadRunReplay
  -> mergeConversationSummaryPreservingTrace
  -> 更新 nextCursor / hasMore
```

分页和首屏使用同一个“页面 + 回放”加载函数。

### 5.4 右侧预览

```text
SessionTimelinePreview
  -> useSessionTimelineView(sessionId)
  -> 使用统一 snapshot
  -> 渲染当前已加载轮次
  -> “加载更早”调用统一分页入口
```

删除预览内部的 `TURN_PAGE_SIZE`、`visibleCount` 和“先过滤再分页”的逻辑。

### 5.5 实时内容

```text
useConversationStream
  -> 实时帧只做 merge，不整体替换 chat
  -> ChatView 对当前 run 使用 canonical timeline source 投影
  -> 原有账本 items 保留
```

---

## 6. 实施步骤

### Step 1：改造 `hydrateSessionWithRunningReplay`

文件：`ui/src/pages/Home/sessionBootstrap.ts`

1. 删除 `runningRequestIds` 过滤；
2. 对当前页所有 `replayAvailable !== false` 的 run 补回放；
3. 保留 `loadRunReplay` 的失败边界：单个 run 失败不影响其它 run；
4. 保留按 `requestId` 的确定性合并顺序；
5. 函数语义从“补齐运行中之外的历史”改为“补齐当前页所有可回放历史”；
6. 如函数名继续保留 `RunningReplay` 会造成误解，重命名为 `hydrateSessionWithReplay`，保留旧名做薄封装，避免一次性改太多调用点。

验证：

- 单测覆盖 `RUNNING run` 也会调用 `loadRunReplay`；
- 单测覆盖 `hasReplay === false` 的 run 不会发起请求；
- 单测覆盖一个 run 失败时其它 run 仍然合并。

### Step 2：主区切会话统一使用新加载器

文件：`ui/src/pages/Home/index.tsx`

1. `handleSelectRecentSession` 的无本地快照分支改为调用统一加载器；
2. 首屏恢复分支（`resolveInitialSession` 之后）使用同一个加载器；
3. 有本地快照时继续走 `mergeConversationSummaryPreservingTrace`，避免摘要壳覆盖轨迹；
4. 删除“先在 summary 上补回放、再被后续 setState 覆盖”的重复路径。

验证：

- 切到一个运行中的子会话，首帧后能看到已落库轨迹；
- 不出现“先出现、再消失”；
- 主会话切换行为不回归。

### Step 3：分页加载补回放

文件：`ui/src/pages/Home/index.tsx`、`ui/src/utils/conversationHistory.ts`

1. 抽出 `hydrateHistoryPageWithReplays(page, loadRunReplay)`；
2. `loadMoreHistory` 先补回放，再合并；
3. 对同一页的重复请求继续用 `historyPageRequestsRef` 去重；
4. 合并时保留已有 requestId 的本地轨迹，不覆盖实时内容。

验证：

- 分页加载后新页有完整过程；
- 重复点击不会重复请求；
- 分页不会重置 `historyNextCursor` 到旧值。

### Step 4：移除预览面板私有分页

文件：`ui/src/components/Dialogue/SessionTimelinePreview.tsx`

1. 删除 `TURN_PAGE_SIZE`、`visibleCount` 和 `slice(-visibleCount)`；
2. 不再用 `hasRenderableSessionTrace` 作为分页前置过滤；
3. 渲染当前已加载的全部 turns；
4. “加载更早”改为调用统一分页入口，而不是本地 `setVisibleCount`；
5. 滚动恢复的 `visibleTurnCount` 改用当前真实渲染轮次数。

验证：

- 超过 8 轮的会话能完整显示；
- 点击“加载更早”后新增轮次有轨迹；
- 滚动位置恢复不回归。

### Step 5：统一预览和主区的分页大小

文件：`ui/src/hooks/useSessionTimeline.ts`

1. 将 `limit: 50` 改为共享常量或参数；
2. `useSessionTimeline` 暴露 `loadMore` / `hasMore` / `nextCursor`；
3. 主区和预览共用同一分页语义；
4. 不对已有 run 重复补回放。

验证：

- 主区和预览加载边界一致；
- 预览不再出现“第 9 轮以后必须换一套逻辑”的情况；
- 切换会话后分页状态正确重置。

### Step 6：收口实时合并

文件：`ui/src/components/ChatView/useConversationStream.ts`、`ui/src/components/ChatView/index.tsx`

1. 确认实时帧只对当前 chat 做合并，不整体替换 `chatList`；
2. `visibleChatList` 不再因为“没有可展示轨迹”而跳过派生；
3. 当前 run 的 canonical timeline 投影保留已有账本 items；
4. 同一 `itemId` 的实时帧覆盖旧版本，不重复挂卡。

验证：

- 运行中打开子会话，账本步骤 + 实时步骤同时存在；
- 刷新后不重复、不丢失；
- 工具卡数量与账本一致。

### Step 7：补回归测试

建议新增或修改：

- `ui/src/pages/Home/sessionBootstrap.test.ts`
  - RUNNING run 也补回放；
  - `hasReplay === false` 不补；
  - 单 run 失败不影响其它 run。
- `ui/src/utils/conversationHistory.test.ts`
  - 分页合并后保留本地轨迹；
  - 摘要刷新不覆盖 timeline / tasks / conclusion。
- `ui/src/components/Dialogue/SessionTimelinePreview.test.tsx`
  - 超过 8 轮完整渲染；
  - “加载更早”触发统一分页；
  - 未补回放的轮次不被提前过滤掉。
- `ui/src/pages/Home/Home.session-switch.test.tsx`（如现有测试结构允许）
  - 中途打开运行中子会话，账本步骤 + 实时尾部同时存在；
  - 刷新后结果一致；
  - 左侧列表 / 会话树 / 右侧预览入口轨迹一致。

---

## 7. 验收标准

- [ ] 运行中的子会话从左侧列表打开，首屏能看到已落库的完整轨迹；
- [ ] 最新实时步骤继续追加，不覆盖已有轨迹；
- [ ] 刷新后轨迹与刷新前一致；
- [ ] 已结束子会话打开后轨迹完整；
- [ ] “加载更早记录”后新页有完整过程；
- [ ] 右侧预览不再只显示最后 8 轮；
- [ ] 右侧预览和主时间线分页边界一致；
- [ ] 左侧列表、会话树、右侧预览、Agent 卡下钻四个入口轨迹一致；
- [ ] 不出现工具卡重复、轨迹闪空、先出现后消失；
- [ ] 定向测试、`tsc`、token 检查、构建全部通过。

---

## 8. 风险与规避

### 8.1 账本回放和实时帧重复

风险：运行中 run 同时有账本 items 和实时 items，可能出现同一工具卡两次。

规避：

- 以 `itemId` 为第一身份，`eventSeq` 为第二身份；
- 实时帧只 upsert，不 append 重复项；
- 单测覆盖“账本已有 item + 实时同 item”场景。

### 8.2 运行中回放没有进行中的正文

风险：账本只包含已落库内容，当前流式正文可能为空。

规避：

- 这是预期行为：账本负责过去，实时负责现在；
- 实时帧继续叠加，不把空正文当成“轨迹缺失”；
- 不用实时帧反向清空账本 items。

### 8.3 分页回放请求过多

风险：一页 20 个 run 同时补回放，请求量上升。

规避：

- 复用现有 `runReplayRequestsRef` 去重；
- 并行但有失败边界；
- 只为 `replayAvailable !== false` 的 run 发请求；
- 如后续实测压力大，再增加页内并发上限，不在本计划里提前复杂化。

### 8.4 预览滚动恢复回归

风险：删除本地 `visibleCount` 后，滚动恢复快照字段不匹配。

规避：

- 用当前真实渲染轮次数写入快照；
- 保留 `readWorkspaceTabScroll` / `resolveRestoreScrollTop` 现有协议；
- 增加预览滚动恢复测试。

---

## 9. 验证命令

```bash
pnpm --dir ui test -- src/pages/Home/sessionBootstrap.test.ts
pnpm --dir ui test -- src/utils/conversationHistory.test.ts
pnpm --dir ui test -- src/components/Dialogue/SessionTimelinePreview.test.tsx
pnpm --dir ui exec tsc -b --pretty false
pnpm --dir ui check:tokens
pnpm --dir ui build
```

如果测试脚本路径与仓库实际脚本不同，以 `ui/package.json` 为准，不临时改脚本。

---

## 10. 不在本次范围

- 不重写后端 run / ledger 语义；
- 不新增 SSE 端点；
- 不改变 `Dialogue` 的视觉样式；
- 不重新设计会话树；
- 不为子 Agent 单独增加新的渲染组件；
- 不清理工作区里与本次无关的既有修改。

本次只做一件事：把“运行中会话的历史补齐”和“所有入口的取数、分页、合并”收敛到同一条链路。

---

## 11. 实施结果

已完成：

- `ui/src/pages/Home/sessionBootstrap.ts`
  - 新增 `hydrateConversationWithReplays`；
  - `hydrateSessionWithRunningReplay` 不再排除 RUNNING run；
  - 新增 `hydrateSessionWithReplay` 别名。
- `ui/src/pages/Home/index.tsx`
  - 首屏恢复与会话切换统一走新的回放补齐入口；
  - 分页加载先补该页 run 回放，再合并进会话；
  - 主区与预览统一使用 `SESSION_HISTORY_PAGE_SIZE = 20`。
- `ui/src/utils/conversationHistory.ts`
  - `mergeConversationSummaryPreservingTrace` 支持传入已补回放的分页会话；
  - 新页优先使用已回放 chat，不再用 summary 壳覆盖。
- `ui/src/hooks/useSessionTimeline.ts`
  - 首屏和分页都会为当前页所有可回放 run 加载 canonical source；
  - 新增 `loadMore`、`loadingMore`；
  - 历史页按 requestId 幂等合并。
- `ui/src/components/Dialogue/SessionTimelinePreview.tsx`
  - 删除私有 8 轮分页与“先过滤再分页”；
  - 渲染当前已加载全部轮次；
  - “加载更早记录”改走统一分页入口。
- `ui/src/components/ChatView/index.tsx`
  - 每一轮独立判断是否需要从事实层派生轨迹，不再因为某一轮已有轨迹就跳过其它轮。
- `ui/src/components/ChatView/useConversationStream.ts`
  - 来自账本快照的 RUNNING chat 也从 0 接受实时重放，账本过去与实时现在叠加。

## 12. 验证结果

```text
定向测试：5 个文件，64 项通过
全量测试：233 个文件，2079 项通过
pnpm exec tsc -b --pretty false：通过
pnpm check:tokens：通过，0 violations（473 files scanned）
pnpm build：通过（仅仓库既存的大 chunk / dynamic import 警告）
定向 eslint：0 errors（5 个既存 hook 依赖 warning）
git diff --check：通过
```

未提交、未推送，未改动工作区中与本次无关的既有修改。
