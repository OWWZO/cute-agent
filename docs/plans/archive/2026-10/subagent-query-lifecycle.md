# Sub-agent query lifecycle

> 2026-12-22 核查确认已实现/已被后续重构覆盖（文档状态未回填），归档。

Implement this change. Query-style notification stays: the parent does not auto-wake when a child finishes. The parent reads results with `TaskOutput`. `Agent` only creates children. `SendMessage` guides a running child or resumes a stopped one.

## Goal

After this change:

| Tool | Behavior |
|---|---|
| `Agent` | Create a new child only. Params stay `description`, `prompt`, `subagent_type`, `run_in_background`. `resume_agent_id` is removed. |
| `SendMessage` | If the target is running: inject into its mailbox (current path). If completed / failed / stopped: background resume with `agent.run(query=message)`, return a new `task_id` and the same `agentId`. |
| `TaskOutput` | Drop `timeout`. `block=false` returns current status immediately (may be called repeatedly). `block=true` (default) waits until `completed` / `failed` / `stopped`. |
| `TaskStop` | Unchanged. |

## Non-goals (do not implement)

- Do not inject child results into the parent inject queue.
- Do not resurrect the parent `ReactImplAgent` after `run()` returns.
- Do not call `executor.run()` a second time on the parent.
- Do not keep occupancy until background tasks drain. Parent still `finishRun`s and releases occupancy when its own loop ends. SSE still stays open until `stream_settle`.
- Do not cascade `TaskStop` / user stop onto detached background children (keep current behavior).
- Do not change ledger table semantics.

## Invariants

1. Parent learns a child finished only by calling `TaskOutput`, or on a later user turn that calls it.
2. Resume of a finished child is `SendMessage`, never `Agent`.
3. Wake path uses `SubAgentRunner.run(..., resumeAgentId, prompt=message)`. Do not also `offer` that same message into the mailbox.
4. Running path only `offer`s inject. Do not start a second child.
5. Same-JVM wait uses `task.wait` / `notifyAll`. DB poll every 250ms only when `future == null`.
6. `TaskOutput(block=true)` returns on terminal status, parent-run cancel, or thread interrupt. It has no timeout parameter.
7. Background spawn and SendMessage resume share one execution/settlement helper. Do not copy `executeBackground`.

## Current code to read first

- `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/AgentDispatchTool.java`
- `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/planmode/TaskOutputTool.java`
- `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/planmode/SendMessageTool.java`
- `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/RuntimeBackgroundTaskRegistry.java`
- `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentRunner.java`
- `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java` (`awaitToolBatch`)
- `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/prompt/PlanSolvePrompt.java`
- `Reactor-agent-app/src/test/java/org/wwz/ai/test/stream/BackgroundStreamSettleTest.java`
- `ui/src/utils/chat/agentRuntimeProjector.ts` (`projectDockTasks`)

## Slice 1 — unbounded TaskOutput wait

### Registry

In `RuntimeBackgroundTaskRegistry`:

- Add `awaitUntilTerminal(String taskId)` that waits until status is not `running`.
- Return immediately if already terminal.
- Wake on existing `notifyAll` from `complete` / `fail` / `stop`.
- If `task.future == null` and persistence exists, keep the 250ms DB refresh.
- Break on `InterruptedException` (restore interrupt) and when parent `RunCancellation` is cancelled if that token is reachable from the task. Task-level `cancellation` already exists on `RuntimeBackgroundTask`; also stop waiting when `task.cancellation.isCancelled()` after a wakeup, but still return the task snapshot (may still be `running` until `stop` lands). Prefer: wait until terminal **or** interrupt. Parent cancel of a `TaskOutput` wait should happen because the tool thread is interrupted or the parent run cancellation is checked inside the wait loop via `AgentContext` — do the check in `TaskOutputTool`, not by inventing a new registry API, unless the wait loop needs `AgentContext`. Simplest: `awaitUntilTerminal` accepts an optional `BooleanSupplier abort`; `TaskOutputTool` passes `() -> agentContext.isRunCancelled()`.

### TaskOutputTool

