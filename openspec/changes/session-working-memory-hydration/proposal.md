## Why

当前单会话多轮上下文的做法是：从 Execution Ledger 拼出 `historyDialogue` 大字符串，再通过 `BaseAgent.injectHistoryDialogue(...)` 塞进 **system prompt**。这与本轮 `Memory`（真正的工作记忆消息列表）是两套机制，既丑陋也容易造成指令/历史混杂、token 放大、和模型对话协议不一致。

现在需要把「跨轮历史」升级为与工作记忆同一套语义：上一轮（及更早）可恢复的对话事实进入 MySQL 可加载形态，下一请求启动时 **hydrate 回 `Memory` 消息列表**，而不是继续当 system 文本注入。

**一等目标：高 Prompt Cache 命中率。** 跨轮上下文必须以「稳定前缀 + 尾部追加」形态进入 LLM 请求，避免每轮改写 system 导致 cache 失效。

## What Changes

- 新增「会话工作记忆注水（hydration）」能力：下一请求进入 ReAct / PlanSolve 前，把同 `sessionId` 的历史上下文加载为 `List<Message>`，经 `preloadMemory(...)` 填入本轮 `Memory`。
- 收敛跨轮上下文入口：默认 **不再** 把完整历史对话大段注入 system prompt；system prompt 只保留角色/规则/工具说明等指令，并尽量跨请求保持字节级稳定。
- 历史来源仍以 **Execution Ledger 为唯一事实真相源**（run / llm_invocation / tool_invocation / artifact），不回接 `ai_agent_message*`，也不复活 transcript 四表。
- 新增 **message 行表** 持久化可 hydrate 的工作记忆：`ai_agent_working_memory_turn` + `ai_agent_working_memory_message`（一行一条消息，清晰可查）；run 成功后投影写入，下一请求按序加载。
- 行表是 **ledger 投影**（可丢弃），不是第二套执行账本，也不是前端回放源；**首期无 READY 行则空历史（不做 ledger rebuild）**。
- **首期范围**：React + PlanSolve 一并接入；FAILED/STOPPED 投影写到最后一个完整 tool pair。
- 明确 token/窗口策略：hydrate 后的工作记忆与本轮新增消息共享预算，超限时按「更旧 turn 整轮丢弃」裁剪。
- **Prompt Cache 友好约束**：历史消息只追加、不重写旧 content；system/tools 尽量稳定；动态字段（query/date/files）优先离开 system。
- 保留现有 ledger 写入与 history **回放投影**（前端展示）链路；本 change 只改「给 LLM 的跨轮上下文」形态。

## Capabilities

### New Capabilities
- `session-working-memory-hydration`: 将同会话历史上下文以 `Memory` 消息列表形态加载/保存，供下一请求与工作记忆同一逻辑消费。

### Modified Capabilities
- `session-context-memory`: 从「拼 `historyDialogue` 注入 system prompt」演进为「可选兼容 + 默认改为 hydrate 工作记忆」；`buildHistoryDialogue` 不再作为主推理注入路径。

## Impact

- **domain**：`Memory` / `BaseAgent` 初始化、`SessionContextMemoryService` 职责扩展或拆分、消息投影模型。
- **case**：`ReactAgentExecuteStrategy` / `PlanSolveAgentExecuteStrategy`  enrichment 从 `setHistoryDialogue` 改为工作记忆注水。
- **infrastructure**：ledger 查询复用 + working_memory turn/message DAO/Mapper。
- **app**：`schema.sql`、Mapper XML、边界/集成测试。
- **非目标**：不改前端 SSE 协议、不改 history replay 展示链路、不把完整 tool 正文/文件正文无脑塞进 Memory。
