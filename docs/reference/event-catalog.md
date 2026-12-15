---
title: 事件协议目录
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-14
verified_commit: working-tree
scope: stream frames + timeline + hitl + data query + background tasks
source_zread:
supersedes:
superseded_by:
---

# 事件协议目录

## 它解决什么问题

本文列出项目中的主要事件/帧类型来源，帮助开发者区分“业务消息类型”“会话帧事件”“运行控制事件”“数据查询事件”和“后台任务事件”。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentSessionPrinter.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentSessionStreamFrame.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/WorkspaceFileUiEventAdapter.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/model/query/DataQueryEventType.java`
- 保护测试：
  - `ui/src/components/ChatView/streamState.test.ts`
  - `ui/src/utils/chat.test.ts`
  - `ui/src/conversation/protocol/rows.test.ts`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SseEmitterAgentSessionStreamTest.java`

## 事件分层

### 1. 业务消息类型

来源：`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentSessionPrinter.java`。

典型值包括：`tool_call_delta`、`tool_result`、`deep_search`、`result`、`stream_settle`、`ask_user_question`、`plan_approval`、`desktop_control`。

新实时帧不再产生 `resultMap` 信封：工具身份（`toolCallId`、`toolName`、`streamToolKey`、
`argumentsText` 等）直接平铺在事件顶层；`deep_search` / `browser` 的阶段载荷放在显式
`stage` 子对象里。旧的多层 `resultMap` 信封已彻底移除：`StreamPayloadResolver` 只读
扁平 `eventData`、`stage` 与 `toolResult`，不再遍历 `resultMap` 链；前端只消费
`ConversationRow.payload`，不猜信封深度。

### 2. 会话帧事件

来源：`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentSessionStreamFrame.java`、`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentStreamProjection.java`。

典型值包括：`stream.heartbeat`、`stream.follow_idle`、`stream.follow_pending`、`run.failed`。

这部分负责连接生命周期、跟随语义和运行失败信号。

### 3. 会话展示行事件

来源：`Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationProjectionController.java`
与 `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java`。

会话行流固定为 `hello → snapshot → delta*`，空闲期发 `heartbeat`。增量操作包括
`upsertRow`、`appendText`、`updateStatus`、`removeRow` 和 `updateState`；正文增量由
`contentMode` 明确 `append` / `snapshot` 语义。不存在单独的 run timeline SSE。

`notice` 是同一条流上的旁路通知帧，只承载“前端需要立即反应、但不能变成一行”的事件：

| kind | 来源控制帧 | 前端动作 |
|---|---|---|
| `workspace.changed` | `workspace_file` | 只刷新已加载目录：携带 `paths` 时按受影响父目录 `stat`；无 `paths` 时重读已加载目录层，不触发整树扫描 |
| `background.wake` | `run_wake` | 建占位轮 / 订阅新 requestId；typed `origin` / `originMeta` 由快照/增量投影落到 turnHeader |
| `background.settled` | `background_task_settled` | 收敛父卡片、刷新会话级名册与 `backgroundWorks` |
| `background.wake_failed` | `run_wake_failed` | 移除占位轮并提示 |
| `session.title` | `session_title` | 更新当前会话标题与 `titleSource`（AI 生成或用户重命名） |

`notice.seq` 使用投影当前水位，**不推进**增量序号；增量契约仍是
`delta.seq == 本地 seq + 1`。未知 kind 必须忽略，不能报错或断流。

`session.title` 的载荷：

```json
{
  "kind": "session.title",
  "title": "订单接口超时排查",
  "titleSource": "generated"
}
```

来源为 `generated` 或 `custom`；前端按来源优先级合并，`custom` 不会被 `generated` 覆盖。

`session.title` 可能晚于 run 终态到达（首轮 AI 标题异步生成、用户手动改名）。
因此标题服务除了发布 `session_title` 控制帧，还会直接调用
`SessionProjectionService.publishSessionTitleNotice`，让已经打开的会话行观察流在
事件总线订阅结束后仍能收到通知；前端随后更新当前会话标题并刷新近期会话列表。

`workspace.changed` 的载荷：

```json
{
  "kind": "workspace.changed",
  "rootSessionId": "session-root",
  "sessionId": "session-root",
  "paths": ["reports/report.pdf", "assets/chart.png"]
}
```

