---
title: TaskStop 与后台子 Agent 递归取消契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-22
verified_commit: working-tree
scope: TaskStop tool + child agent cancellation + settlement
source_zread:
supersedes:
superseded_by:
---

# TaskStop 与后台子 Agent 递归取消契约

## 它解决什么问题

`task_stop` 不是停止 Todo，也不是用户 `/stop`。模型面按 `agent_id`（子 Agent 的 `agentId`）停止当前 Agent 的直接子 Agent，或按 `session_id` 停止 `exec_command` 启动的 shell 会话；取消令牌传播和父侧结算都有严格边界。两条路径最终共用 `RunCanceller.cancel(scope, reason)`，只是 scope 和原因码不同。

## 适用范围

- `TaskStop` 工具的参数、权限和返回字段。
- 后台子 Agent 的单任务停止与旧参数兼容。
- `task_stop` 与 `user_stop` 两种取消原因的传播差异。
- 子 run 的 `TASK_STOP` 结算、`error_code` 和父工具卡收口。

## 证据基线

- 代码基线：working tree（未提交改动）
- 核对日期：2026-12-16
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/planmode/TaskStopTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/cancel/DefaultRunCanceller.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/settlement/DefaultRunSettlementService.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/cancel/RunCancellation.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/cancel/ActiveAgentRunRegistry.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolBatchRunner.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentRunner.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/planmode/TaskStopScopeTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/RunControlCancellationChainTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentControlIsolationTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/BackgroundSubAgentRunSettlementTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/BackgroundSubAgentCancelledSettlementTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/cancel/RunCancellerTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/settlement/DefaultRunSettlementServiceTest.java`
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/run/AgentRunStopApplicationServiceTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/config/RunSettlementWatchdogTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolBatchRunnerTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentRunnerLifecycleTest.java`

## 工具契约

参数：

- 模型 schema 暴露 `agent_id`（子 Agent 的 `agentId`）与 `session_id`（`exec_command` 返回的会话 ID），并用 `oneOf` 表达两者**恰好二选一**：只传一个通过；两个都传或都不传在结构校验阶段失败。不增加 `not`。
- 不暴露、不解析 `recursive`；历史 `recursive=true` 不会扩大模型面停止范围。
- 旧 `task_id` 只作为 deprecated 输入 alias 在执行入口兼容并记录 WARN 日志，不进入模型 schema；新调用必须使用 `agent_id` / `session_id`。
- 执行层保留 `hasAgent == hasSession` 的防御性校验，绕过 schema 直接调用时也会拒绝。

执行前校验：

1. `agent_id` 路径：注册表里必须能找到该 `agent_id` 对应的后台任务（按该子 Agent 最近一次运行定位）；目标必须是当前 Agent 的直接子 Agent，或兼容 legacy child；孙 Agent 不能由祖先直接停止；目标必须处于 `running` 状态。
2. `session_id` 路径：目标是当前 Agent 通过 `exec_command` 启动的 shell 会话，按会话归属与运行状态校验。

成功时停止子 Agent 返回 `message`、`agentId`（实际停止的子 Agent ID）、`task_type`；停止 shell 返回 `message`、`sessionId`、`task_type=local_shell`。失败时返回失败 ToolResultPayload：`missing agent_id`、`not_found`、`not_owned`、`not_running` 等。不是直接子 Agent 时提示先联系其直接父 Agent。

## 停止范围

- 默认只停止目标任务，不触碰后代。
- 不提供模型可见的递归停止参数；如果没有任何任务真正被停止，不能拿停止前快照谎报成功。
- `task_stop` 只作用于被点名子 Agent 的取消令牌，不向父链传播。
- 用户 `/stop` 的 `user_stop` 必须沿父链传播到嵌套子 Agent。
- detached 后台子 Agent 不随父 stop 级联；父占用释放后子任务继续。

## 停止不是中断

`TaskStop` 和用户 stop 都不调用 Agent 线程的 `future.cancel(true)`。停止分三个动作：

1. **喊一声**：置 `RunCancellation` 令牌，让 ReAct 循环在下一个检查点自行退出。
2. **关火**：触发已注册的资源 abort（LLM 流、LLM 请求 future、工具 HTTP、沙箱命令），唤醒阻塞中的等待；这些中断只作用于资源，不作用于 Agent 逻辑线程。
3. **记账**：`RunCanceller` 立即返回，由独立线程池里的 `RunSettlementService` 写终态，不等 worker 收尾。

