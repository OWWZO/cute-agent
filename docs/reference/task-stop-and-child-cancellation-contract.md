---
title: TaskStop 与后台子 Agent 递归取消契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-08
verified_commit: working-tree
scope: TaskStop tool + child agent cancellation + settlement
source_zread:
supersedes:
superseded_by:
---

# TaskStop 与后台子 Agent 递归取消契约

## 它解决什么问题

`TaskStop` 不是停止 Todo，也不是用户 `/stop`。它按 `agentId` 操作 `RuntimeBackgroundTaskRegistry`，只能停止当前 Agent 的直接子 Agent；递归停止、取消令牌传播和父侧结算都有严格边界。两者最终共用 `RunCanceller.cancel(scope, reason)`，只是 scope 和原因码不同。

## 适用范围

- `TaskStop` 工具的参数、权限和返回字段。
- 后台子 Agent 的递归停止。
- `task_stop` 与 `user_stop` 两种取消原因的传播差异。
- 子 run 的 `TASK_STOP` 结算、`error_code` 和父工具卡收口。

## 证据基线

- 代码基线：working tree（未提交改动）
- 核对日期：2026-12-06
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/planmode/TaskStopTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/cancel/DefaultRunCanceller.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/settlement/DefaultRunSettlementService.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/cancel/RunCancellation.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/cancel/ActiveAgentRunRegistry.java`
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

## 工具契约

参数：

- `agent_id` 必填。
- `recursive` 可选，默认 false；只有用户明确要求停止整棵子树时才传 true。

执行前校验：

1. 注册表里必须能找到该 `agentId` 的最新后台任务。
2. 目标必须是当前 Agent 的直接子 Agent，或兼容 legacy child；孙 Agent 不能由祖先直接停止。
3. 目标必须处于 `running` 状态。

失败时返回带稳定原因的 ToolResultPayload：`missing_agent_id`、`not_found`、`not_owned`、`not_running`。不是直接子 Agent 时提示先联系其直接父 Agent。

## 递归范围

- 默认只停止目标任务，不触碰后代。
- `recursive=true` 用 `listRunningSubtree(agentId)` 找出目标及运行中的后代。
- 返回 `stoppedAgentIds` 列出实际停止的 agentId；如果没有任何任务真正被停止，不能拿停止前快照谎报成功。
- `task_stop` 只作用于被点名子 Agent（或显式授权的子树）的取消令牌，不向父链传播。
- 用户 `/stop` 的 `user_stop` 必须沿父链传播到嵌套子 Agent。
- detached 后台子 Agent 不随父 stop 级联；父占用释放后子任务继续。

## 停止不是中断

`TaskStop` 和用户 stop 都不调用 Agent 线程的 `future.cancel(true)`。停止分三个动作：

1. **喊一声**：置 `RunCancellation` 令牌，让 ReAct 循环在下一个检查点自行退出。
2. **关火**：触发已注册的资源 abort（LLM 流、LLM 请求 future、工具 HTTP、沙箱命令），唤醒阻塞中的等待；这些中断只作用于资源，不作用于 Agent 逻辑线程。
3. **记账**：`RunCanceller` 立即返回，由独立线程池里的 `RunSettlementService` 写终态，不等 worker 收尾。

`RuntimeBackgroundTaskRegistry.stop()` 只把任务置 `stopped`、触发令牌、落库并通知，不再中断 worker。这样 worker 的收尾 JDBC 写入不会被一起打断。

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
- 前端把 `cancelled` / `stopped` / `aborted` / `suspended` 工具行显示为
  “已停止”；`errorMsg` 只作为停止原因，不得把取消行显示成“执行失败”。

## 关键不变量

- TaskStop 操作后台任务注册表，不操作 Todo 列表。
- 只能停止自己的直接子 Agent；递归范围由工具显式授权。
- `task_stop` 不杀父 run，`user_stop` 必须传下去。
- 未真正停止任何任务时不能报告成功。
- 子 run 和父工具卡必须收口到确定终态。
- detached 后台任务不随父 stop 级联。
- Agent 逻辑线程不得被外部中断；中断只允许作用于 LLM/HTTP/沙箱等资源。
- `STOPPED` 必须带原因码，前端/树形图不能只显示“已暂停”。
- 停止终态必须带规范摘要；行投影必须能从目录行自描述地还原终答。

## 修改检查清单

- 是否改变直接子 Agent 归属判定？
- 是否让递归默认变成 true？
- 是否让 `task_stop` 传播到父链？
- 是否让 `user_stop` 无法杀到孙 Agent？
- 是否跳过子 run `TASK_STOP` 纠正？
- 是否重新引入 Agent 线程中断？
- 是否漏写 `error_code` / `finished_at`？
- 是否同步 `TaskStopScopeTest`、`SubAgentControlIsolationTest` 和结算测试？

## 相关文档

- `docs/architecture/runtime/subagent-spawn.md`
- `docs/architecture/subagent-runtime-invariants.md`
- `docs/architecture/background-task-settlement-contract.md`
- `docs/reference/tool-catalog.md`
