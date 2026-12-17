---
title: 排障：回放缺事件
type: runbook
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

# 排障：回放缺事件

## 症状

刷新后历史时间线缺卡片、工具过程为空、终态不出现，或实时有内容但回放没有。

## 先检查哪里

1. 该 run 是否已经在 Ledger 中落库。
2. 前端读的是历史 replay 还是会话行流。
3. `/rows` 快照里该轮是否有 `turnHeader` 和可见行。
4. `itemId`、`orderKey`、`subOrder` 是否稳定。
5. `logEpoch + seq` 是否被错误用于过滤 committed 快照。
6. live terminal 是否被误当作账本终态。

## 常见原因

- 把 SSE 缓冲当历史事实源。
- committed snapshot 查询前没有先挂 live buffer。
- 旧数据缺少 canonical 行，只能显示空态。
- 前端把状态从 SUCCESS 回退成 RUNNING。
- 子 Agent 卡片被折叠进父 run，导致身份错配。

## 对应代码入口

- `AgentConversationProjectionController`
- `SessionProjectionService`
- `ConversationHistoryReplayService`
- `TimelineItemProjection`
- `ui/src/conversation/data/useConversationProjection.ts`

## 验证方式

- 对同一 `requestId` 对比 Ledger 账本、`/rows` 快照和前端行集合。
- 检查 `rowId` 是否在 live 和快照中一致。
- 检查终态是否由账本确认。

## 回滚或降级方式

- 没有 canonical 行时只显示空态，不伪造时间线。
- 不把 live 帧补写进历史事实。
- 保留日志和游标，避免重复执行 run。

## 相关文档

- `docs/architecture/timeline-render-contract.md`
- `docs/architecture/runtime/ledger-write.md`
- `docs/rfcs/0001-execution-ledger-as-source-of-truth.md`
