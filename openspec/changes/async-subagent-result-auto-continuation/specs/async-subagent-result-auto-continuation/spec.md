## ADDED Requirements

### Requirement: 后台子 Agent 终态必被 claim 且格式化入队

后台子 Agent（Agent 工具 `run_in_background=true`）到达终态（COMPLETED / FAILED / STOPPED）时，系统 MUST 在完成结算路径上以 CAS claim 通知权，claim 成功 MUST 将终态铸造成 `<task-notification>` 格式的通知并入按 session 的 `SessionNotificationHub`。claim 失败（已被 `TaskOutput` 消费）MUST NOT 重复入队。通知 MUST 为自包含内联载荷（不依赖回查任务 registry），整体超 120,000 字符 MUST 截断并追加 `[truncated]` 标记。

#### Scenario: 完成路径入队
- **WHEN** 后台子 Agent 完成且其 `notificationClaimed` 为 false
- **THEN** 系统 claim 成功，格式化 `<task-notification>`（含 task-id/status/summary/result/usage）并入队，ledger 结算与 SSE 推送照常执行

#### Scenario: TaskOutput 先消费则完成路径跳过
- **WHEN** 模型已通过 `TaskOutput` 读取该任务终态（claim 被 TaskOutput 路径占用）
- **THEN** 完成路径的 claim 失败，不再入队，模型不会同时收到 tool result 与通知

#### Scenario: 超长结果截断
- **WHEN** 格式化后的通知超过 120,000 字符
- **THEN** 系统截断至上限并追加 `[truncated]`，XML 结构其余部分保持完整

### Requirement: 通知以 model-only 注入且不进用户可见 transcript

系统 MUST 将通知以 USER 角色、`modelOnly=true` 标记注入 Agent Memory，使其对当轮 provider 请求可见；MUST NOT 将其写入 working_memory 持久化投影（`exportWorkingMemoryDelta` 过滤），冷恢复不回放。用户可见面 MUST 仅由既有 SSE `tool_result(isFinal)` 帧与 `BackgroundAgentsPanel` 承载。

#### Scenario: 当轮可见、持久化过滤
- **WHEN** 通知在 step 边界被 drain 注入运行中 Agent 的 Memory
- **THEN** 当轮后续 provider 请求包含该消息；该轮 working_memory delta 不包含该消息

### Requirement: 主 run 存活时通知 steer 进下一 provider 请求

主 Agent run 存活（`ActiveAgentRunRegistry` 有条目且其 `AgentContext.isTurnClosed()` 为 false）期间，完成事件 MUST NOT 触发新 run 派发；通知 MUST 由主 run 循环的步进边界 drain（`drainPendingInjectsIntoMemory` 之后）注入 Memory，并入下一 provider 请求，使同一轮收尾包含子 Agent 结果。

#### Scenario: 轮次中 steer
- **WHEN** 主 Agent 正在执行第 N 步且第 N 步返回了可执行工具调用（循环继续），此时后台子 Agent 完成
- **THEN** 完成事件判活为「run 存活」不派发；第 N+1 次迭代的 step 边界 drain 将通知并入下一请求

#### Scenario: 无下一步则不 steer
- **WHEN** 主 Agent 第 N 步为纯文本终答（无工具调用，循环将退出）
- **THEN** 通知不进入该轮，交由三态分发（唤醒或排队）

### Requirement: HITL 挂起期间不唤醒，通知由 resume 轮第一步注入

会话存在未决交互（AskUserQuestion / PlanApproval / DesktopControl 处于 PENDING、RESUME_PENDING 或 RESUMING）时，完成事件 MUST NOT dispatch 唤醒 run；通知 MUST 留在 hub。用户回答/批准后启动的 resume continuation run MUST 在其第一步边界 drain 中将通知注入 Memory，使模型在同一轮同时看到用户输入与子 Agent 结果。问题过期或取消后，滞留通知 MUST 由下一个 run 的第一步 drain 交付（不做定时补偿扫描）。

