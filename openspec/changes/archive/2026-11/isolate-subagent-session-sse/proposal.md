## Why

父/子 Agent 目前共用一条 session SSE：子 token、工具和进度打 `parentToolUseId` 后嵌进父流。父答完后第二句会和新后台投影抢同一条流，前端只能靠 `reqId` 手工分流，出现后台卡消失或复制。参考项目用独立隐藏子会话，父流只收 `subagent_start/end`，展示才稳定。

## What Changes

- 子 Agent 改为独立隐藏 session + 独立 ledger run + 独立 event seq；血缘只进控制面，不进工作记忆 fork
- 新增 `ai_agent_delegation` 控制面（非第二套账本）：foreground/background、句柄、CAS 终态、停策略
- `ai_agent_dialogue_session` 增加 `session_kind`；侧栏只列 `conversation`
- **BREAKING** 父 GET stream 不再承载子 `tool_call` / `result` / `subagent_progress`；只发 `subagent_start` / `subagent_end`
- 子 live 走 `GET /api/agent/session/{childSessionId}/stream`；详情打开才连
- 占位改为 session 维：子 run 不占 visitor 父槽；父 `result` 即可 settle，不再用后台任务拖父 SSE
- Dock 改读 delegation list；详情读子会话 history / child stream
- 父 history 只回放摘要卡；子过程按需拉子会话
- 不搬 EventStore envelope、delegation catalog、沙箱快照、三路 resume

## Capabilities

### New Capabilities

- `subagent-delegation-control-plane`: 隐藏子会话、delegation 记录、session 占位、停策略、列表过滤
- `parent-child-sse-isolation`: 父流只 start/end；子帧只进 child session stream
- `subagent-task-ui`: Dock/详情/回放改为控制面 + 子会话，不再从父 chat 嵌套投影

### Modified Capabilities

- （无独立既有 capability 需 delta；行为变更集中在新 capability）

## Impact

- Backend: `AgentDispatchTool`、`SubAgentRunner`、`SubAgentContextFactory`、`SubAgentPrinter`、`AgentSessionPrinter`、`SessionProjectionRegistry`、`ActiveAgentRunRegistry`、`GptQueryApplicationService`、`ExecutionLedgerRunSupport`、`ReplayProjector`
- API: 复用 GET session stream；新增 `/api/agent/session/{id}/delegations`、`/api/agent/delegation/{id}`、`/api/agent/delegation/{id}/stop`
- Frontend: `useConversationStream`、`BackgroundTasksDock`、`subAgentChat`、`AgentDetailPanel`、history hydrate
- Persistence: `ai_agent_delegation` + `ai_agent_dialogue_session.session_kind`；ledger 仍是唯一对话真相源
- 同 PR 或 feature flag：P1 后端隔离必须与 P2 摘要卡一起上，否则现网 UI 空卡
