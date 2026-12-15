---
title: 后台任务结算与父流收口契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-14
verified_commit: working-tree
scope: ledger settlement + ui settlement + parent stream close
source_zread:
supersedes:
superseded_by:
---

# 后台任务结算与父流收口契约

## 它解决什么问题

本文说明后台任务完成后，账本结算、UI 结算和父 SSE 收口是三条独立路径，并解释结算帧如何幂等升级父工具卡。

## 当前系统怎么做

领域层用 `BackgroundTaskUiSettlementPort` / Event 发布 UI 结算，`BackgroundTaskUiSettlementAdapter` 发出 `packageType=background_task_settled`、`eventType=background.task.settled`，且 `finished=false`。

前端不再本地修改第二套任务树：`useConversationStream.ts` 消费结算事件后
只通知对应 turn 收口，父工具卡的终态由 canonical 行投影负责。父 SSE 可以
立即收口，不等后台任务全部完成。

## 模块边界

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/adapter/port/BackgroundTaskUiSettlementPort.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/adapter/port/BackgroundTaskUiSettlementEvent.java`
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskUiSettlementAdapter.java`
- `Cute-agent-app/src/main/java/org/wwz/ai/config/cute/CuteRuntimeAutoConfiguration.java`
- `ui/src/components/ChatView/useConversationStream.ts`
- `ui/src/conversation/data/useConversationProjection.ts`

## 主调用链

1. 后台任务完成。
2. 后台任务表和账本侧写最终事实（独立于父 `Agent` 工具调用的 `async_launched` ACK 行）。
3. UI 结算端口发布结算事件。
4. 父 SSE 独立收口。
5. 前端按 parentToolUseId 找到父卡并升级状态。
6. 重复结算事件不改变已有终态。

## 关键不变量

- 账本结算不能被 UI 结算替代。
- 父 `Agent` 工具调用在返回 `completed` / `async_launched` 时已完成，后台终态不得覆盖该工具调用账本行；历史旧协议只读兼容。
- 结算帧 `finished=false`，不是 run 终态。
- 前端只改匹配的父工具卡。
- 已有终态不能被覆盖。
- 父 SSE 立即收口不代表后台任务失败。
- wake 与 settlement 是不同事件链。

## 已知偏差

- `background-wake-and-session-inbox.md` 写唤醒；本文写结算和父流收口，两者相邻但不同。

## 相关决策

- UI 结算用专用端口，不直接依赖账本写入。
- 父流收口和后台结算解耦，避免前台长时间等待。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/adapter/port/BackgroundTaskUiSettlementPort.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/adapter/port/BackgroundTaskUiSettlementEvent.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskUiSettlementAdapter.java`
  - `Cute-agent-app/src/main/java/org/wwz/ai/config/cute/CuteRuntimeAutoConfiguration.java`
  - `ui/src/components/ChatView/useConversationStream.ts`
  - `ui/src/conversation/data/useConversationProjection.ts`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/stream/BackgroundStreamSettleTest.java`
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/run/BackgroundTaskUiSettlementAdapterTest.java`
- 修改检查清单：
  - 是否让 UI 结算冒充账本终态？
  - 是否改变结算帧 packageType/eventType？
  - 是否覆盖已有终态父卡？
  - 是否把父流收口和后台结算混成一条链？
