---
title: React / PlanSolve 回合收口与记忆、通知结算契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-06
verified_commit: working-tree
scope: domain execute support + react + planexecute
source_zread:
supersedes:
superseded_by:
---

# React / PlanSolve 回合收口与记忆、通知结算契约

## 结论

`ReactTurnCloseSupport` 是 React 与 PlanSolve 共用的成功 / 失败收口点。成功收口有严格顺序：先落状态保存，再发 result，再结束 ledger，最后投影 working memory 和长期记忆；失败收口只写 ledger 终态，不发 result。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/support/ReactTurnCloseSupport.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/planexecute/step/RunReactLoopNode.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/execute/ReactTurnCloseSupportTest.java`
- 已知漂移：
  - React 与 PlanSolve 各自仍有自己的 CloseTurnNode，但节点体收口到同一个 support。

## 成功收口顺序

`closeSuccessfulTurn()` 的顺序是：

1. persist workspace read state。
2. persist OpenUI catalog load state。
3. persist skill-view load state。
4. `TaskSummaryArtifactProtocol.resolveForDelivery()` 解析最终答案与可见 artifact。
5. 发送 `result` 事件。
6. ledger `finishRun(SUCCESS)`。
7. persist working memory。
8. `LtmTurnSyncSupport.syncSuccessfulTurn()`。

顺序不能随意调。`result` 和 ledger 终态先于 working memory，下一轮 prompt 才能看到已结束且已持久化的事实；LTM 同步失败不阻断主收口。

## 工作记忆与 Inbox ACK

`persistWorkingMemory()` 只有 working memory 持久化成功后，才处理 Inbox ACK 和后台通知：

- 主链路在每个 ReAct step 边界已经增量 append；这里的 `persistWorkingMemory()` 是收口时的一次幂等补齐，不再承担“整轮唯一一次快照”。
- 持久化失败：释放所有 claimed inbox items，保持通知未投递。
- ACK 数量不完整：释放本次消费的 claimed ids。
- ACK 抛异常：同样释放 claimed ids。
- 后台通知只有 `markNotified()` 随工作记忆落库后才算已投递；否则保持未通知，下一轮补投。

这样可以避免“消息已标为处理过，但恢复上下文没有写进去”的丢消息问题。

## 失败收口

`closeFailedTurn()` 只做：

- ledger `finishRun(FAILED)`。
- 写入 userFacingMessage。
- 写入 errorCode 与 errorDetail。
- 释放 claimed inbox items。

失败收口不发 `result`，不投影 working memory，也不同步 LTM。默认错误码是 `LLM_THINK_FAILED`。

## HITL 让出不走成功 Close

`RunReactLoopNode` 捕获以下异常后走对应 yield service：

- `UserInputRequiredException` → `userQuestionYieldService.yieldAndNotify()`。
- `DesktopControlRequiredException` → `desktopControlYieldService.yieldAndNotify()`。
- `PlanApprovalRequiredException` → `planApprovalYieldService.yieldAndNotify()`。

这些是让出，不是成功完成，因此不进入 `closeFromNode()`。

## 关键不变量

- React 与 PlanSolve 共用收口语义，只有链路名和 ledger entry agent 不同。
- 成功才能发 result；失败只能写失败终态。
- working memory 持久化是 ACK 与 markNotified 的前置条件。
- 任何 ACK 不完整或异常都要释放 claims，等待下一轮重投。
- 局部变量保存失败只告警，不阻断主收口。

## 变更记录

- 2026-11-29：根据第 30 轮只读审计新增。
