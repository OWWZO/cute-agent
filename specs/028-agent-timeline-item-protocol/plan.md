# Implementation Plan

## Architecture

```text
Execution Ledger facts ──┐
                         ├─> TimelineItem directory ─> TimelineItem payload ─> SSE / history
existing ReplayProjector ┘
```

`ai_agent_timeline_item` 只保存目录元数据。正文、reasoning、tool result 和 artifact 内容继续只存在 Ledger 对应表。

## Milestones

1. M0 freeze current visible behavior with contract tests.
2. M1 add timeline item schema, domain model, repository, DAO and mapper.
3. M2 create directory rows from LLM/tool/artifact/run ledger writes in the same transaction.
4. M3 enrich live SSE frames with timeline event semantics and persist stream-only items.
5. M4 return `timelineItems` from history, batch-loading Ledger content.
6. M5 add frontend timeline types and a presentation adapter that preserves current rendering.
7. M6 remove obsolete protocol reads, run regression and perform same-window deployment.

## Rollout

Backend and frontend ship in one release window. Database migration must complete before application startup. Rollback uses the pre-release database backup; no dual-protocol compatibility window is maintained.
