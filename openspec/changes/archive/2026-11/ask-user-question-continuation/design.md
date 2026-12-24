## Context

现状：`AskUserQuestionTool` 经 `PendingUserQuestionRegistry.awaitAnswers` → `Future.get(timeout)` 阻塞 Agent 工作线程；`AskUserQuestionApplicationService.answer` 仅 complete future。`/run/follow` 只能绑定当前 JVM 的 `ActiveAgentRunRegistry`，不适合跨结束 run 的恢复。

约束：Execution Ledger 为唯一运行主路径；working_memory 投影负责跨轮 hydrate；等待期不得占线程；不做定时补偿扫描。

## Goals / Non-Goals

**Goals:**

- 等待用户输入期间零 Agent 工作线程、零活 `AgentContext`
- 进程重启后仍可凭 DB 断点续跑
- 回答幂等：重复提交不启动第二个 Run B
- 模型侧看到合法 `assistant tool_call → tool result` 协议

**Non-Goals:**

- 定时扫描 `RESUME_PENDING` 自动派发
- 保留原 Agent 栈帧 / 线程等待
- 用 `/run/follow` 续绑已结束的 Run A
- 把完整模型装配 / ToolCollection 序列进 question 表
- 本期改 ExitPlanMode 批准挂起（可后续复用同一模式）

## Decisions

### D1. 持久化断点 + Continuation Run（非挂起线程）

- Run A 捕获 `UserInputRequiredException` → `UserQuestionYieldService` 事务内写 question + `persistTurn` + run/tool=`WAITING_INPUT` → commit 后发 ask 卡片 → 关闭 SSE/释放线程
- Run B 是全新 dispatch：hydrate WM + 追加 tool observation + 恢复瘦 `PlanMode` 快照

Alternatives: 继续 Future 阻塞（否决：占资源、不可跨重启）；把整个 AgentContext 序列化（否决：过大且脆弱）

### D2. Ask 必须是该轮唯一 tool call

- `ToolExecutionPipeline` 在 batch 入口硬校验：含 AskUserQuestion 且 size>1 则拒绝执行
- yield 异常透传，不得吞成普通 tool failure

### D3. ledger `STATUS_WAITING_INPUT=5`

- 语义：执行片段已结束，等待外部输入；不算 RUNNING，不算失败
- 同步 schema 注释、回放/会话统计/前端状态映射

### D4. 附属表 `ai_agent_user_question`（非第二账本）

关键字段：`question_id`、`visitor_id`、`session_id`、`source_run_id`/`source_request_id`、`tool_invocation_id`/`tool_call_id`、`questions_json`、`answers_json`、`status`、`expires_at`、`resume_request_id`、`resume_context_json`

`resume_context_json` 只存瘦快照：`aiAgentId`、`entryAgent`、PlanMode 标量字段（大 plan 正文优先 `planFilePath`）、必要输入引用。不存 ChatClient/工具集/Printer。

状态机（无定时补偿）：

```
PENDING --answer CAS--> RESUME_PENDING --SSE claim--> RESUMING --RunB ok--> ANSWERED
   |                         |                          |
 expire/cancel            前端重连 resume            RunB fail
   v                         v                          v
TIMEOUT/CANCELLED      (再次 claim)                  FAILED
```

### D5. 回答与派发解耦；无定时补偿

- `POST /answer`：CAS `PENDING→RESUME_PENDING`，返回已有或新建 `resumeRequestId`；不启动 Run B
- 前端连专用 resume SSE；连接建立后 CAS `RESUME_PENDING→RESUMING` 再派发 Run B
- 孤儿：会话打开时 listPending / 发现 `RESUME_PENDING` 由前端再连 resume；超时任务仅更新 DB 状态（可选后续），**不**扫库派发

### D6. Run B 输入协议

- 不传原始 user query（避免重复提问）
- hydrate working_memory 后追加 `Message.toolMessage(observation, originalToolCallId, null)`
- observation 复用现有 AskUserQuestion 成功序列化格式

### D7. 会话闸门

- session 存在 `PENDING|RESUME_PENDING|RESUMING` 时，拒绝普通新 query
- 仅允许 answer / cancel / resume

### D8. Yield 收口与成功收口分离

- 不走 `ReactTurnCloseSupport.closeSuccessfulTurn`（避免 SUCCESS result + LTM 成功语义）
- 新增 yield 收口：`persistTurn` + `finishRun(WAITING_INPUT)` + 不发 result

## Risks / Trade-offs

- [前端未连 resume] → 会话停在 RESUME_PENDING；靠重开会话/继续按钮，无自动补偿
- [并行 tool 被拒] → 模型偶发多 tool 时 Ask 失败；用明确错误 observation 引导下轮只发 Ask
- [tool_invocation 二次 finish] → yield 时只标 WAITING_INPUT，Run B 完成后再 SUCCESS；若 ledger 不允许二次 finish，则 yield 用 updateStatus、finish 留给 Run B
- [PlanMode 漏快照] → 错误退出 Plan Mode；强制写入瘦快照并单测覆盖
- [多实例 claim] → DB CAS 保证仅一实例派发 Run B

## Migration Plan

1. 加 `STATUS_WAITING_INPUT` 常量与 schema 注释
2. 建 `ai_agent_user_question` + migration SQL
3. 后端 yield/resume 链路
4. 前端 answer 后接 resume SSE
5. 回滚：功能开关切回旧 Future 路径（可选）；表可保留

## Open Questions

- 超时后是否自动起短 Run B 注入 timeout observation，还是静默 TIMEOUT 等人开新话？（默认静默 TIMEOUT）
- resume SSE 路径命名：`/api/agent/ask-user/resume` vs 通用 `/api/agent/run/resume`（建议挂在 ask-user 下，语义更窄）
