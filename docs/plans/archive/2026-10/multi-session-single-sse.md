# 多会话并发，前端只挂一条 SSE

> 2026-12-22 核查确认已实现/已被后续重构覆盖（文档状态未回填），归档。

实现这份说明即可。不要扩范围，不要改表结构，不要改 Execution Ledger 语义。

## 目标

一个用户可以同时跑多个会话。后端每个会话仍只有一个 run，SSE 断开只解绑观察流，不取消 run。前端任意时刻只订阅当前正在看的那一条 SSE。切会话先用本地缓存把已有内容画出来；如果这条 run 还在跑，或者界面上是「连接暂时断开」，就拆掉死连接并强制 follow。缓存命中时不请求会话详情。

## 不要改

- 线程池、虚拟线程上限、`BoundedVirtualThreadExecutor`。
- AskUser / 计划审批 / 桌面控制里「续跑已被认领」「续跑已在进行中」的 CAS 拒绝。
- 已完成 run 的摘要壳。不要在切换时把全部历史帧拉完。
- 还没写进后端的空草稿：本地有这份会话就继续用本地空壳，不要为了它打详情接口。
- 侧边栏。不要为「运行中」再加一条 SSE，也不要新做轮询。
- `ai_agent_message*`、transcript 四表、`ai_agent_session_memory`。

## 现状（改这些，别重做一套）

后端单飞在 `ActiveAgentRunRegistry.begin`。`byVisitorId.putIfAbsent` 让同一 visitor 的第二路 run 抛 `AgentConcurrentRunException`。`bySessionId` 只是覆盖写入，**现在并没有**按 session 拒绝。`findByVisitorId` 只有本类和 `ActiveAgentRunRegistryTest` 在用。客户端断开走 `detachStream`，不调用 `cancel`，这条已经有测试，保持。

前端跨会话拦截在 `ui/src/components/ChatView/useConversationStream.ts` 的 `sendMessage`：`blockedByOtherRun` 扫别的会话的活流、follow 上下文、快照 loading，命中就提示「已有任务在进行中」并 return。本会话仍在跑时，下面的 `parentLoopLive` inject 路径要留着。

切会话在同文件 `conversation.id` 的 effect，注释写着「切会话不 abort」。`liveStreamsRef` 因此会留下没标记 abort、但已经死掉的 `AbortController`。`hasConversationLiveStream` 看到它就返回 true。

缓存早退在 `ui/src/pages/Home/index.tsx` 的 `handleSelectRecentSession`。`localRecentConversationsRef` 命中就 `setCurrentConversation` 并 return，不请求 `getSessionDetail`。断开提示写在这份快照的 `chat.tip` 上（常量 `CONNECTION_LOST_HINT` = `连接暂时断开，任务仍在后台执行`）。

follow 自动挂载在 `runningFollowKey` effect。key 是 `` `${conversation.id}::${requestId}` ``。切走再切回时 key 经常不变，effect 不重跑；就算重跑，死控制器也会让它直接 return。所以不能靠这个 effect 修重连。F5 能好，是因为走了 `getSessionDetail` + `hydrateSessionWithRunningReplay`，账本仍是 RUNNING 才会 follow。

AskUser / PlanApproval / DesktopControl 的 resume 会用新的 requestId 再 `begin` 同一个 session。让出时 `GptQueryApplicationService.endOccupancy` 已经 `end` 掉旧 requestId。同会话锁不会误伤 resume。如果实现后 resume 被新锁 409，说明让出路径没有 `end`，去补 `end`，不要放宽「一个 session 两个活 requestId」。

## 1. 后端：visitor 锁改成 session 锁

文件：`Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/cancel/ActiveAgentRunRegistry.java`

`begin(requestId, sessionId, visitorId)` 改成：

1. requestId 空白仍抛 `IllegalArgumentException`。
2. 这个 requestId 已经在 `byRequestId` 里，仍返回已有 `ActiveRun`。
3. sessionId 非空，且 `bySessionId` 已经指向**另一个**仍在 `byRequestId` 里的 requestId：抛 `AgentConcurrentRunException`。`activeRequestId` / `activeSessionId` 填那个已有 run。文案继续用 `CONCURRENT_RUN_MESSAGE`。
4. 删掉 `byVisitorId.putIfAbsent` 那段拒绝。同一 visitor、不同 sessionId 必须都能 `begin`。
5. 注册 `byRequestId` 和 `bySessionId` 的其余逻辑不变。visitorId 仍记在 `ActiveRun` 上，供归属和日志使用。