#### Scenario: 挂起期间只入队
- **WHEN** 主 Agent 因 AskUserQuestion 挂起（run 已结束、turnClosed、question 落库 PENDING），后台子 Agent 完成
- **THEN** 完成事件判活为「HITL 挂起」不派发；SSE tool_result(isFinal) 照常推送；通知留在 hub

#### Scenario: resume 轮捎带
- **WHEN** 用户回答挂起问题，resume continuation run 启动
- **THEN** 该 run 第一步 drain 将通知注入，模型在同一 provider 请求中看到答案与子 Agent 结果

### Requirement: 主 Agent 真结束时自动 dispatch 续跑轮

主 Agent 已收尾（无活跃 run 条目、无未决交互）时，完成事件 MUST dispatch 一轮 continuation run：新 requestId、`query=""`、经 `AgentRunLaunchGate` 延迟启动、`AgentExecutorSupport.execute` 异步执行、输出经新建 `AgentStreamProjection` 广播。该 run MUST 在其第一步 drain 拿到通知并生成面向用户的第二条回复，全程无需用户操作。观察者 MUST 经现有 session SSE / `/run/follow` 收到事件，无观察者时事件入投影缓冲供迟到挂载回放。

#### Scenario: 收尾后唤醒
- **WHEN** 主 Agent 上一轮已收尾（registry 空、无未决交互），后台子 Agent 完成
- **THEN** 系统 begin 续跑 run 并 dispatch；该轮第一步注入通知；用户收到第二条回复；`BackgroundAgentsPanel` 与对话流均正常渲染

#### Scenario: 仍有后台任务在跑时保持投影
- **WHEN** 唤醒轮完成但该 session 仍有其他 running 后台任务
- **THEN** 系统 MUST NOT 关闭投影（沿用 `completeProjectionUnlessBackgroundRunning` 语义）

### Requirement: 会话级单 run 不被破坏

唤醒派发 MUST 以 `ActiveAgentRunRegistry.begin()` 为 session 级仲裁：begin 抛 `AgentConcurrentRunException` 说明并发期间已有 run 抢先，系统 MUST 记录日志并回落（通知留在 hub，由该 run 或其后继轮交付），MUST NOT 强制并发起第二个 run。判活 MUST 同时覆盖 run 存活、HITL 未决（含 RESUME_PENDING/RESUMING）两类不可派发状态，闭合「resume CAS 与 begin 之间」的竞态窗口。

#### Scenario: 并发仲裁
- **WHEN** 用户新消息或 HITL resume 恰好与唤醒判活并发
- **THEN** 抢先方持有 registry 条目或未决交互谓词为真，唤醒方不派发，通知由抢先 run 的 step 边界 drain 或其后继轮交付

#### Scenario: 收尾窗口重试
- **WHEN** registry 条目存在但其 `AgentContext.isTurnClosed()` 为 true（run 正在收尾）
- **THEN** 系统有界重试（300ms 间隔、至多 3 次）；仍收尾中则回落，通知等下一轮第一步 drain（后果仅为延迟一轮）

### Requirement: 后台任务工具契约告知自动回传

`AgentDispatchTool` 以 `run_in_background=true` 派发时的回包文案 MUST 告知模型：任务完成结果将自动回传主 Agent 继续，`TaskOutput` 为可选主动查询。`TaskOutputTool` 描述 MUST 同步该语义。回包其余字段（task_id/agentId/childSessionId 等）MUST 保持不变。

#### Scenario: 派发回包
- **WHEN** 模型以 run_in_background=true 派发子 Agent
- **THEN** 回包包含既有 task_id 等字段，且 message 说明结果将自动回传、TaskOutput 可选

### Requirement: 崩溃后终态可对账补投

进程重启丢失内存通知后，系统 MUST 能从持久化侧对账：新 run 启动时经 `TasklistPersistencePort` 恢复的任务 registry 中「终态且未投递」的任务 MUST 被格式化入队，由该轮第一步 drain 交付。ledger `tool_invocation` 终态 MUST 保持既有结算不变。

#### Scenario: 重启补投
- **WHEN** 进程在后台任务终态通知入队后、消费前崩溃，随后会话恢复并启动新 run
- **THEN** 恢复的 registry 中该终态任务被补投通知，新 run 第一步 drain 注入模型
