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
2. 前端用的是 session replay 还是 run timeline。
3. `timelineItems` 是否存在，还是只有旧 `replayFrames`。
4. `itemId`、`orderKey`、`subOrder` 是否稳定。
5. `afterSeq` 是否被错误用于过滤 committed 目录。
6. live terminal 是否被误当作账本终态。

## 常见原因

- 把 SSE 缓冲当历史事实源。
- committed snapshot 查询前没有先挂 live buffer。
- 旧数据没有 canonical timeline，只能显示兼容帧。
- 前端把状态从 SUCCESS 回退成 RUNNING。
- 子 Agent 卡片被折叠进父 run，导致身份错配。

## 对应代码入口

- `RunTimelineQueryService`
- `RunTimelineStreamService`
- `ConversationHistoryReplayService`
- `TimelineItemProjection`
- `ui/src/conversation/data/useConversationProjection.ts`

## 验证方式

- 对同一 `requestId` 对比 Ledger replay、run timeline 接口和前端时间线。
- 检查 `itemId` 是否在 live 和 replay 中一致。
- 检查终态是否由账本确认。

## 回滚或降级方式

- 没有 canonical timeline 时，只显示兼容帧，不伪造新时间线。
- 不把 live 帧补写进历史事实。
- 保留日志和游标，避免重复执行 run。

## 相关文档

- `docs/architecture/timeline-render-contract.md`
- `docs/architecture/runtime/ledger-write.md`
- `docs/rfcs/0001-execution-ledger-as-source-of-truth.md`
