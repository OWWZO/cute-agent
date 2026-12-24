---
title: 对齐 ZCode 的会话权威模型（恢复 / 准入 / 队列 / 跨标签 / 子 Agent）
type: plan
status: active
owner: wwz
created: 2026-12-16
last_reviewed: 2026-12-16
scope: ui + case + domain + trigger + infrastructure + docs
---

# 对齐 ZCode 的会话权威模型

> 2026-12-22 王确认免验收，直接归档。

## 0. 结论

ZCode 不是靠“多补几个前端状态”避免这些问题，而是把五件事收进同一条服务端权威链路：

1. **输入准入**：所有发送都是同一种 input intent，客户端只表达“想怎么发”，
   由 CLI 裁决 `startNow / enqueue / guide / choice / reject`。
2. **乐观层**：客户端只保留“已上行、未确认”的命令线索，快照一确认就回收，
   不产生第二份会话事实。
3. **完整快照**：`control / queue / pendingInteractions / subagents / plan` 与 rows
   在同一个 snapshot 里整体替换，刷新一次恢复。
4. **恢复首帧**：pane 绑定在模块加载阶段同步读取，先绑定 session，再进入
   `connecting`，不会先画欢迎页。
5. **会话索引**：workspace 的 sessions-index 是独立 snapshot/delta 主题，
   侧栏不靠“挂载时拉一次列表”。

本项目的 rows snapshot/delta、per-session 连接共享、命令对账已经具备；
缺的是上述 1、2、4、5，以及子 Agent 的服务端投影。

## 1. ZCode 的真实实现

### 1.1 输入只有一种 intent

`D:/zcode/zcode/ZCode-main/packages/shared/src/zcode-protocol-v4/input-intent.ts`

- `requested`：`auto / startNow / queue / guide`
- `admitted`：`startNow / queue / guide`
- `fallbackReasonCode`：裁决回退原因
- `admissionSeq / queuePosition`：服务端准入顺序
- `steer.state`：`submitting / steering / guided / fellBack`
- `dispatch.state`：`admitted / queued / reserved / promoting / drained`

文件头写明：queue / guide / runtime / transcript 只能携带同一个 intent，
不允许各层重建字段。

ZCode 前端发送只调用 `sendText`，不自己判断“该注入还是该开新 run”：

- `packages/ui/src/v4/SessionPane.tsx`：`handleSendText` 统一走
  `dispatchSubmissionCommand("sendText", ...)`。
- `packages/ui/src/v4/ConversationComposer.tsx:1125`：
  “guide 是 CLI 已授权的 busy 输入路由，是否最终 steer 或回退 queue 由命令层裁决”。

### 1.2 输入路由是服务端投影

`packages/shared/src/zcode-protocol-v4/snapshot.ts:163`

```text
mode: startNow | enqueue | guide | reject | choice
```

- `choice` 只出现在 `completed + queue>0 + autoDrain=false`；
- 客户端据此弹“清空 queue 后发送 / 保留 queue 立即发送”；
- `heldQueueDisposition` 是显式命令参数，不是前端猜的隐式恢复。

CLI 侧 `apps/zcode-cli/packages/core/src/runtime/methods/steering.ts`：

- held queue 的权威在事件日志，不在内存；
- `setAutoDrain` 只翻转授权位，并追加 `QueueAutoDrainChanged`；
- `clearQueueAndSend` 走 `discardHeldPendingInputById / clearAllPendingInputs`。

### 1.3 乐观层只做“待对账”，不做事实

`packages/ui/src/v4/conversationProjectionStore.ts:1`

- snapshot 整体替换，不 merge；
- delta 只接连续 seq，断档不猜；
- 除 optimistic overlay 外，store 不产生 conversation 事实。

`packages/ui/src/v4/pendingCommandRegistry.ts:1`

- 上行前先持久化 command envelope；
- `reconcileSnapshot` 只在 queue item `sourceCommandId` 或
  `userInput.sourceCommandId` 出现后收口；
- 永远不自动重放。

这正好补上我们“提交后没有 canonical 行，停止就空轨迹”的窗口。

### 1.4 恢复首帧同步绑定

`packages/ui/src/v4/paneLayoutStore.ts:25`

```text
const persistedPaneLayoutAtModuleLoad = readPersistedPaneLayout();
```

`packages/ui/src/v4/usePaneSessionPersistence.ts`：

