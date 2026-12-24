## Context

当前子 Agent 是嵌套执行上下文，不是独立会话：

- `SubAgentContextFactory` 复用父 `sessionId`、`executionRecorder`、`agentRunState`
- `SubAgentPrinter` 把子帧打上 `parentToolUseId` 后写入父投影
- 浏览器只有 `GET /api/agent/session/{parentSessionId}/stream`
- 后台任务靠 `SessionBackgroundTaskHub` 拖住父 SSE；父占位已可释放，但投影仍挂在父 session

参考项目（agentic-rag-platform）是 session-scoped I5：每个子 Agent 独立隐藏 session/run/seq；父流只有 `subagent_start` / `subagent_end`；Dock/详情走控制面。

约束：Execution Ledger 仍是唯一对话真相源；delegation 表只做控制面；不接回 `ai_agent_message*` / transcript 四表；复用已落地的 POST JSON + GET observe。

## Goals / Non-Goals

**Goals:**

- 前台：父时间线只有摘要卡；父模型只看到 summary；父工具等待终态
- 后台：父立刻拿到句柄并可终答；子继续跑；第二句开新父 run 不串卡
- Dock 来自 delegation list；详情来自子会话 history，运行中可跟 child GET stream
- 侧栏不出现子会话；刷新后父回放只恢复摘要卡

**Non-Goals:**

- EventStore persist-before-publish、`{seq,event,payload,apply}`、三路 resume
- `delegationCatalog` / `find_agents` / toolPolicy 交集
- 沙箱文件快照、租约复活跨进程 child run
- 子 Agent HITL（`AskUserQuestion` / 计划审批）
- 把 `ai_agent_background_task` 扩成统一控制面（foreground 不是 background task）

## Decisions

1. **独立隐藏子会话，而不是继续在父流里嵌套打标**  
   子 session 自己的 `sessionId` / `requestId` / `AgentRunState` / `initializeRun` / `SessionEventClock`。  
   *备选*：只把 UI 改成摘要卡、后端仍嵌套 — 第二句串流问题还在，无法对齐参考效果。

2. **血缘只进 `ai_agent_delegation`，子 session 的逻辑父链为空**  
   `session_kind ∈ {conversation, subagent, background}`；`parent_session_id` 列可存审计，但 ContextAssembler / working memory **不得**沿它 hydrate。参考项目 `parent_session_id = null` 就是为了这个。  
   *备选*：只加列不加表 — 前台+后台+CAS 终态+停策略会把 session 头表撑成控制面。

3. **父流只发两条自包含事件**  
   `subagent_start`：`delegationId`、`childSessionId`、`childRequestId`、`parentToolCallId`、`mode`、状态。  
   `subagent_end`：同一 `delegationId` 原地关闭，补 status / summary / duration / error。  
   只有终态 CAS 赢家写 `subagent_end`。`SubAgentPrinter` 不再 delegate 到父 printer。

4. **占位按 session，不按 visitor 含子女**  
   `ActiveAgentRunRegistry.begin`：`kind=conversation` 仍一 visitor 一父 run；子 run 只登记 `bySessionId(child)`，**不**写入 `byVisitorId`。  
   *备选*：visitor 槽含子女 — 后台子会挡住用户第二句，与本期占位拆分目标相反。

5. **父 SSE 不再等后台任务**  
   父 `result` 即可 `stream_settle`。后台进度只在 child stream / 控制面。  
   现有 `SessionBackgroundTaskHub.hasRunning` 拖流逻辑从父 settle 路径删除（TaskOutput 仍可查任务，但改读 delegation）。

6. **详情复用 GET observe，不新造 child SSE 协议**  
   打开 `AgentDetailPanel` 才 `GET /api/agent/session/{childSessionId}/stream`。Dock 不订 child SSE。  
   参考 UI 用轮询；我们已有 observe，live 体验更好且不增加协议。

7. **P1 与 P2 同发布**  
   后端切断嵌套帧后，现网 `parentToolUseId` 投影会空卡。用 feature flag `agent.delegation.isolated-session` 或同一 PR；禁止长期双协议。

8. **回放拆开**  
   父 `ReplayProjector` 只投影 start/end（父 run 不再有子 LLM/tool 行）。子过程 `GET /api/agent/conversation/sessions/{childSessionId}`。

## Risks / Trade-offs

- [P1 先于 P2 合入 → 空卡] → 同 PR 或 flag 默认关；契约测试断言父 observer 收不到子 `tool_call`
- [子会话漏 `session_kind` → 污染侧栏] → 列表 SQL 强制 `session_kind='conversation'`；创建路径单测
- [旧 `parentToolUseId` 测试大面积失败] → 按新契约重写，不保留双路径
- [进程重启丢失 in-memory 子投影] → 与现网一致：详情走 ledger；Dock 显示终态或 failed；租约复活不在本期
- [foreground 等待期间父占位仍占用] → 预期：前台子是同步工具，父 run 必须等 summary；只有 background 释放父槽

## Migration Plan

1. 加 `session_kind` 默认 `conversation`；建 `ai_agent_delegation`；同步 `schema.sql` + `db/migrations/`
2. 后端隔离 + 前端摘要卡同发（flag 可先暗发）
3. 会话列表过滤上线后再创建子会话，避免脏 kind 进侧栏
4. 回滚：停 flag / 回退代码；表可留（不影响 conversation 会话）

## Open Questions

- 无阻塞项。并发上限本期进程内即可，不必一上来 DB unique `active_slot`。
- `ai_agent_background_task` 保留给 TaskOutput 兼容一到两周，读路径切到 delegation 后标 deprecated，不在本期删表。
