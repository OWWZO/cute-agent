# 切会话不再闪断线，结束后的 follow 必须停

> 2026-12-22 核查确认已实现/已被后续重构覆盖（文档状态未回填），归档。

实现这份说明即可。不要扩范围，不要改表结构，不要改 Execution Ledger 语义。后端 `observe idle` 的判定是对的，不要改它。

## 目标

两个会话同时在跑时，来回切换只画本地缓存，并安静地 follow 当前这条。不要把「连接暂时断开，任务仍在后台执行」写上画面，除非用户正在看的这条观察流真的掉了，而且账本仍是 RUNNING。

Run 已经结束、进程里没有活投影、registry 里也没有这个 session 时，follow 收到 `follow_idle` 后收成终态并停住。不要再 GET，后端不要再刷 `observe idle, no live projection`。

## 不要改

- `AgentRunFollowApplicationService.attachSession` 的 IDLE / PENDING / ATTACHED 判定，以及那行 `observe idle, no live projection` 日志。没有活投影且 `findBySessionId` 为空就该返回 IDLE。
- `AgentSessionStreamHub.open` 在 IDLE 时 `completeIdle` 并关流。这帧就是 `follow_idle`。
- 线程池、虚拟线程上限、session 锁、AskUser / 计划审批 / 桌面控制的 CAS 拒绝。
- 缓存命中不打 `getSessionDetail`。空草稿不打详情。侧边栏不加第二条 SSE，也不轮询。
- `planSessionObservation` 的规则。切会话仍先 abort 非当前流；当前这条还在跑或 tip 已是断开语时仍 follow。本文件只修 follow 的提示和停止条件。

## 现状（改这些，别重做一套）

断开文案只有一处常量：`ui/src/components/ChatView/useConversationStream.ts` 的 `CONNECTION_LOST_HINT`。画面上的那句话就是 `chat.tip`。下一帧业务 SSE 或心跳会用 `resolveRunPresence` 把它盖掉，所以看起来「过一会儿又正常了」。

会把 tip 写成这句的路径：

- `scheduleFollowReconnect` 把 `seedChat.tip` 改成 `CONNECTION_LOST_HINT`。之后 `followActiveRun` 用这份 seed 当 `currentChat`，一 flush 就画上去。
- `applyFollowIdleReplay` 在回放状态仍是 `RUNNING` 时写 tip 并 `scheduleFollowReconnect`。
- `handleClose` / `handleError`（follow、发消息、resume 各有一份）在流 EOF 或出错、且 chat 仍像 running 时写 tip 并 `scheduleFollowReconnect`。
- `follow_pending` 同样写 tip 并重连。

`@microsoft/fetch-event-source` 在 `AbortController.abort()` 时 resolve，不调用 `onclose`。所以「切走时 abort」本身通常不会进 `handleClose`。切回去仍能看到这句话，是因为 seed 或上一次真正的 EOF 已经把 tip 写进缓存；`followActiveRun` 又把带这句话的 seed 画回来。新的工具帧再把它盖掉。

`releasedObservationsRef` 只包住 `releaseLiveObservation`。下面这些 abort 没有先放进集合，EOF 仍会写 tip：

- `followActiveRun` 里 `previous.requestId !== requestId` 才 `previous.controller.abort()`。同一个 requestId 的旧 controller 不 abort，留在外面，之后 EOF 仍走 `handleClose`。
- `resumeHitlRun` 里同样只 abort requestId 不同的 previous。
- `sendMessage` 的 `previous?.controller.abort()`。
- `stopActiveRun` 的 `live.controller.abort()`。
- 卸载 effect 里对 `liveStreamsRef` 的 abort。卸载可以写 tip，但不要因此再排 follow。

`follow_idle` 之后服务端还会 `complete()`，所以同一次响应一定会再进 `handleClose`。`applyFollowIdleReplay` 开头会清 timer，但 `handleClose` 的 microtask 不等回放，看到 chat 仍是 RUNNING 就再 `scheduleFollowReconnect`。回放若随后收成 SUCCESS，timer 可能已经被排上，或者页签恢复又踢了一次。循环就是：GET → `observe idle` → `follow_idle` → 再 GET。

页签从后台回来时，`visibilitychange` / `online` 对 `followReconnectContextsRef` 里每条上下文 `scheduleFollowReconnect(..., 0)`。终态没删掉上下文就会立刻再打出那行 idle 日志。

`completeIdle(stream, sessionId)` 的第二个参数是 sessionId，不是 requestId。`follow_idle` 是控制包，前端用闭包里的 run requestId 做回放。不要改成按帧上的 reqId 去查。

## 1. 主动拆流不算断线

文件：`ui/src/components/ChatView/useConversationStream.ts`

抽一个 `markObservationReleased(controller: AbortController)`，只做 `releasedObservationsRef.current.add(controller)`。`releaseLiveObservation` 继续先标记、清 timer、删 follow 上下文、从 `liveStreamsRef` 删掉、再 abort。