- 只有同一 renderer reload 的首次 workspace 恢复 pane 绑定；
- 冷启动和 workspace-only 入口进入草稿；
- 恢复走与用户点击任务列表同一条 `selectSession` 路径。

`packages/ui/src/v4/SessionPane.tsx:3677`

```text
connecting = sessionId !== null && (status === "connecting" || snapshot === null)
```

只要 sessionId 已绑定，就先进入 connecting，不会落到 welcome/draft。

### 1.5 会话索引是独立主题

`packages/ui/src/v4/sessionsIndexStore.ts:1`

- snapshot 全量替换；
- delta 只在 `fromSeq === watermark` 时 apply；
- 断档重订阅，由服务端裁决 resume/snapshot；
- 侧栏实时拿到 `session.upserted / session.removed`。

这不是“跨标签自动把 B 切到 A 的当前会话”。ZCode 的每个 pane 仍有自己的
session 绑定；它解决的是**列表和运行态不陈旧**，不是强制所有窗口跟随。

### 1.6 子 Agent 是会话投影的一部分

`packages/shared/src/zcode-protocol-v4/snapshot.ts:395`

```text
subagents: {
  revision,
  childSessionIds,
  running: [...],
  endedTotal
}
```

入口是否显示、显示几个，读这份投影，不从已加载的 chat rows 反推。

### 1.7 停止是显式终态

`packages/shared/src/zcode-protocol-v4/rows.ts:58`

- `turnHeader.state: running | completedSuccess | completedInterrupted | failed`
- `assistantText.state: streaming | complete | interrupted | failed`
- `toolCall.status` 包含 `cancelled`

用户停止后，轮次和用户输入已经在账本里，不会因为 assistant 没有输出就变成
“没有可展示轨迹”。

## 2. 与本项目的差距

| 能力 | ZCode | 本项目当前 | 影响 |
|---|---|---|---|
| 恢复首帧 | 模块加载同步读 pane 绑定 | bootstrap effect 回来才切会话 | ISSUE-001 欢迎页闪烁 |
| 输入路由 | CLI 统一裁决 `inputRouting` | 前端 `isParentLoopLive` 预判 inject | ISSUE-003/012 语义不稳 |
| 队列项 | 单一 intent + admissionSeq + dispatch | Inbox 状态 + 前端只读投影 | 中间消息可能看似消失 |
| 乐观层 | pending registry + snapshot 对账 | 只有 command 对账，没有会话占位 | 停止/失败后空轨迹 |
| 撤销 | `editUserQuery` 服务端命令 | 只删本地 chatList + 视图过滤 | ISSUE-005 刷新后旧轮回来 |
| 会话索引 | sessions-index snapshot/delta | 挂载时拉列表 + 本标签收口刷新 | ISSUE-004 另一标签不更新 |
| 子 Agent | snapshot.subagents | 从 chatList 派生 roster | ISSUE-006/007 入口/计数不稳 |

## 3. 分阶段实施

### P0 首帧恢复（已完成 2026-12-16）

- `readInitialViewedSessionId` 只在 renderer reload 时消费恢复指针。
- `Home` 用该 sessionId 初始化 `currentConversation` 与
  `committedSessionId`，首帧直接进入 ChatView connecting。
- 冷启动、新建任务、显式清指针行为不变。
- 验收：刷新不再先出现 `Let's build`；TODO 补真实 Ego 用例。

### P1 准入即事实 + 乐观层（已完成 2026-12-16）

目标：用户提交成功的那一刻，就有一条可恢复的 turn/userInput 事实。

后端：

- `submitAgentQuery` 在返回 accepted 前持久化 run 的 `turnId / queryText`；
- live projector 首帧必发 `turnHeader + userInput`，即使还没有任何模型输出；
- stop 只把 turn 改为 `completedInterrupted`，不能回滚成 0 行。

前端：

- 在 projection store 增加 `optimisticCommands`（记录 `commandId / sessionId /
  requestId / text / requestedDelivery`）；
- 渲染层把未对账命令显示成 provisional turn；
- snapshot 出现同 `requestId` 或 `sourceCommandId` 的 userInput / queue item 后回收；
- stop 接受后，provisional turn 标成 interrupted，直到 canonical turn 到达。

验收：