- Delete `timeout` from `toParams()`, description, and `coerceTimeout`.
- Keep `block`, default `true`.
- `block=false` + `running` → `retrieval_status=not_ready`, return now.
- `block=true` + `running` → `awaitUntilTerminal`. If still `running` after abort, `retrieval_status=not_ready` (or `cancelled` if you add it). Delete `timeout` retrieval status and its message.
- Description: wait until terminal when `block=true`; poll with `block=false`; `task_id` from `Agent` / resume `SendMessage`.

### Tool batch

`ToolExecutionPipeline.awaitToolBatch`: if the batch contains a `TaskOutput` call, use `all.get()` with no timeout (same as `timeoutSeconds <= 0`). Other tools in that batch still run; do not cancel them at 600s because TaskOutput is waiting. Parent cancel still interrupts the batch.

Identify TaskOutput by `TaskToolNames.TASK_OUTPUT`.

### Tests

`Reactor-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/BackgroundAgentTaskTest.java`:

- existing `awaitTerminalUnblocksOnComplete` — switch to `awaitUntilTerminal` or keep wrapping with a large timeout only if you leave `awaitTerminal` as a delegate. Prefer replacing wait-forever tests to call `awaitUntilTerminal`.
- new: interrupt/cancel aborts wait.
- `TaskOutputTool` unit test (new or next to `PlanModeToolsTest`): schema has no `timeout`; `block=false` while running returns `not_ready`; `block=true` returns after `complete`.

Verify:

```text
mvn -pl Reactor-agent-domain -am "-Dtest=BackgroundAgentTaskTest,PlanModeToolsTest" -DskipTests=false test
```

Done when: no `timeout` field on TaskOutput; `block=true` has no millisecond cap inside the tool; tests above pass.

## Slice 2 — Agent is a factory

### AgentDispatchTool

- Remove `resume_agent_id` from `toParams()` and `execute`.
- If the model still sends `resume_agent_id`, return failure: use `SendMessage(to=agentId, message=…)`.
- Description: create a new child; `run_in_background=true` returns `task_id` + `agentId`; running guidance and post-exit wake are `SendMessage`; results are `TaskOutput`.
- `buildObservationData`: on failure do not put `resume_agent_id`. Put `agentId` only.
- Keep sync create (`run_in_background` absent/false) and background create.

### SubAgentRunner copy

Replace strings that tell the parent to call `Agent(resume_agent_id=…)` with `SendMessage(to="<agentId>", message=…)`.

### Tests

- Dispatch with `resume_agent_id` set → failure payload, child not started.
- Existing background dispatch tests still pass (`SubAgentParentToolUseIdTest`).

Done when: grep for `resume_agent_id` in domain main/java is empty (or only a failure hint string). Child create still works.

## Slice 3 — extract background runner, SendMessage resume

### Extract

Move background submit/settle from `AgentDispatchTool.executeBackground` into a package-visible collaborator, e.g. `BackgroundSubAgentExecutor` in `runtime/subagent` or `runtime/tool/common`.

It must:

- `registerLocalAgent`
- preassign `agentId` (resume uses existing id; create uses `newAgentId()`)
- `SessionAgentMailboxHub.queue` before submit
- submit on the existing `BACKGROUND_EXECUTOR` (keep one pool)
- capture `parentToolUseId` on the **caller** thread
- `subAgentRunner.run(parent, description, prompt, type, resumeAgentId, taskCancel, preferredAgentId, parentToolUseId)`
- `complete` / `fail` / stopped patch
- `persistLedgerSettlement` + `emitBackgroundSettlement` (today these are private on `AgentDispatchTool` — move with the helper or keep as statics the helper calls)

`AgentDispatchTool` create-background and `SendMessage` resume both call this.

### SendMessageTool

Resolution order stays: `to` as `task_id`, then `agentId` on any task, then live mailbox.

| Target state | Action |
|---|---|
| running, or mailbox active | `offer` inject. Return `{ok, queued, agentId, task_id?}`. |
| completed / failed / stopped | Resume: require working memory for that `agentId` (same check `SubAgentRunner` does). Start background helper with `resumeAgentId=agentId`, `prompt=message`, `description` from summary or `"resume-" + agentId`. `parentToolUseId` = current SendMessage toolCallId (`agentContext.getCurrentToolArtifactSource().getToolCallId()`). Return immediately `{ok, resumed:true, agentId, task_id}` where `task_id` is **new**. |
| unknown / no memory | failure / soft-fail with hint. |