下面每一处 abort 之前都要先 `markObservationReleased`：

- `followActiveRun` 的 previous。只要 map 里已有这个会话的 controller，无论 requestId 是否相同，都先标记再 abort，然后绑定新 controller。同一会话不能留两条未标记的流。
- `resumeHitlRun` 的 previous。同上，有 previous 就标记并 abort。
- `sendMessage` 的 previous。
- `stopActiveRun` 的 live controller。用户停止不是断线重连。
- 卸载 effect 里每个 entry。先标记再 abort，避免卸载 microtask 再 `scheduleFollowReconnect`。

`handleClose` / `handleError`（follow、发消息、resume）开头已经看了 `releasedObservationsRef` 的，保持。没看的补上：released 就 return，不写 `CONNECTION_LOST_HINT`，不 `scheduleFollowReconnect`。

`scheduleFollowReconnect` 不要改 `seedChat.tip`。重连上下文只保留会话、requestId 和 seed 内容。

`followActiveRun` 用 seed 构造 `currentChat` 时，如果 `tip === CONNECTION_LOST_HINT`，把 tip 置成 `""`。这句只允许本段 follow 自己的 `handleClose` / `handleError` / `follow_pending`，或回放确认仍是 RUNNING 时写上。不要从旧 seed 再画出来。

## 2. `follow_idle` 独占这次收尾

仍在 `followActiveRun` 的那次 `querySSE` 闭包里加一个 `let sawFollowIdle = false`。resume 那条流同样加。

`applyFollowIdleReplay` 在 await 之前同步做两件事：`sawFollowIdle = true`，并记进一个 `idleResyncRequestIdsRef: Set<string>`（requestId）。回放结束（成功、失败、return）都从 set 里删掉。

这次流的 `handleClose` 和 `handleError`：`sawFollowIdle` 为真则 return。不要写 tip，不要 `scheduleFollowReconnect`。`follow_pending` 不是 idle，保持现在的退避。

`applyFollowIdleReplay` 的回放结果：

- `WAITING_INPUT` 或还有未提交的 AskUser：保持现在的等待态，删 follow 上下文，不重连。
- `SUCCESS` / `FAILED` / `STOPPED` / `TIMEOUT`：保持现在的终态提交。清 timer、删 `followReconnectContextsRef`、`tip` 置 `""`、`loading` 为 false。不要再 follow。
- 没有 hydrated：保持现在的 `markFollowEnded`，不要再 follow。
- 只有状态仍是 `RUNNING` 才 `scheduleFollowReconnect`，并可以写 `CONNECTION_LOST_HINT`。这表示账本还在跑，只是这次没挂上投影。

页签恢复 / `online` 的 `kickReconnect`：某个 requestId 在 `idleResyncRequestIdsRef` 里就跳过。上下文已经在终态路径删掉的，forEach 自然碰不到。不要对已经收完的 run 再发 delay 0 的 follow。

## 3. 验收

- 会话 A、B 的 run 都在跑。从 A 切到 B 再切回 A：先画出切走前的 `chatList`，不出现「连接暂时断开，任务仍在后台执行」。当前这条 follow 挂上之后，新的工具帧照常出现。不请求 `GET /api/agent/conversation/sessions/{sessionId}`。
- 看着一条健康连接时切走再切回：只显示缓存；若计划仍要求 follow（没有未 abort 的活流），follow 不得把断开文案画上去。
- 已经显示断开，浏览器切到后台，等 run 真正结束后再切回来：界面收成终态（成功 / 失败 / 停止，以回放为准），tip 被清掉。后端对这个 session 最多再打一条 `observe idle, no live projection`，不能按重连间隔一直打。
- 账本仍是 RUNNING、只是观察流掉了：仍退避 follow，这句断开文案可以留下。页签恢复可以立刻再试一次，但不能和正在进行的 idle 回放叠成两次 GET。
- `WAITING_INPUT` 或未提交的 AskUser：切走再切回仍不 follow。

## 4. 验证

纯判断放在 `useConversationStream.ts` 已导出的函数旁，或同文件顶部的纯函数，由 `ui/src/components/ChatView/useConversationStream.test.ts` 覆盖。至少：

- released 或已经看到 `follow_idle` 时，关闭计划是不写断开文案、不重连。
- 没看到 `follow_idle`、chat 仍 running、且不是 released：关闭计划才写文案并重连。
- 回放状态 `SUCCESS` / `FAILED` / `STOPPED` / `TIMEOUT` 的计划是停止。`RUNNING` 的计划是重连。`WAITING_INPUT` 的计划是停止且不重连。

```text
cd ui && npx vitest run src/components/ChatView/useConversationStream.test.ts src/components/ChatView/streamState.test.ts
```

不要跑全量 `mvn test` 或全量前端测试。这次不改 Java。后端那行 idle 日志留着，用来确认客户端已经停了。