`paths` 从 `eventData.relativePath`、`eventData.fileInfo[].relativePath` 或
`artifactRefs[].relativePath` 提取并去重；缺失时前端回退为整树重读。

`run.completed`、`run.failed`、`run.stopped` 等状态进入会话控制帧与轮次头，
终态仍以 Ledger 为准。

`run_wake` 携带后台结果轮的 typed 来源：

```json
{
  "origin": "backgroundResult",
  "originMeta": {
    "backgroundSource": "subagent",
    "workId": "task-1",
    "title": "调研模块 A 完成"
  }
}
```

- `ConversationLiveProjector` 收到 `run_wake` 时保留该 typed `origin` / `originMeta`；
  后续内容帧创建 turnHeader 时直接写入，不再只记录 `runKinds` 字符串。
- 空闲会话的后台完成是独立 turn，`origin=backgroundResult`，不生成可见 `userInput`；
  活跃父 run 的后台通知继续走同轮 steer/drain，不新建 turn；HITL resume 继承原 `turnId`，
  `origin` 不被后台结果污染。
- `background_task_settled`、`run_wake`、`run_wake_failed` 与 run 收口帧在同一会话锁内
  刷新 `state.subagents` / `state.backgroundWorks`，不采用异步查库合并，避免并发子 Agent
  查询覆盖。
- `subagent_progress` 只是已有派发行的进度补丁：不创建 turn/row、不单独创造名册身份，
  迟到 progress 不能把已终态条目改回 `running`。
- `subagent_start` / `subagent_end` 是父流中的自包含摘要帧：携带 `delegationId` / `subAgentId`、`childSessionId`、`childRequestId`、`parentToolCallId`、`subagentType`、`description`、`status`，结束帧可带 `summary`；后台 ACK 必须晚于 `subagent_start`。
- `Agent` 工具结果的新模型/账本载荷：前台 `status=completed` + `content` 数组 + usage（`totalTokens` 可选）；后台 `status=async_launched` + `isAsync=true` + `backgroundTaskId` + `childSessionId`。父工具调用在返回 ACK 时即完成，后台终态由任务表、通知与结算帧独立承载。
- 后台任务终态 `background_task_settled` 帧的 `resultMap` 包含 `parentRequestId`、`parentToolUseId`、`taskId`、`status`、`errorMsg`、`childSessionId`、`childRequestId`、`finishedAt`（有值时）；`ai_agent_background_task.total_tokens` 保存子 Agent 真实 token 用量，无真实值时为空。
- 会话级 `backgroundWorks` 元素形状为
  `{ workId, kind: "subagent" | "bash" | "generic", title, status: "running" |
  "resultPending" | "failed" | "cancelled", startedAt?, endedAt?, cancellable?,
  blocked?, anchorRowId?, childSessionId? }`。
- 后台完成通知使用无 `output-file` 的 `task-notification` XML：`<task-id>` 为 agentId，`<tool-use-id>` 关联父调用，`<status>` 为 `completed | failed | stopped`，`<summary>` / `<result>` / `<error>` / `<usage>`（`subagent_tokens`、`tool_uses`、`duration_ms`）。

### 4. HITL yield 事件

来源：`AgentSessionPrinter.isHitlYieldMessageType`。

包括：`ask_user_question`、`plan_approval`、`desktop_control`。

这些事件代表“等待用户输入”，不能被当作普通工具结果消费。

### 5. 数据查询事件

来源：`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/model/query/DataQueryEventType.java`、`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/model/query/DataQueryStreamEvent.java`。

用于数据 Agent chat 的 SSE 阶段输出。它与主 Agent 的 stream frame 是不同协议，不要混用字段名。

### 6. 后台任务事件

来源：`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/adapter/port/BackgroundTaskCompletionEvent.java`、`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/adapter/port/BackgroundTaskUiSettlementEvent.java`、`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/inbox/SessionInboxItem.java`。

用于后台任务完成、UI 收口、inbox wake。它们通常先落账本/inbox，再被投影为前端可见事件。
后台结果轮的持久化来源列 `turn_origin / turn_origin_meta_json` 位于
`ai_agent_dialogue_run`；旧数据缺列时读取侧只做最小归一化
（`trigger_source=background_task` 且无用户输入 → `backgroundResult`），不回填历史。

