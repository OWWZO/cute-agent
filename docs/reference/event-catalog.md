---
title: 事件协议目录
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-30
verified_commit: 86e17304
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

业务类型仍可能位于 `resultMap.eventData.messageType`（历史帧），但新实时工具帧会同时把
`toolCallId`、`toolName`、`streamToolKey`、`argumentsText` 等业务字段平铺到事件顶层。
行投影统一由 `StreamPayloadResolver` 读取任意深度的旧信封；前端只消费
`ConversationRow.payload`，不再自己猜 `resultMap` 深度。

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

`run.completed`、`run.failed`、`run.stopped` 等状态进入会话控制帧与轮次头，
终态仍以 Ledger 为准。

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

### 7. 会话树文件同步事件

来源：`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/WorkspaceFileUiEventAdapter.java`。

- `packageType = "workspace_file"`
- `eventType = "workspace.file"`
- 发布目标：根会话 `rootSessionId` 的会话级事件总线
- `resultMap.eventData`：`messageType=file`、`fileInfo`、`workspaceOnly=true`、`rootSessionId`、`producerSessionId`、`parentToolUseId`、`subAgentId` 等身份字段

它是“workspace 变了”的失效信号，不进入时间线、不带 `eventSeq`、不进入回放缓冲。
前端收到后重新读取 `GET /api/agent/workspace/files/tree`；后台子 Agent、前台子 Agent
和任意深度嵌套子 Agent 都发布到同一根会话；漏帧由重新读取 workspace tree 兜底。

### 8. 前端 window 会话事件

来源：`ui/src/events/sessionEvents.ts`。

- `session-run-submitted`：`detail = { sessionId, requestId, source }`，source 为 `session-preview` 或 `agent-preview`。
- `session-run-wake`：`detail = { sessionId, requestId, sourceRunId?, triggerSource?, query? }`。

这两个事件不是 SSE 帧，也不进入 Execution Ledger；它们只用于浏览器内多个预览/面板之间同步刷新和后台 wake 追加。

### 9. 前端 Composer Prompt Context 事件

来源：`ui/src/lib/promptContexts/*`、`ui/src/hooks/useComposerPromptContexts.ts`。

包括 code comment、conversation selection、web element 三类 add/remove 事件。它们只把内容送进输入框，不进入 Agent 协议；最终是否进入 prompt 取决于 `serializeComposerPromptContexts` 生成的尾块。字段级协议见 `docs/reference/composer-prompt-context-contract.md`。

## 关键不变量

- `messageType` 与 `eventType` 不是同一层概念。
- HITL yield 事件不能被终态流吞掉。
- `run.*` 终态必须可被 replay 和 live stream 一致识别。
- 子 Agent 的 `result` 事件带 `parentToolUseId` / `subAgentId`，不能误判为主结论。
- `workspace_file` 是 workspace 失效信号，不是文件真相，也不是聊天消息；消费方不得把它写入时间线或结论，必须以 workspace tree 为准。
- run summary / replay 的 `runKind` 是后台唤醒轮的唯一分类依据；不能再用 `query` 是否为空推断。
- `RUN_PENDING` 表示 run 行尚未创建，是可重试的 pending，不是用户可见失败。
- 数据 Agent SSE 事件独立解析。
- 前端 window 事件必须按 `sessionId` 过滤，否则一个会话的刷新会污染另一个会话。
- `session-run-submitted` 的 `requestId` 是本轮新请求，`session-run-wake` 的 `sourceRunId` 才是触发它的后台 run。

## 修改检查清单

- 新增事件属于哪一层？
- 是否需要前端投影逻辑？
- 是否需要测试覆盖实时流和历史回放？
- 是否是终态/HITL/控制帧？
- 是否更新本目录？

