---
title: 会话跟随附加与活投影生命周期契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-10
verified_commit: 86e17304
scope: case run follow + projection registry
source_zread:
supersedes:
superseded_by:
---

# 会话跟随附加与活投影生命周期契约

## 结论

`AgentRunFollowApplicationService` 不重新触发 Agent，它只把当前观察者接到已经存在的 run 投影上；活投影优先于账本快照，账本仍在 RUNNING 但投影未 ready 时返回 PENDING。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/AgentRunFollowApplicationService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/SessionProjectionRegistry.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/StaleSessionProjections.java`
- 保护测试：
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/stream/AgentStreamProjectionCompletionTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentSessionStreamHubTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/stream/SessionEventClockTest.java`
  - `ui/src/conversation/data/useConversationProjection.ts`
- 已知漂移：
  - `docs/architecture/runtime/sse-stream.md` 只写 ATTACHED / PENDING / IDLE 三类结果。

## 附加状态机

跟随流程：

1. 先查询 `SessionProjectionRegistry` 的活投影。
2. 有活跃 run 时，优先按 `requestId` 筛选投影。
3. 多个投影按 `eventSeq` 排序回放，保证时间线顺序稳定。
4. 投影未 ready 但账本仍是 RUNNING，返回 PENDING。
5. 没有活投影且没有活跃 run，返回 IDLE。
6. 有活投影且 ready，返回 ATTACHED 并绑定观察流。

## 陈旧投影

`StaleSessionProjections.complete()` 只关闭旧快照投影，不重新读取注册表。这是为了避免已经过期的投影把观察者带回旧 run；新的 attach 必须重新走完整状态机。

## 前端职责

`useConversationProjection.ts` 根据 ATTACHED / PENDING / IDLE 决定是订阅会话行流、
等待还是回查历史。前端不能因为 IDLE 自动提交新 run，否则刷新页面会重复触发 Agent。

## 控制态唯一权威（2026-12-10）

输入框的停止按钮、busy 态和注入判断只读
`ConversationSessionState.control.canStop`，不再读行内容或
`isParentLoopLive(chat)`：

- `control` 未到达时允许回退到本地 `streamLoading`，只用于首帧壳；
- `control` 到达后，`canStop=true` 就显示停止按钮并允许注入，
  `canStop=false` 就立即回到可发送态；
- 中间助手正文出现、当前工具行都完成，都不能推导“run 已结束”；
- `isParentLoopLive` 只保留给展示态，退出控制路径。

停止按钮同时提供 `data-testid="composer-stop"`，E2E 不依赖
“停止”可见文字。

## canonical 单一传输（2026-12-10）

`/api/agent/conversation/sessions/{sessionId}/rows/stream` 是会话展示的唯一实时来源。
旧的 per-session 常驻控制流 `/api/agent/session/{id}/stream?keepAlive=true` 由
`VITE_CANONICAL_STREAM_ONLY` 控制：默认关闭旧控制流，设置 `0` 才回退。

原因不是“少开一条连接更好看”，而是浏览器同源 HTTP/1.1 只有 6 条连接：

- 1 个标签页原本同时持有 `rows`、`keepAlive` 控制流、运行中 `follow` 三条；
- 2 个标签页就是 6 条，普通 `bootstrap` / `/rows` 请求只能排队到 10 秒超时；
- 子 Agent 面板再开子会话 rows 流时，4×2=8 条必现。

传输收敛后：

- `run_wake`、`run_wake_failed`、`background_task_settled` 在
  `SessionProjectionService.LiveSession.apply()` 里转成 `notice` 帧；
- 工作区文件变化不再走 Agent 事件：文件系统 watcher 通过
  `publishWorkspaceWatchNotice` 直接写 live sink，前端 `sessionNoticeBus` 按
  `sessionId` 路由 `workspace.watch`，只刷新受影响目录或预览；
- `notice` 不进入行投影、不落库、不补发；重连后的 `snapshot` 会主动触发
  已显式加载的完整清单缓存同步（未加载时不整树扫描）；
- `notice.seq` 不推进增量序号，避免客户端把旁路通知误判成跳号并重连。

## follow GET 退役与跨标签页单连接（2026-12-10）

canonical 模式（默认）下不再建立 `/api/agent/session/{id}/stream` 的 follow GET：

- `sendMessage`、刷新后续绑、HITL resume 三个入口都由
  `shouldOpenFollowStream()` 门禁；
- run 收口由 canonical 轮次回写旧 `chatList` 的 `loading/status`，
  保证下一轮不会被 `isParentLoopLive` 误判成“父循环还活着”而走注入；
- 停止、busy、HITL 仍读 `sessionState.control` 与 canonical 行。

同一会话的跨标签页连接由 `ui/src/conversation/data/streamLeader.ts` 收敛：

- Web Locks 选出一个 leader，只有 leader 建立 rows SSE；
- follower 通过 BroadcastChannel 消费 leader 转发的原始帧；
- follower 加入时 leader 用本地投影拼一份同 rowId 的当前快照；
- leader 释放后，follower 的 pending 锁自动升级并重新建连；
- Web Locks / BroadcastChannel 不可用时退回“每标签页一条”，不阻断环境。

连接预算（同一会话）：

| 场景 | 现在 |
|---|---|
| 2 个标签页看同一会话 | 1 条 rows SSE |
| 2 个标签页 + 同一子 Agent 面板 | 每个会话 1 条 |
| 无后台任务 | 0 条常驻控制流 |

## 关键不变量

- 跟随不会启动新 Agent。
- 活投影优先于账本快照。
- eventSeq 是回放排序依据。
- PENDING 表示“run 还在，但投影还没准备好”。
- 陈旧投影 complete 后不能被复用。
- `subagent_progress` 只补丁已有派发行，不创建 row / turn；没有派发身份就不成卡。
- `notice` 只触发副作用，不产生 `ConversationRow`；它的 `seq` 不占增量水位。
- follow GET 不是展示事实源；canonical 行流是唯一实时来源。
- 同一会话同一浏览器 profile 只允许一个 leader 持有 SSE。

## 变更记录

- 2026-11-29：根据第 36 轮只读审计新增。
- 2026-12-10：补充控制态单一事实源：`control.canStop` 收口停止、busy 与注入。
- 2026-12-10：新增 canonical 单一传输与 `notice` 帧，旧常驻控制流默认退役。
- 2026-12-10：follow GET 退役；跨标签页 Web Locks 选主，同一会话只保留一条 SSE。
