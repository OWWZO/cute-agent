# Tasks

- [x] M0 freeze the existing live/history rendering contract with protocol tests.
  - `AgentStreamContractTest` checks the new protocol fields without removing legacy wire fields.
  - `ConversationHistoryControllerTest` and `ConversationHistoryRunningReplayControllerTest` check history
    `timelineItems` and terminal/failed status projection.
- [x] M1 add `ai_agent_timeline_item` migration and schema snapshot.
  - `db/migrations/20261104_agent_timeline_item.sql`
  - `schema.sql`
- [x] M1 add domain enums/model/repository and infrastructure DAO/mapper.
  - `TimelineItem`, `TimelineItemView`, status/kind/phase/source enums
  - `ITimelineItemRepository`, `TimelineItemRepository`, `ITimelineItemDao`, `timeline_item_mapper.xml`
- [x] M2 create LLM, tool, artifact and run item rows inside Ledger transactions.
  - LLM/tool/run finish writes and artifact writes use the timeline repository from the Ledger recorder.
  - Timeline write failures propagate and roll back the surrounding Ledger transaction.
- [x] M3 add semantic projection to live SSE frames.
  - Event fields: `protocolVersion`, `eventType`, `eventId`, `seq`, `runId`, `itemId`,
    `parentItemId`, `kind`, `phase`, `itemStatus`, `orderKey`, `delta`, `payload`.
  - `stream.closed` is an observation-stream close signal, not a run terminal event.
- [x] M4 assemble history from timeline items and fall back to Legacy Ledger replay.
  - History run replay returns `timelineItems`; the frontend consumes them before `replayFrames`.
  - Missing/terminal directory entries are merged without duplicating projected artifacts.
  - Legacy runs are projected from Ledger facts and can backfill the directory.
- [x] M5 update frontend types/parser/history adapters without changing visible rendering.
  - `ui/src/types/timeline.ts`
  - `ui/src/utils/timelineItems.ts`
  - `ui/src/utils/conversationHistory.ts`
  - `ui/src/utils/chat/subAgentChildSession.ts`
- [x] M6 run backend/frontend regression and document rollout evidence.

## Verification

- Backend targeted regression: 47 tests, 46 passed; the only failure is the pre-existing
  `BackgroundStreamSettleTest.requestIdFallbackUsesSameBackgroundTaskKey`, whose code path is unrelated
  to timeline storage/protocol.
- Timeline projection: `TimelineItemProjectionTest` 7/7 passed.
- Frontend regression: 6 files, 139/139 tests passed.
- Frontend type check: `pnpm exec tsc -b --pretty false` passed.
- Frontend production build: `pnpm build` passed.
- Frontend lint: modified TypeScript files passed ESLint.
- `git diff --check` passed.

## Deployment Notes

- Apply `db/migrations/20261104_agent_timeline_item.sql` before starting the application.
- Backend and frontend should be deployed together; legacy SSE fields remain for the existing renderer.
- The migration has not been executed against the real MySQL instance in this workspace.
- A real browser + real database SSE/history end-to-end check remains a manual deployment gate.
