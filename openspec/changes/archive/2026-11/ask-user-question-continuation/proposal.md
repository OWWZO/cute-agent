## Why

当前 `AskUserQuestion` 在 Agent 工作线程上 `Future.get` 阻塞等待用户回答，长时间占用线程与堆上的 `AgentContext`，进程重启后挂起问题全部丢失。需要改为「持久化断点 + continuation run」，等待期零线程，回答后新起 Run B 继续。

## What Changes

- AskUserQuestion 改为抛出让步异常，不再阻塞等待；Run A 落库断点后结束并释放线程
- 新增交互附属表 `ai_agent_user_question`（非第二套账本）
- ledger 增加 `STATUS_WAITING_INPUT=5`；源 run / tool_invocation 进入等待输入态
- 回答接口 CAS 幂等写入 answers + `resumeRequestId`；前端连专用 resume SSE 后 claim 并派发 Run B
- Run B hydrate working_memory，补入原 `toolCallId` 的 TOOL observation，从下一轮 LLM 继续
- 会话存在未决问题时拒绝普通新 query，只允许 answer/cancel/resume
- **不**引入定时补偿扫描；孤儿靠会话重开 / 前端重连 resume 兜底
- **BREAKING（行为）**：回答后不再唤醒原 JVM 线程；依赖持久化续跑与 resume SSE

## Capabilities

### New Capabilities

- `ask-user-question-continuation`: AskUserQuestion 让步、断点持久化、回答 CAS、resume claim 与 Run B 续跑协议

### Modified Capabilities

- （无既有 openspec/specs 能力条目需 delta；ledger 状态与会话闸门随本 capability 一并规定）

## Impact

- 后端：`AskUserQuestionTool`、`ToolExecutionPipeline`、ReAct/PlanSolve 收口、`AskUserQuestionApplicationService`、ledger 常量/schema、working memory persist、新增 resume 入口
- 前端：`AskUserQuestionCard` / `askUserApi` 在 answer 后连接 resume SSE
- DB：`schema.sql` + migration；`ai_agent_dialogue_run.status` 注释扩展；新表 `ai_agent_user_question`
- 明确不做：定时补偿任务、复用 `/run/follow` 绑旧 ActiveAgentRun、序列化完整 Agent 栈帧