- 发长任务 1 秒内停止，仍显示用户 prompt + “已停止”，刷新后一致；
- 提交后刷新，不依赖旧 chatList 也能恢复用户输入。

落地：

- `AgentExecutionRecorderImpl.createRun` 按 requestId 幂等复用准入阶段落下的 run；
- `GptQueryApplicationService.persistAcceptedRun` 在返回 accepted 前写入
  turnId/queryText；
- 前端新增 `optimisticCommands`：提交即生成临时轮次，快照按 turnId /
  sourceCommandId / 队列 clientMessageId 回收；
- stop 接受后临时轮次原地收敛为 `CANCELLED` + `runOutcome=stopped`。

### P2 单一入站路由（已完成 2026-12-16）

目标：前端不再猜 inject。

后端：

- `ConversationSessionState` 增加 `inputRouting`（`startNow / enqueue / guide /
  choice / reject` + `reasonCode`）；
- `sendText` 命令接受 `requestedDelivery`，响应返回
  `requested / admitted / fallbackReasonCode / admissionSeq / queuePosition`；
- stop 后 `autoDrain=false`；新消息返回 `choice`，由用户显式选择清空或保留。

前端：

- 删除 `isParentLoopLive` 参与发送路由的分支；
- 所有发送走同一个 `sendText`，只消费服务端回执；
- 队列项以 `queueItemId + sourceCommandId` 为稳定身份，折叠摘要展示全部条目。

验收：

- ISSUE-003：停止后发新任务，旧队列要么显式保留、要么显式清空，不再隐式消费；
- ISSUE-012：快速连发三条，三条都能在队列或时间线找到稳定身份；
- ISSUE-002：折叠摘要不再只显示第一条。

落地：

- `ConversationSessionState` 增加 `inputRouting {mode, reasonCode, queueSize}`；
  HELD 队列存在时 `queue.autoDrain=false`，路由为 `choice`；
- 删除 `useConversationStream` 中 `isParentLoopLive` 的发送预判，所有发送走同一
  `sendMessage`，由后端决定 guide / enqueue / new run；
- `choice` 时前端用 sonner 提供“清空后发送 / 保留并发送”两个显式动作。
- 2026-12-14 补齐：`SessionQueueBar` 折叠摘要由 `queue.items` 全量派生，
  不再固定取第一条；两条 HELD 消息会同时出现在折叠态。
- 2026-12-14 补齐：`ToolGroup` 折叠态按 `tool-group:<sessionId>:<rowId>` 持久化，
  子 Agent 详情和会话轨迹预览默认展开已完成轮次的工具组，避免“运行中挂载就展开、
  完成后再挂载就只剩步骤标题”的假随机差异。

### P3 实时会话索引（已完成 2026-12-16，采用方案 B）

目标：另一个标签页不需要手动刷新侧栏。

方案 A（对齐 ZCode，推荐）：

- 新增 workspace sessions-index 的 snapshot/delta 主题：
  `session.upserted / session.removed`，带 `logEpoch + seq`；
- 侧栏只读该投影，不再在挂载/收口时拉列表。

方案 B（最小可行）：

- 复用 BroadcastChannel 广播 `session-created / session-updated`，
  其他标签页收到后合并摘要并刷新列表；断档时重新拉一次全量。

验收：

- 标签 A 新建任务并发首条消息，标签 B 侧栏在 1 秒内出现该会话；
- 不要求标签 B 自动切换主区，ZCode 也不这样做。

落地：

- 复用现有 BroadcastChannel，新增 `sessions-index` 变更广播；
- `useRecentSessions` 收到广播后 300ms 去抖重取一次权威列表；
- 不在广播里携带目录内容，避免两个标签页各自拼一份摘要。

### P4 子 Agent 服务端投影（已完成 2026-12-16）

目标：树入口和计数不依赖 chatList 是否加载完整。

后端：

- `ConversationSessionState` 增加
  `subagents { revision, childSessionIds, running, endedTotal }`；
- 派发/完成/失败都推进 revision；
- 冷快照和实时增量同源。

前端：

- 树按钮只看 `childSessionIds.length > 0`；
- 计数区分“直接子 Agent / 全部会话”，或统一显示全部；
- 点击下钻只用 childSessionId，不再从行 payload 合成身份。

验收：

- 三层树刷新后入口仍在；
- 五会话树显示 5，而不是只显示 2 个直接子节点。