### 7. 会话树文件同步事件

来源：`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/WorkspaceFileUiEventAdapter.java`。

- `packageType = "workspace_file"`
- `eventType = "workspace.file"`
- 发布目标：根会话 `rootSessionId` 的会话级事件总线
- 帧载荷顶层：`messageType=file`、`fileInfo`、`workspaceOnly=true`、`rootSessionId`、`producerSessionId`、`parentToolUseId`、`subAgentId` 等身份字段（不再包 `resultMap.eventData`）

它是“workspace 变了”的失效信号，不进入时间线、不带 `eventSeq`、不进入回放缓冲。
投影会把帧里的 `relativePath` / `fileInfo` / `artifactRefs` 收敛成
`workspace.changed.paths`：前端通过会话通知总线下发，目录浏览器只对已加载目录里的
受影响路径调用 `stat`，目录变化或 stat 失败时只重读该父目录这一层；未打开工作区时
只记脏标记。后台子 Agent、前台子 Agent 和任意深度嵌套子 Agent 都发布到同一根会话；
漏帧由打开/刷新对应目录层补偿，不触发整树扫描。

### 8. 前端 window 会话事件

来源：`ui/src/events/sessionEvents.ts`。

- `session-run-submitted`：`detail = { sessionId, requestId, source }`，source 为 `session-preview` 或 `agent-preview`。
- `session-run-wake`：`detail = { sessionId, requestId, sourceRunId?, triggerSource?, query? }`。

这两个事件不是 SSE 帧，也不进入 Execution Ledger；它们只用于浏览器内多个预览/面板之间同步刷新和后台 wake 追加。

### 9. 前端 Composer Prompt Context 事件

来源：`ui/src/lib/promptContexts/*`、`ui/src/hooks/useComposerPromptContexts.ts`。

包括 code comment、conversation selection、web element 三类 add/remove 事件。它们只把内容送进输入框，不进入 Agent 协议；最终是否进入 prompt 取决于 `serializeComposerPromptContexts` 生成的尾块。字段级协议见 `docs/reference/composer-prompt-context-contract.md`。

### 10. 会话目录索引失效事件

来源：`ui/src/conversation/data/conversationProjectionSync.ts`。

- `sessions-index`：前端跨标签页的会话目录失效通知；不进入 Execution Ledger，不是 SSE 帧，`detail` 可以为空。
- 消费方 `useRecentSessions` 只在收到该通知后防抖重取一次权威会话列表；当前搜索态不清空服务端搜索结果。
- 它与 `session-run-submitted` / `session-run-wake` 的区别是：后两者关联具体运行身份，`sessions-index` 只表示“目录可能变了，需要重取列表”。

## 关键不变量

- `messageType` 与 `eventType` 不是同一层概念。
- HITL yield 事件不能被终态流吞掉。
- `run.*` 终态必须可被 replay 和 live stream 一致识别。
- 子 Agent 的 `result` 事件带 `parentToolUseId` / `subAgentId`，不能误判为主结论。
- `workspace_file` 是 workspace 失效信号，不是文件真相，也不是聊天消息；消费方不得把它写入时间线或结论，必须以当前打开的目录层或精确 `stat` 结果为准。
- run summary / replay 的 `runKind` 是后台唤醒轮的唯一分类依据；不能再用 `query` 是否为空推断。
- `RUN_PENDING` 表示 run 行尚未创建，是可重试的 pending，不是用户可见失败。
- 数据 Agent SSE 事件独立解析。
- 前端 window 事件必须按 `sessionId` 过滤，否则一个会话的刷新会污染另一个会话。
- `sessions-index` 不携带 `sessionId`，消费方必须把它当全局目录失效信号，且只做一次防抖重取。
- `session-run-submitted` 的 `requestId` 是本轮新请求，`session-run-wake` 的 `sourceRunId` 才是触发它的后台 run。

## 修改检查清单

- 新增事件属于哪一层？
- 是否需要前端投影逻辑？
- 是否需要测试覆盖实时流和历史回放？
- 是否是终态/HITL/控制帧？
- 是否更新本目录？