`RuntimeBackgroundTaskRegistry.stop()` 只把任务置 `stopped`、触发令牌、落库并通知，不再中断 worker。这样 worker 的收尾 JDBC 写入不会被一起打断。

父级工具批次收口时，`ToolBatchRunner` 只对普通工具 future 使用 `cancel(true)` 释放阻塞资源；`Agent` 派发 future 一律使用 `cancel(false)`，只结束父批次等待，由父取消令牌驱动子 Agent 在检查点自行退出并完成 JDBC 收尾。任何路径都不得重新对 Agent 派发 future 调用 `cancel(true)`。

## 结算语义

后台子 Agent 被停止后：

- 任务行收口为 stopped，并记录 endedAtMs。
- 子 run 必须收口为 STOPPED 且 `error_code=TASK_STOP`、`finished_at` 非空；重复结算幂等，避免重启后被当失败补投。
- 取消异常路径也必须结算父侧工具账本行，不能永远停在 running。
- stopped 也要回传确定终态，避免父 Agent 永久等待。
- `RunCancellation` 保存 `REASON_USER_STOP` 与 `REASON_TASK_STOP`，取消钩子不能互相阻塞。
- 结算会关闭该 run 名下所有未终态 llm/tool 行、释放 inbox claim、通知父任务；立即停止路径不做工作记忆重放（worker 可能还在追加），由看门狗/历史修复路径兜底。
- 用户停止根 run 时，根 run 收口为 `STOPPED / USER_STOP`，同步子 run 收口为
  `STOPPED / PARENT_CANCELLED`；Agent 工具行与子 Agent 内部的 `code_execution`
  行都必须有终态，不能留下 `RUNNING`。
- `STOPPED` 必须同时写规范用户可见摘要
  （`ExecutionLedgerConstants.STOPPED_USER_FACING_SUMMARY`）；目录行与
  `result` 事件必须能还原出同一条终答，不能只落下 `run:*:final` 半条事实。
- 子 Agent 中途取消时，`SubAgentRunner` 的实时 `result` 与账本
  `finalSummaryText` 必须统一为 `ExecutionLedgerConstants.STOPPED_USER_FACING_SUMMARY`，
  并返回结构化 `STATUS_STOPPED` 结果（原因码 `PARENT_CANCELLED` / `TASK_STOP`）；
  不得把 `Terminated: 用户已停止本轮执行` 或 `SendMessage` 续跑提示写进子会话预览。
- 前端把 `cancelled` / `stopped` / `aborted` / `suspended` 工具行显示为
  “已停止”；`errorMsg` 只作为停止原因，不得把取消行显示成“执行失败”。

## 关键不变量

- TaskStop 操作后台任务注册表，不操作 Todo 列表。
- 只能停止自己的直接子 Agent；模型面只按 `agent_id` 点名当前运行中的直接子 Agent。
- `task_stop` 不杀父 run，`user_stop` 必须传下去。
- 未真正停止任何任务时不能报告成功。
- 子 run 和父工具卡必须收口到确定终态。
- detached 后台任务不随父 stop 级联。
- Agent 逻辑线程不得被外部中断；中断只允许作用于 LLM/HTTP/沙箱等资源。
- `STOPPED` 必须带原因码，前端/树形图不能只显示“已暂停”。
- 停止终态必须带规范摘要；行投影必须能从目录行自描述地还原终答。

## 修改检查清单

- 是否改变直接子 Agent 归属判定？
- 是否把 `recursive` 或旧 `task_id` 重新暴露进 `task_stop` 模型 schema？（`task_id` 只允许作为执行入口的 deprecated alias）
- 是否保持 `oneOf` 恰好二选一，且没有引入 `not`？
- 是否让 `task_stop` 传播到父链？
- 是否让 `user_stop` 无法杀到孙 Agent？
- 是否跳过子 run `TASK_STOP` 纠正？
- 是否重新引入 Agent 线程中断？
- 是否对 `Agent` 派发 future 使用了 `cancel(true)`？
- 是否让子会话停止预览出现 `Terminated: ...` 或 `SendMessage` 续跑提示？
- 是否漏写 `error_code` / `finished_at`？
- 是否同步 `TaskStopScopeTest`、`SubAgentControlIsolationTest` 和结算测试？

## 相关文档

- `docs/architecture/runtime/subagent-spawn.md`
- `docs/architecture/subagent-runtime-invariants.md`
- `docs/architecture/background-task-settlement-contract.md`
- `docs/reference/tool-catalog.md`
