## Why

后台子 Agent（Agent 工具 `run_in_background=true`）完成后，结果目前只落 `RuntimeBackgroundTaskRegistry`（进程内按 session 共享）+ 推 SSE `tool_result(isFinal)` 给前端 `BackgroundAgentsPanel`，**主 Agent 模型侧完全无感知**：要么模型主动 `TaskOutput` 轮询，要么永远不知道任务已完成。主 Agent 已收尾时更没有任何机制再触发新一轮。

ZCode 的做法是：子 Agent 终态铸成 `<task-notification>` 通知，claim 去重后入会话级通知队列，由 drain 按主 Agent 忙闲分发——忙则 steer 进当前轮的下一 provider 请求，闲则以通知为输入自动开新一轮，用户零操作收到第二条回复。本变更将该机制移植到 Reactor-agent，达到同等使用效果。

前端用户面已就绪（`BackgroundAgentsPanel` 已存在且注释明确对齐 ZCode `@min-[1280px]` 阈值），本变更为纯后端改造。

## What Changes

- `RuntimeBackgroundTask` 增加 `notified` claim（CAS），完成结算与 `TaskOutput` 双路径共用，保证 tool_result 与通知不双投（对齐 ZCode claim 语义）
- 新增 `SessionNotificationHub`（进程内按 session 的通知队列，仿 `SessionBackgroundTaskHub`），跨 run 存活、FIFO、支持批量 drain
- 新增 `TaskNotification` 值对象与 `BackgroundTaskNotificationFormatter`：对齐 ZCode `<task-notification>` XML 形状（字段英文化保持逐字节一致），整体 120k 字符截断
- `BackgroundSubAgentExecutor` 四条完成路径统一收口：claim → format → offer → 三态判活分发
- `BaseAgent.run()` 步进边界（`drainPendingInjectsIntoMemory()` 之后）新增 `drainBackgroundTaskNotificationsIntoMemory()`：通知以 **model-only** 用户消息注入 Memory，多条合并为一条
- `Message` 增加 `modelOnly` 标记；`exportWorkingMemoryDelta()` 过滤，通知不进入用户可见 transcript（对齐 ZCode model-only 合成消息）
- 新增 `BackgroundTaskWakePort`（domain 端口）+ case 层 `BackgroundTaskWakeAdapter`：三态判活（run 存活 / HITL 挂起 / 真结束），真结束时仿 `AskUserResumeApplicationService` 模式 dispatch 续跑轮
- 唤醒轮经 `AgentRunLaunchGate` + `AgentExecutorSupport.execute` 派发，输出走新建 `AgentStreamProjection`，观察者经现有 session SSE / `/run/follow` 收到；无观察者时事件入投影缓冲，迟到挂载可回放
- `AgentDispatchTool` 后台派发回包文案与 `TaskOutputTool` 描述更新：告知模型结果将自动回传，`TaskOutput` 变为可选主动查询
- 崩溃兜底（Phase 5）：ledger `tool_invocation` 终态 + `TasklistPersistencePort` 恢复的 registry 对账补投

## Capabilities

### New Capabilities

- `async-subagent-result-auto-continuation`: 后台子 Agent 终态通知、claim 去重、steer 注入、三态判活、自动续跑轮派发

### Modified Capabilities

- （无既有 openspec/specs 能力条目需 delta；注入点、model-only 与续跑协议随本 capability 一并规定）

## Impact

- **后端 domain**（Reactor-agent-domain）：`RuntimeBackgroundTask`、`SessionNotificationHub`(新)、`TaskNotification`(新)、`BackgroundTaskNotificationFormatter`(新)、`BackgroundTaskWakePort`(新)、`BackgroundSubAgentExecutor`、`TaskOutputTool`、`AgentDispatchTool`、`Message`、`BaseAgent`、`ReactorRuntimeDependencies`
- **后端 case**（Reactor-agent-case）：`BackgroundTaskWakeAdapter`(新)、`BackgroundTaskAutoContinuationApplicationService`(新)、`SessionYieldGate`(新)、`AgentExecutionCommand`(triggerSource 字段，待验证)
- **前端**：无代码改动；验证 `BackgroundAgentsPanel` 对 isFinal 后台 tool_result 的渲染不受影响
- **DB**：无 schema 变更（通知为进程内瞬态；对账复用现有 ledger / tasklist 持久化）
- **明确不做**：定时补偿扫描（对齐 `ask-user-question-continuation` 既定立场）、通知原文进用户可见 transcript、跨进程通知传递（重启后靠对账补投兜底）、branch generation 陈旧过滤（任务按 session 归属，无分支回退概念，与 ZCode 的既定差异）
