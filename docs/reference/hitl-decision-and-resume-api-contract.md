---
title: HITL 决策与续跑 API 契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: askuser desktopcontrol planapproval decide resume observe
source_zread:
supersedes:
superseded_by:
---

# HITL 决策与续跑 API 契约

## 适用范围

本文对照 AskUserQuestion、DesktopControl、PlanApproval 三条 `decide → resume → observe` 链路的字段、状态、HTTP 映射和隐藏续跑上下文。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/askuser/AskUserQuestionApplicationService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/askuser/AskUserResumeApplicationService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/desktopcontrol/DesktopControlApplicationService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/desktopcontrol/DesktopControlResumeApplicationService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/planmode/PlanApprovalApplicationService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/planmode/PlanApprovalResumeApplicationService.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/askuser/UserQuestionStatuses.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/desktopcontrol/DesktopControlStatuses.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/planmode/PlanApprovalStatuses.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentAskUserController.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentDesktopControlController.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentPlanApprovalController.java`
- 保护测试：
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/askuser/AskUserResumeApplicationServiceTest.java`
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/desktopcontrol/DesktopControlResumeApplicationServiceTest.java`
  - `Cute-agent-case/src/test/java/org/wwz/ai/test/application/agent/planmode/PlanApprovalResumeApplicationServiceTest.java`
  - `ui/src/services/askUser.ts`
  - `ui/src/services/desktopControl.ts`
  - `ui/src/services/planApproval.ts`
- 已知漂移：
  - `docs/architecture/runtime/hitl-resume.md` 只写总状态机。

## 三段式模型

三条链路都遵循：

1. `decide`：用户提交选择 / 授权 / 审批，写入卡片状态。
2. `resume`：claim 到隐藏 resume context，恢复 run。
3. `observe`：前端查询卡片状态和 resume 结果。

## 共同边界

- 状态写入使用 CAS 幂等，重复提交不能恢复两次。
- owner 校验失败返回 403。
- resume claim 冲突返回 409。
- 限流返回 429。
- 参数错误返回 400，系统错误返回 500。
- resume context 对前端隐藏，只由服务端在续跑时注入。

## 差异

- AskUserQuestion 以用户答案为核心 payload。
- DesktopControl 的 `CANCELABLE` 故意不包含 `RESUMING`，避免用户在恢复中再次取消。
- PlanApproval 的拒绝也是一个有效决策：要续跑让 Agent 修订计划，而不是直接终止 run。

## 关键不变量

- decide 与 resume 必须可区分，不能把提交动作直接当启动动作。
- resume claim 必须唯一。
- 不同 HITL 卡片的取消语义不同，不能共用一套状态集合。
- 前端 observe 只读投影，不决定 run 终态。

## ACK 丢失时的恢复

`resume` 返回前断网时，前端不能直接判定失败：此时卡片可能已经被 claim，
续跑 run 也可能已经建好。正确做法是先按 `resumeRequestId` 查账本：

- 查得到 run（`GET /api/agent/conversation/runs/{requestId}/replay` 成功）→ 按成功处理，
  继续订阅这一轮的观察流；
- 返回 `0005 RUN_PENDING` → run 行还没建，短窗口内重试（当前 4 次，间隔递增）；
- 明确失败（4xx / run 始终不存在）→ 把源 run 的待决卡片恢复成 `WAITING_INPUT`，
  让用户可以重新决策，而不是留下「卡片已消费 + 界面工作中」的半状态。

恢复待决卡片使用 `applyWaitingUserInputState(seedChat)`，它同时清掉 `loading` 并把
`metrics.status` 置回 `WAITING_INPUT`；不要只改 tip 文案。

## 变更记录

- 2026-11-29：根据第 36 轮只读审计新增。
- 2026-12-08：补充 resume ACK 丢失时的「先查账本再决定恢复」规则。