删除字段 `byVisitorId`、方法 `findByVisitorId`，以及 `end` 里对 `byVisitorId` 的 `remove`。没有生产调用方。类注释改成：同一 session 同时只有一个活跃 run；SSE 断开只解绑观察流。`@deprecated begin(requestId, sessionId)` 仍转调三参数方法。

`AgentDispatchService` 以及三个 resume 服务不用改。它们已经会把 `begin` 抛出的 `AgentConcurrentRunException` 变成 409 / 回滚认领。跨会话不再抛；同会话第二路仍然抛。

测试：`Reactor-agent-domain/src/test/java/org/wwz/ai/test/domain/ActiveAgentRunRegistryTest.java`

- 删掉或改写 `shouldRejectSecondRunForSameVisitor`。新用例：同一 visitor、`session-a` / `session-b` 两个 `begin` 都成功。
- 新增：同一 sessionId、不同 requestId 的第二次 `begin` 抛 `AgentConcurrentRunException`，且第二个 request 不进 `byRequestId`。`bySessionId` 仍指向第一个。
- `shouldAllowNewRunAfterEnd` 去掉 `findByVisitorId`。`end("req-a")` 之后，同 session 的新 requestId 可以 `begin`；用 `find` / `findBySessionId` 断言。
- `shouldDetachStreamWithoutCancellingRunWhenClientDisconnects`、`shouldNotLetOldStreamAbortDetachNewStream`、`shouldCancelRunWhenUserExplicitlyStops`、`shouldAllowAnotherVisitorConcurrently` 保持通过。

## 2. 前端：别的会话可以发消息

文件：`ui/src/components/ChatView/useConversationStream.ts`，`sendMessage`。

删除 `blockedByOtherRun` 整段（扫 `liveStreamsRef`、`followReconnectContextsRef`、`conversationSnapshotsRef`，然后 `antdMessage.warning(CONCURRENT_RUN_HINT)` 并 return）。

保留其后的本会话 `parentLoopLive`：还在跑就 inject 或拒绝，不开第二条 POST SSE。后端同会话 409 仍走现有的 `AgentQuerySubmitError.concurrent` 分支，继续提示 `CONCURRENT_RUN_HINT`。那个提示只表示「这个会话还有任务」，不再表示「别的会话在跑」。

## 3. 切会话只留当前这一条 SSE，并强制重挂

不要在 `handleSelectRecentSession` 里取消缓存早退。缓存命中仍然 `setCurrentConversation(localConversation)`，然后 `restoreHitlForSession`。不要在这条路径调用 `getSessionDetail`。

重挂放在 `useConversationStream` 里，因为活流和 follow 都在那里。`runningFollowKey` effect 不够，不要只改它的依赖。

把判断抽成纯函数，放到 `ui/src/components/ChatView/streamState.ts`，并在 `streamState.test.ts` 覆盖。建议签名：

```ts
export type LiveObservation = {
  conversationId: string;
  aborted: boolean;
};

export type ObservationPlan = {
  abortConversationIds: string[];
  followRequestId: string | null;
  clearDisconnectTip: boolean;
};

export function planSessionObservation(input: {
  conversationId: string;
  chats: CHAT.ChatItem[];
  live: LiveObservation[];
  disconnectTip: string;
}): ObservationPlan
```

规则：

