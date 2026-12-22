---
title: 计划模式与任务控制
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-22
verified_commit: 86e17304
scope: plan mode + approval resume + task control
source_zread:
supersedes:
superseded_by:
---

Todo 的整表替换、持久化回滚和物理删除边界见 `docs/reference/session-todo-contract.md`。

# 计划模式与任务控制

## 它解决什么问题

本文说明 PlanMode 的工具门禁、唯一计划文件、审批后续跑，以及它和后台子任务控制的关系。这里没有 OS 子进程，真实机制是 Run B 续跑 + 后台子 Agent/task 控制。

## 当前系统怎么做

`PlanModeToolPolicy` 定义白名单、副作用工具和执行期门禁。`PlanArtifactStore` 只允许写 `.cute/plan.md`。`PlanModePromptInjector` 每 10 步提醒一次，其中每 5 次用完整指引。

`exit_plan_mode` 的模型 schema 将 `plan` 设为必填（完整计划 Markdown 正文）。执行入口只读取 `plan` 参数：空或纯空白直接失败，不再读取 `.cute/plan.md` 或 `PlanModeState` 作为正文兜底；成功路径仍由工具把正文写入 `.cute/plan.md`、调用 `state.requestExitWithPlan(...)` 并抛出 `PlanApprovalRequiredException`。旧调用即使事先写过计划文件，也必须重新传入 `plan`。

审批后，`PlanApprovalResumeApplicationService` 先 claim resume，再构造空 query 的 continuation request，并把审批结果补成 tool observation，让模型继续执行计划。

## 模块边界

- `domain/.../runtime/planmode/PlanModeToolPolicy.java`
- `domain/.../runtime/planmode/PlanArtifactStore.java`
- `domain/.../runtime/planmode/PlanModePromptInjector.java`
- `case/.../agent/planmode/PlanApprovalResumeApplicationService.java`
- `domain/.../runtime/tasklist/`、`runtime/subagent/`：后台任务与子 Agent 控制。

## 主调用链

1. 模型进入 PlanMode 或被自动触发。
2. 工具集合按 `PlanModeToolPolicy` 过滤；原生工具名统一使用 canonical snake_case（`enter_plan_mode` / `exit_plan_mode` / `ask_user_question` 等），旧 PascalCase 只在入口经 `ToolNameAliases` 归一化。
3. 计划正文通过 `exit_plan_mode` 的必填 `plan` 参数提交，工具把它写入唯一的 `.cute/plan.md`。
4. 执行期通过 `tool_call` 递归检查，阻止副作用工具越权。
5. 用户审批。
6. resume claim 后创建空 query 的续跑请求。
7. 审批结果补成 tool observation，模型继续执行。

## 关键不变量

- 计划文件唯一，路径不能被工具改写。
- `exit_plan_mode` 的 `plan` 必填；不得从 `.cute/plan.md` 或 state 静默取正文兜底。
- 工具仍负责把 `plan` 写入 `.cute/plan.md` 并进入待审批状态。
- PlanMode 下副作用工具必须被门禁拦截。
- PlanSolve 子 Agent 在特定模式下可写计划，但普通工具不能。
- 审批续跑必须 claim，避免重复消费。
- 审批结果必须进入模型可见 observation。
- 没有 OS 子进程语义，不要把后台子 Agent 写成进程树。

## 已知偏差

- 历史计划中可能出现“子进程”表述；当前代码没有 `ProcessBuilder` / `subprocess` 实现。

## 相关决策

- 用工具策略而非自由文本约束 PlanMode。
- 审批续跑复用 Agent run 机制，不另造执行器。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/planmode/PlanModeToolPolicy.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/planmode/PlanArtifactStore.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/planmode/PlanModePromptInjector.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/planmode/PlanApprovalResumeApplicationService.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/planmode/PlanModeSecurityTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/planmode/PlanArtifactStoreSecurityTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/planmode/PlanModeToolGuardTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/planmode/PlanModeToolsTest.java`
- 修改检查清单：
  - 是否改变工具白名单或副作用工具判定？
  - 是否改变计划文件路径？
  - 是否破坏 resume claim？
  - 是否让审批结果没有进入 observation？