Do not inject on the resume path.

Running + SendMessage must not create a new background task.

### Tests

New domain tests (prefer `Reactor-agent-domain`, no Spring):

- running → queue size increases, registry running count unchanged.
- completed task + SendMessage → new running task, same `agentId`, different `task_id`.
- missing memory → no new task.
- `Agent` + `resume_agent_id` still fails (slice 2).

App tests that mention resume via Agent: update to SendMessage.

`BackgroundStreamSettleTest`: unchanged semantics (parent may finish while child runs; `stream_settle` after last child). If SendMessage resume holds the stream, the same hub `hasRunning` path applies.

Verify:

```text
mvn -pl Reactor-agent-domain -am "-Dtest=BackgroundAgentTaskTest,SendMessageMailboxTest" -DskipTests=false test
mvn -pl Reactor-agent-app "-Dtest=BackgroundStreamSettleTest,SubAgentParentToolUseIdTest" -Dsurefire.failIfNoSpecifiedTests=false -DskipTests=false test
```

Done when: resume only exists on SendMessage; create-background and resume-background share one helper.

## Slice 4 — prompts

Edit:

- `PlanSolvePrompt.ORCHESTRATION`
- `AgentDispatchTool.getDescription`
- `SendMessageTool.getDescription`
- `TaskOutputTool.getDescription`

Required facts in the orchestration block:

- `Agent` starts a new worker only.
- `SendMessage` guides a live worker; wakes a finished/failed/stopped worker in the background and returns a new `task_id`.
- `TaskOutput(block=true)` waits until terminal; `block=false` peeks.
- Confirm real paths with `workspace_*` before the next worker prompt.

`PlanSolvePromptOrchestrationTest` (or equivalent) must assert the new sentences, not `resume_agent_id`.

Done when: that test passes and tool descriptions match the table in Goal.

## Slice 5 — UI Dock for SendMessage resume

`projectDockTasks` today keeps `isAgentDispatchTask && isRunInBackgroundAgent`.

Resume is a `SendMessage` tool card with nested sub-agent events and `run_in_background` on settlement.

- Treat a SendMessage result with `resumed: true` / `run_in_background: true` / nested `subAgentId` as a dock task.
- Keep attaching `subagent_progress` by `parentToolUseId` (now the SendMessage `toolCallId`).
- Add/adjust tests in `ui/src/utils/chat/agentRuntimeProjector.test.ts` and `backgroundAgentSplit.test.ts`.

```text
cd ui && pnpm test -- agentRuntimeProjector backgroundAgentSplit
```

(or the repo’s existing vitest invocation for those files)

Done when: a resumed SendMessage background child appears in Dock the same way a created `Agent(run_in_background)` child does.

## Out of scope files

Do not edit occupancy release in `GptQueryApplicationService.endOccupancy` / `completeProjectionUnlessBackgroundRunning` except if a test compile breaks.

Do not change `ai_agent_background_task` schema.

Do not add parent continuation / park / auto-inject.

## Implementation order

1. Slice 1 (wait)  
2. Slice 2 (factory)  
3. Slice 3 (SendMessage resume + shared helper)  
4. Slice 4 (prompts)  
5. Slice 5 (UI)

Commit per slice if the user asked for commits; otherwise leave working tree as-is.

## Acceptance

A coordinating parent can:

1. `Agent(run_in_background=true)` → `{task_id, agentId, status:running}`.
2. `SendMessage` to that `agentId` while running → inject only.
3. `TaskOutput(block=false)` → `running` / `not_ready` without waiting.
4. `TaskOutput(block=true)` → returns only after the child is terminal; no timeout field.
5. After the child completed, `SendMessage` → new `task_id`, same `agentId`, child hydrates memory and runs `message` as the user query.
6. `Agent(..., resume_agent_id=...)` → failure.
7. Parent loop may end while a child runs; occupancy is free; Dock/SSE continue until `stream_settle`.
)