- `abortConversationIds`：`live` 里每一个 `conversationId !== input.conversationId` 的条目。当前会话如果要 follow，也把它算进去（下面会先拆再挂）。
- 从 `chats` 里从后往前找目标 chat。`WAITING_INPUT` 或 `hasPendingAskUserQuestion(chat)` 为真：`followRequestId = null`，`clearDisconnectTip = false`。不要把等人回答当成断线。
- 否则，目标是第一条满足下面任一条件、且有 `requestId` 的 chat：`isChatItemFollowable`、`metrics.status === "RUNNING"`、`tip === disconnectTip`。
- 没有目标：`followRequestId = null`。当前会话的 live 条目不要放进 abort 列表。
- 有目标，且当前会话存在一条 `aborted === false` 的 live，并且目标 `tip !== disconnectTip`：视为健康连接。`followRequestId = null`，`clearDisconnectTip = false`，不要 abort 当前这条。其它会话照常 abort。
- 其余有目标的情况：`followRequestId = 目标 requestId`，`clearDisconnectTip = (tip === disconnectTip)`。当前会话的 live 放进 abort 列表。`aborted === false` 的死连接也要 abort，不能因为 `signal.aborted` 还是 false 就留下。

`conversation.id` 变化时的 effect 改成执行这个 plan，替换现在「禁止 abort」的注释：

1. 对 `abortConversationIds` 里每个会话：`controller.abort()`，从 `liveStreamsRef` 删除，清掉对应 requestId 的 follow 定时器和 `followReconnectContextsRef`。这只断前端的 EventSource。后端 `onAbort` 现有逻辑会 `detachStream`，不会 `cancel`。
2. `clearDisconnectTip` 时，把当前会话这份 chat 的 `tip` 设为 `""` 再提交到可见会话。提示是观察流界面状态，不能留在切回来的画面上。不要为此发详情请求。
3. `followRequestId` 非空则调用已有的 `followActiveRun(followRequestId)`。它会从 `lastEventSeq` / `readSessionCursor` 续上，不会重发用户 query。
4. 健康连接：什么都不做，不 follow，不打详情接口。

`followActiveRun` 开头已经会在 `hasConversationLiveStream` 时 return。所以 effect 必须先 abort 再 follow，否则死连接会把新 follow 挡掉。`runningFollowKey` effect 可以留着，作为「没有切会话、但 key 刚变成 RUNNING」的入口；它看到刚绑上的活流会自己 return，不会开第二条。

follow 之后如果账本里的 run 已经不是 RUNNING，沿用现有 `follow_idle` → `resyncAfterFollowIdle` → `commitConversation`。终态替换缓存即可。不要再平行写一套 `getSessionDetail`。缓存未命中的路径保持现状：`getSessionDetail` + `hydrateSessionWithRunningReplay` + `restoreHitlForSession`。

## 4. 验收

- 会话 A 的 run 还在 registry 里时，同一 visitor 的会话 B `begin` 成功。A 不被 `cancel`，也不被 `end`。
- 同一 sessionId 的第二个 requestId `begin` 失败，第一个仍在。
- A 跑着时，前端可以在 B 发消息。不再出现因为「别的会话在跑」而弹出的「已有任务在进行中」。B 自己还在跑时，仍走 inject / 本会话拒绝。
- 看着 B 时，`liveStreamsRef` 里只有 B 这一条未 abort 的流。A 的 Agent 继续写 Ledger。
- A 的 SSE 断开后，切到 B 再切回 A：先画出断开前的 `chatList`，不请求 `GET /api/agent/conversation/sessions/{sessionId}`，「连接暂时断开」被清掉，并 `followActiveRun`。不需要 F5。
- A 的连接仍然健康时，切走再切回只显示缓存，不 follow，不打详情接口。
- A 在 `WAITING_INPUT` 或还有未提交的 AskUser 卡片：切走再切回不 follow。`restoreHitlForSession` 仍执行。
- 没有本地缓存的历史会话，仍然走详情 + RUNNING run 的 replay。
- 本地空草稿切走再切回，不打详情接口。

## 5. 验证命令

```text
mvn test -pl Reactor-agent-domain -Dtest=ActiveAgentRunRegistryTest -DskipTests=false
```

```text
cd ui && npx vitest run src/components/ChatView/streamState.test.ts
```

`streamState.test.ts` 至少覆盖：跨会话 abort、同会话死连接（`aborted: false` 且 tip 为断开语）会进入 abort 并给出 `followRequestId`、健康连接不 follow、`WAITING_INPUT` / pending AskUser 不 follow、仅 `RUNNING` 且没有活流时 follow、没有目标 chat 时不 abort 当前流。

不要为了这次改动去跑全量 `mvn test` 或全量前端测试，除非上面两条失败且失败点在这次改过的文件里。