落地：

- 后端 `ConversationSessionState.subagents` 已由行投影归约；
- 前端新增 `mergeSubAgentProjection`：入口、计数以投影的 childSessionIds/running
  为准，名册只负责展示细节；投影有身份但名册缺父卡时生成最小可下钻条目。

### P5 账本级撤销/编辑（已完成 2026-12-16）

目标：撤销不是视图过滤。

- 新增 `editUserQuery` 命令：服务端 rewind + 重跑，返回新 `sourceCommandId`；
- 旧 turn 由服务端标记 superseded 或移除，前端不维护 `undoneTurnId`；
- 刷新后旧轮不会回来，也不会和新轮并排。

验收：

- ISSUE-005 全链路：撤销 → 编辑 → 重发 → 刷新，只有新轮；
- 会话标题、终答身份、任务复盘都指向新 `requestId`。

落地：

- 新增 `POST /api/agent/sessions/{sessionId}/rewind`，只允许撤销最后一轮且已结束；
- 服务端软删除该 turn 的时间线与 run 行，并从剩余 run 重算会话汇总
  （run_count / finished / failed / latest_request_id / status / last_active_at）；
- 前端删除 `undoLastUserTurn` 与 `undoneTurnId`，成功后重新拉投影快照。

## 4. 不做的事

- 不照搬 ZCode 的文件名和 React 目录结构。
- 不为了“像 ZCode”而删除 Inbox 持久化；ZCode 的 queue 不持久化是它的产品裁决，
  本项目可以保留持久化，但必须只投影一份权威事实。
- 不要求所有标签页自动跟随同一会话；只要求会话索引和运行态不陈旧。
- 不在本轮引入二进制 wire codec 或 workspace 单连接。

## 5. 验收矩阵

| 用例 | 期望 |
|---|---|
| 运行中刷新 | 首帧不出现欢迎页，恢复 loading 后显示同一会话 |
| 1 秒内停止 | 保留 prompt + interrupted 轮次，刷新一致 |
| 停止后发新任务 | 队列语义显式，旧指导不会静默丢失 |
| 连续发三条 | 每条都有稳定身份，不吞中间消息 |
| 标签 A 新建会话 | 标签 B 侧栏 1 秒内出现，不自动切主区 |
| 三层 Agent 树刷新 | 树入口存在，计数 5 |
| 撤销并编辑重发 | 刷新后只有新轮 |

## 6. 执行顺序

1. P0 已完成，补真实浏览器复验。
2. P1 先做后端 admission + 前端 optimistic overlay。
3. P2 再删前端 inject 预判，切到 `inputRouting`。
4. P3、P4 可以并行。
5. P5 最后做，避免在旧 chatList 上继续加逻辑。

## 7. 本轮验证

- `mvn -q -pl Cute-agent-app -am compile -DskipTests`：通过（包含 app/trigger/case/domain/infrastructure）。
- `mvn -pl Cute-agent-case -am test -Dtest=ConversationSessionStateInputRoutingTest,ConversationRewindApplicationServiceTest,AgentExecutionRecorderCreateRunTest -Dskip.tests=false`：
  domain 5 个、case 4 + 3 个用例全部通过。
- `npx tsc -b --pretty false`：通过。
- `npx vitest run src/conversation src/components/ChatView src/utils/chat src/pages/Home`：
  61 个文件、542 个用例全部通过。
- `npx eslint` 变更文件：0 error；仅 `useConversationStream.ts` 既有 exhaustive-deps
  warning 5 条。
- 2026-12-14 展示层补齐：`SessionQueueBar.test.tsx`、`ToolGroup.test.tsx`、
  `ConversationTurnView.test.tsx` 共 31 个用例通过；
  `npx vitest run src/conversation src/components/ChatView src/components/Dialogue`
  73 个文件、661 个用例通过；`npx tsc -b --pretty false` 通过。

## 8. 尚未做的真实浏览器验收

- 本轮没有启动后端 + MySQL，也没有跑 Ego Lite 真实刷新/停止/多标签矩阵；
  上面的验证均为编译、单测和前端类型检查。
- 上线前仍需按 `docs/e2e/chatview-e2e-issue-ledger.md` 复验：
  运行中刷新、1 秒内停止、停止后发新任务、标签 A 新建/标签 B 侧栏、
  三层 Agent 树、撤销后刷新。
