---
title: 人机协作续跑链路
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: trigger + case + domain + ui
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 人机协作续跑链路

## 它解决什么问题

说明 Agent 遇到需要用户补充信息、批准计划或接管桌面控制时，如何挂起、保存断点、接收决策并续跑。三条让出链路共享的 tool_call 配对、waiting 占位和提交后发卡见 `docs/architecture/runtime/hitl-yield-pairing-contract.md`。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentAskUserController.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentDesktopControlController.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentPlanApprovalController.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/askuser/AskUserResumeApplicationService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/desktopcontrol/DesktopControlResumeApplicationService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/planmode/PlanApprovalResumeApplicationService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/execute/WorkingMemoryHydration.java`
  - `ui/src/utils/askUserRestore.ts`
- 关键数据表 / 事件字段：`ai_agent_dialogue_run.status=WAITING_INPUT`、`resumeRequestId`、
  `requestState`、`persistenceStatus`
- 保护测试：
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/askuser/AskUserResumeApplicationServiceTest.java`
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/desktopcontrol/DesktopControlResumeApplicationServiceTest.java`
  - `ui/src/utils/hitlResumeIntent.test.ts`
  - `ui/src/components/ChatView/hitlDockFromRows.test.ts`
- 已知漂移：旧文档只写“续跑 API”，当前代码已拆成 AskUser / DesktopControl / PlanApproval 三条入口。

## 结论

HITL 不是一个按钮，而是一条完整状态机：让出异常 → 原 run 写 `WAITING_INPUT` → 决策落库 →
带 `resumeRequestId` 发起续跑 → hydrate 对应断点上下文 → 新 run 继续执行。前端卡片必须同时恢复外观和持久化状态。

## 当前系统怎么做

```text
让出类工具
  → 让出异常
  → Run A 收口为 WAITING_INPUT
  → 决策落库
  → /resume 领取断点
  → Run B 续跑
  → 会话级 SSE 观察
```

## 代码证据表

| 结论 | 代码入口 | 证据说明 |
|---|---|---|
| 三类触发入口 | `AgentAskUserController.java`、`AgentDesktopControlController.java`、`AgentPlanApprovalController.java` | 分别接收用户回答、桌面控制、计划审批 |
| 决策与续跑分离 | `AskUserResumeApplicationService.java` 等 | 保存决策与派发新 run 是两个动作 |
| 让出不写成功 | `RunReactLoopNode.java` | 三类 yield service 设置 `waitingUserInput`，跳过 Close |
| 续跑装载断点 | `WorkingMemoryHydration.java` | 根据 resume id 装载对应上下文，不混用普通轮次记忆 |
| 前端恢复 | `ui/src/utils/askUserRestore.ts`、`ui/src/utils/desktopControlRestore.ts`、`ui/src/utils/planApprovalRestore.ts` | 恢复 HITL 卡片外观与持久化状态 |

## 主流程图

```text
工具要求人工介入
  → 抛 UserInputRequired / DesktopControlRequired / PlanApprovalRequired
  → YieldService 通知并写让出事实
  → 原 run = WAITING_INPUT
  → 用户提交决策
  → Controller 保存决策
  → ResumeApplicationService 构造续跑请求（resumeRequestId）
  → WorkingMemoryHydration 装载断点
  → 新 run 执行
```

## 状态机

| 状态 | 进入条件 | 退出条件 | 关键事实 |
|---|---|---|---|
| `RUNNING` | 主 run 执行中 | 让出 / 成功 / 失败 / 停止 | 原 requestId |
| `WAITING_INPUT` | 让出异常已处理 | 用户决策后派发续跑 | 让出类型、问题 / 审批 / 控制请求 |
| `DECIDED` | 决策已落库 | 续跑已派发 | `resumeRequestId` |
| `RESUMED` | 新 run 已创建 | 终态 | 新 requestId，关联原断点 |
| `SUCCESS / FAILED / STOPPED` | 新 run 收口 | 终态 | 以 Ledger 为准 |

## 数据表 / 事件字段

- `ai_agent_dialogue_run.status=WAITING_INPUT`：原 run 的挂起状态。
- `resumeRequestId`：续跑请求身份；前端恢复和服务端派发必须一致。
- `requestState`：MCP `InputRequiredResult` 的隐藏状态，只进入 resume context，不进入公开 SSE 或历史。
- `persistenceStatus`：前端恢复时必须从持久化状态推导，不能只看卡片外观。

## 关键分支

1. 决策保存成功但续跑派发失败：原 run 仍可恢复，不能把决策丢失。
2. 非 `WAITING_INPUT` run 收到 resume：拒绝续跑。
3. 刷新页面：同时恢复 HITL 卡片与持久化状态。
4. MCP `InputRequiredResult`：复用 HITL 通道，隐藏 `requestState` 不外泄。
5. 终态判定：只看账本，不看临时卡片状态。

## 失败模式

| 失败模式 | 表现 | 处理 |
|---|---|---|
| 只有卡片没有状态 | 刷新后按钮不可用或误判 | 检查 `askUserRestore` / `planApprovalRestore` |
| 重复续跑 | 两次提交产生两个 run | 检查 `resumeRequestId` 与 run 状态守卫 |
| 隐藏状态泄漏 | `requestState` 出现在 SSE / 历史 | 检查 MCP 与 replay 投影 |
| 让出被写成 FAILED | 原 run 终态错误 | 检查三类 yield service 是否捕获异常 |

## 保护测试

- `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/askuser/AskUserResumeApplicationServiceTest.java`
- `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/desktopcontrol/DesktopControlResumeApplicationServiceTest.java`
- `ui/src/utils/hitlResumeIntent.test.ts`
- `ui/src/components/ChatView/hitlDockFromRows.test.ts`

## 排障入口

- 续跑失败：读 [`../../guides/runbooks/hitl-resume-failed.md`](../../guides/runbooks/hitl-resume-failed.md)。
- 字段来源：读 [`../../reference/data-dictionary.md`](../../reference/data-dictionary.md)。
- 回放隐藏状态：读 [`../../rfcs/0001-execution-ledger-as-source-of-truth.md`](../../rfcs/0001-execution-ledger-as-source-of-truth.md)。

## 关键不变量

1. 保存决策和派发续跑是两个动作。
2. 原 run 为 `WAITING_INPUT` 时才允许续跑。
3. 刷新后不能只恢复卡片外观，必须恢复持久化状态。
4. 终态以账本为准，不以 live 卡片状态为准。

## 相关文档

- `docs/guides/runbooks/hitl-resume-failed.md`
- `docs/rfcs/0001-execution-ledger-as-source-of-truth.md`
- `docs/zread/2026-11-29-111909/15-human-in-the-loop-ren-ji-xie-zuo.md`
