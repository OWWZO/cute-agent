---
description: "Task list for dual LLM protocol, MCP modernization and live tool streaming"
---

# Tasks: Dual LLM Protocol, MCP Modernization & Live Tool Streaming

**Input**: Design documents from `specs/031-dual-llm-protocol/`

**Prerequisites**: `plan.md`, `spec.md`, `research.md`, `data-model.md`, `contracts/`, `quickstart.md`

**Tests**: Included because the specification requires measurable compatibility, fail-closed and end-to-end behavior.

**Organization**: Tasks are grouped by user story and ordered by dependency.

## Format

- `[P]`: Can run in parallel with other `[P]` tasks in the same phase.
- `[USn]`: Maps to the user story in `spec.md`.
- Every task includes exact repository paths.
- Do not run `git add`, `git commit`, `git push`, or revert unrelated changes.

---

## Phase 1: Setup (Shared Infrastructure)

**Purpose**: Prepare dependency, schema and shared-type foundations without changing runtime behavior.

- [X] T001 Update Spring Boot, Spring AI and dependency-management versions in `pom.xml`.
- [X] T002 Update Spring Boot 4 compatible MyBatis, MyBatis-Plus and MySQL connector coordinates in `pom.xml` and module POM files.
- [X] T003 Add `db/migrations/20261122_dual_llm_mcp_streaming.sql` with additive protocol, probe, working-memory and MCP configuration columns.
- [X] T004 Mirror the migration into `Cute-agent-app/src/main/resources/db/schema.sql`.
- [X] T005 [P] Add `ApiMode` enum in `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/ApiMode.java`.
- [X] T006 [P] Add MCP client-scope and capability enums under `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/mcp/model/`.
- [X] T007 [P] Add shared tool-argument redaction and truncation helper in `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/ToolArgumentPreviewSanitizer.java`.
- [X] T008 [P] Add protocol and MCP enum/type definitions in `ui/src/types/message.ts` and `ui/src/services/llmModelAdmin.ts` only where needed for backward-compatible optional fields.

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: Establish a clean Spring Boot 4 / Spring AI 2.1 / MCP SDK 2.x compile baseline. No user story work starts until this phase passes.

**CRITICAL**: `mvn clean test-compile -DskipTests` must pass before Wave 1 implementation.

- [X] T009 Run and record `mvn dependency:tree` for Spring AI, MCP SDK, MyBatis and MyBatis-Plus; resolve Spring Boot 4 conflicts in `pom.xml`.
- [X] T010 Remove the deleted `internalToolExecutionEnabled(false)` call and migrate affected option construction in `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiOptionsMapper.java`.
- [X] T011 Migrate MCP Java SDK imports and minimum client construction calls in `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/client/McpClientFactory.java` and `McpClientRuntime.java`.
- [X] T012 Update Spring AI OpenAI imports and types in `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiLlmCompletionAdapter.java`, `SpringAiMessageMapper.java` and `SpringAiResponseMapper.java`.
- [X] T013 Fix all remaining Spring Boot 4 / Spring AI 2.1 compile failures without adding new feature behavior in `Cute-agent-domain/src/main/java/`, `Cute-agent-case/src/main/java/`, `Cute-agent-infrastructure/src/main/java/`, `Cute-agent-app/src/main/java/`, `Cute-agent-api/src/main/java/` and `Cute-agent-trigger/src/main/java/`.
- [X] T014 Run `mvn clean test-compile -DskipTests` and record the first clean build result.
- [X] T015 Run existing high-risk regression tests for Chat Completions, HITL, Working Memory, Replay and MCP in `Cute-agent-domain/src/test/java/`, `Cute-agent-case/src/test/java/`, `Cute-agent-infrastructure/src/test/java/`, `Cute-agent-app/src/test/java/` and `ui/src/`; record any pre-existing failures separately.
- [X] T016 Define a protocol-neutral routing port in `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiProtocolRouter.java`.
- [X] T017 Extend domain MCP models for capability snapshots and prompt metadata under `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/mcp/model/`.

**Checkpoint**: Platform baseline compiles and existing behavior is characterized before feature expansion.

---

## Phase 3: User Story 1 - Existing Behavior Does Not Regress (Priority: P1)

**Goal**: Preserve current Chat Completions, streaming, tools, HITL, memory, replay and MCP behavior through the platform upgrade.

**Independent Test**: Existing representative model/MCP configuration completes normal chat, streaming, tool call, HITL resume and history refresh with the same user-visible behavior.

### Tests

- [X] T018 [P] [US1] Add a Chat Completions regression test for old API configs without protocol fields in `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/`.
- [X] T019 [P] [US1] Add stream/tool mapping regression tests for Spring AI 2.1 in `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/`.
- [X] T020 [P] [US1] Add HITL and working-memory hydrate regression tests in `Cute-agent-case/src/test/java/org/wwz/ai/test/application/agent/execute/`.

### Implementation

- [X] T021 [US1] Update Chat Completions message conversion in `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiMessageMapper.java`.
- [X] T022 [US1] Update Chat Completions response and usage mapping in `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiResponseMapper.java`.
- [X] T023 [US1] Update tool callback registration in `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiToolCallbackProvider.java`.
- [X] T024 [US1] Preserve synchronous MCP call behavior behind the upgraded runtime in `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java`.
- [X] T025 [US1] Verify Chat Completions leaves `provider_state_json` null in `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryProjector.java`.
- [X] T026 [US1] Verify history replay ignores unsupported new fields in `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ReplayProjector.java`.
- [X] T027 [US1] Run US1 tests and record exact commands/results in `specs/031-dual-llm-protocol/quickstart.md` execution notes if needed.

---

## Phase 4: User Story 2 - API Connection Selects Peer Protocol (Priority: P1)

**Goal**: Let administrators choose Chat Completions or Responses per API connection, with backward-compatible paths and per-model Responses probing.

**Independent Test**: Create two otherwise identical API connections for Chat Completions and Responses; each model uses the selected protocol and a failed Responses probe blocks only that Responses model.

### Tests

- [X] T028 [P] [US2] Add DTO/migration default tests for `API Connection.api_mode` and `API Connection.responses_path` from `data-model.md` in `Cute-agent-app/src/test/java/org/wwz/ai/test/dao/AiClientApiDaoTest.java`.
- [X] T029 [P] [US2] Add probe-gate tests for `Model Configuration.responses_probe_status`, `Model Configuration.responses_probe_at` and `Model Configuration.responses_probe_error` from `data-model.md` in `Cute-agent-case/src/test/java/org/wwz/ai/application/catalog/model/`.
- [X] T030 [P] [US2] Add UI tests for the optional protocol/path fields and probe state in `ui/src/pages/ModelAdmin/`.

### Implementation

- [X] T031 [US2] Add `apiMode` and `responsesPath` to `Cute-agent-api/src/main/java/org/wwz/ai/api/dto/AiClientApiRequestDTO.java` and `AiClientApiResponseDTO.java`.
- [X] T032 [US2] Add protocol/path fields to `Cute-agent-case/src/main/java/org/wwz/ai/application/catalog/api/ApiConfigCommand.java` and `ApiConfigApplicationService.java`.
- [X] T033 [US2] Add protocol/path fields to `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/catalog/model/AiClientApiConfig.java`.
- [X] T034 [US2] Add protocol/path fields to `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/dao/po/catalog/AiClientApiPO.java` and `Cute-agent-app/src/main/resources/mybatis/mapper/catalog_ai_client_api_mapper.xml`.
- [X] T035 [US2] Map the new API fields in `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/repository/catalog/CatalogApiConfigRepository.java` and `LlmModelConfigRepository.java`.
- [X] T036 [US2] Add probe status/time/error fields to `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/dao/po/catalog/AiClientModelPO.java` and the corresponding MyBatis mapper.
- [X] T037 [US2] Add probe record/status domain objects and repository methods under `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/adapter/repository/` and `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/repository/`.
- [X] T038 [US2] Invalidate Responses probe state when `API Connection.api_mode` or `API Connection.responses_path` changes in `Cute-agent-case/src/main/java/org/wwz/ai/application/catalog/api/ApiConfigApplicationService.java`.
- [X] T039 [US2] Implement a minimal real Responses probe in `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/OpenAiResponsesProbeAdapter.java`.
- [X] T040 [US2] Expose a per-model probe application service and admin endpoint in `Cute-agent-case/src/main/java/org/wwz/ai/application/catalog/model/` and `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/`.
- [X] T041 [US2] Enforce model selectability from `Model Configuration.responses_probe_status` in `Cute-agent-case/src/main/java/org/wwz/ai/application/catalog/model/ModelConfigApplicationService.java`.
- [X] T042 [US2] Add protocol, responses path and probe controls to `ui/src/pages/ModelAdmin/index.tsx` and `ui/src/services/llmModelAdmin.ts`.
- [X] T043 [US2] Validate the admin contract in `specs/031-dual-llm-protocol/contracts/admin-config-api.md` with DTO/controller tests.

---

## Phase 5: User Story 3 - Responses Supports Full Agent Semantics (Priority: P1)

**Goal**: Add Responses text, reasoning, streaming, tool calls, usage and resumable opaque continuation state without changing domain message contracts.

**Independent Test**: A Responses model completes reasoning -> tool call -> tool result -> final text, including HITL resume after refresh, with correct usage and no opaque leakage.

### Tests

- [X] T044 [P] [US3] Add Responses request/response mapping tests in `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/`.
- [X] T045 [P] [US3] Add `Working Memory Message.provider_state_json` project/hydrate/clear tests from `data-model.md` in `Cute-agent-case/src/test/java/org/wwz/ai/test/application/agent/execute/`.
- [X] T046 [P] [US3] Add a Responses HITL resume integration test in `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/`.

### Implementation

- [X] T047 [US3] Add hidden continuation metadata to `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/dto/Message.java` without exposing it to public APIs.
- [X] T048 [US3] Add `providerStateJson` to `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryMessage.java`.
- [X] T049 [US3] Persist/read `Working Memory Message.provider_state_json` in `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryProjector.java`, `Cute-agent-app/src/main/resources/mybatis/mapper/working_memory_message_mapper.xml` and `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/dao/cute/IWorkingMemoryMessageDao.java`.
- [X] T050 [US3] Split current infrastructure behavior into `SpringAiChatCompletionAdapter.java` and `SpringAiResponsesAdapter.java` under `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/`.
- [X] T051 [US3] Turn `SpringAiLlmCompletionAdapter.java` into a backward-compatible protocol router over `SpringAiProtocolRouter.java`.
- [X] T052 [US3] Add Chat Completions options mapping in `SpringAiOptionsMapper.java` and Responses options mapping in a new `SpringAiResponsesOptionsMapper.java`.
- [X] T053 [US3] Add Responses message conversion in a new `SpringAiResponsesMessageMapper.java` while preserving existing domain `Message` semantics.
- [X] T054 [US3] Map Responses text, reasoning, tool calls, finish reason and usage in a new `SpringAiResponsesResponseMapper.java`.
- [X] T055 [US3] Preserve ordered opaque provider items in a new `ResponsesContinuationCodec.java` under `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/`.
- [X] T056 [US3] Reuse continuation state only when `Model Configuration.api_id`, model name and protocol match in `ResponsesContinuationCodec.java` and the Responses adapter.
- [X] T057 [US3] Clear incomplete `provider_state_json` when a run reaches a terminal state in `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java`.
- [X] T058 [US3] Ensure `providerStateJson` is excluded from timeline, public conversation DTOs, Session Search and LTM projection under `Cute-agent-case/`, `Cute-agent-trigger/` and `Cute-agent-infrastructure/`.
- [X] T059 [US3] Add Responses usage mapping to existing LLM invocation ledger fields in `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmInvocationLedger.java`.
- [X] T060 [US3] Verify Responses reasoning text continues to use the current `llm_reasoning` UI path while opaque state remains hidden in `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/StreamResponseHandler.java`.

---

## Phase 6: User Story 5 - MCP Client Upgrade Without Service Interruption (Priority: P1)

**Goal**: Upgrade the MCP client to async-first, old/MODERN negotiation, scoped clients, capability validation, cooldown and local snapshot refresh.

**Independent Test**: Existing and MODERN MCP servers both work; stopping one enters cooldown while another server and local tools continue; a list_changed notification refreshes only its own service.

### Tests

- [X] T061 [P] [US5] Add old/MODERN negotiation tests in `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/McpStreamableHttpSupportTest.java`.
- [X] T062 [P] [US5] Add cooldown and missing-capability tests in `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/`.
- [X] T063 [P] [US5] Add local-refresh and in-flight snapshot isolation tests in `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/mcp/`.

### Implementation

- [X] T064 [US5] Add `clientScope`, `requiredCapabilities` and `cooldownSeconds` to `Cute-agent-api/src/main/java/org/wwz/ai/api/dto/AiClientToolMcpRequestDTO.java`, `ResponseDTO.java` and `Cute-agent-case/src/main/java/org/wwz/ai/application/catalog/mcp/McpConfigCommand.java`.
- [X] T065 [US5] Add `MCP Configuration.client_scope`, `MCP Configuration.required_capabilities_json` and `MCP Configuration.cooldown_seconds` from `data-model.md` to `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/catalog/model/AiClientToolMcpConfig.java`.
- [X] T066 [US5] Add the same fields to `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/dao/po/catalog/AiClientToolMcpPO.java` and the MCP MyBatis mapper.
- [X] T067 [US5] Map the new MCP configuration fields in `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/repository/catalog/CatalogMcpConfigRepository.java`.
- [X] T068 [US5] Replace `McpClientRuntime`'s sync-only model with async-first runtime fields in `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/client/McpClientRuntime.java`.
- [X] T069 [US5] Create async clients for SSE, STDIO and Streamable HTTP in `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/client/McpClientFactory.java`.
- [X] T070 [US5] Implement `SHARED`, `PER_REQUEST` and `CUSTOM` runtime selection in a new `McpClientScopeResolver.java`.
- [X] T071 [US5] Add protocol negotiation state to `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/model/McpServerDescriptor.java`.
- [X] T072 [US5] Create an immutable `McpCapabilitySnapshot` runtime type under `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/`.
- [X] T073 [US5] Refactor `McpRegistry.reload()` into global admin reload and per-service atomic refresh adapters in `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java`.
- [X] T074 [US5] Register list-change subscriptions for tools, resources and prompts in `McpRegistry.java` and `McpClientRuntime.java`.
- [X] T075 [US5] Implement per-service cooldown state and recovery probing in a new `McpCooldownManager.java`.
- [X] T076 [US5] Enforce `MCP Configuration.required_capabilities_json` during snapshot activation in `McpRegistry.java`.
- [X] T077 [US5] Emit the cooldown error contract from `specs/031-dual-llm-protocol/contracts/stream-events.md` in `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolCallEventEmitter.java`.
- [X] T078 [US5] Add MCP scope/capability/cooldown fields and status display to `ui/src/services/mcpAdmin.ts` and `ui/src/pages/CapabilityLibrary/index.tsx`.

---

## Phase 7: User Story 7 - Live Tool Arguments and MCP Progress Are Visible (Priority: P1)

**Goal**: Stream cumulative tool arguments for both LLM protocols and show MCP execution progress in the same tool card.

**Independent Test**: Chat Completions and Responses each stream parallel tool arguments into independent cards; sensitive values are redacted, incomplete JSON is not executable, and MCP progress updates in place.

### Tests

- [X] T079 [P] [US7] Add backend delta-emission tests for both protocols in `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/StreamResponseHandlerTest.java`.
- [X] T080 [P] [US7] Add UI merge/format/redaction tests in `ui/src/utils/chat.test.ts` and `ui/src/utils/chat/toolCalls.test.ts`.
- [X] T081 [P] [US7] Add MCP progress and cancel tests in `ui/src/components/Dialogue/tools/toolRegistry.test.tsx` and the backend MCP test suite.

### Implementation

- [X] T082 [US7] Add throttled cumulative tool-argument emission in `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/StreamResponseHandler.java`.
- [X] T083 [US7] Add a stable per-call streaming key and final-ID rebinding in `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/StreamResponseHandler.java` and `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolCallEventEmitter.java`.
- [X] T084 [US7] Reuse `ToolArgumentPreviewSanitizer.java` before exposing delta and final input payloads.
- [X] T085 [US7] Add optional TypeScript fields for cumulative arguments, streaming state, truncation and progress in `ui/src/types/message.ts`.
- [X] T086 [US7] Ensure `ui/src/utils/chat.ts` merges `tool_call_delta` and final `tool_call` using the contract in `specs/031-dual-llm-protocol/contracts/stream-events.md`.
- [X] T087 [US7] Update `ui/src/components/Dialogue/tools/ToolArgStreamPreview.tsx` and `ToolArgStreamCard.tsx` for raw partial JSON, final formatted JSON, truncation notice and stable parallel cards.
- [X] T088 [US7] Update `ui/src/components/Dialogue/tools/McpToolCall.tsx` to display progress text/percent without changing the final result layout.
- [X] T089 [US7] Ensure `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java` only executes complete arguments.

---

## Phase 8: User Story 4 - Failure, Switching and Degradation Are Predictable (Priority: P2)

**Goal**: Keep fallback, redaction and failures predictable across protocol/model changes.

**Independent Test**: Missing Responses support, cross-protocol fallback, state mismatch and streaming interruption produce explicit outcomes without duplicate tools or hidden protocol switches.

### Tests

- [X] T090 [P] [US4] Add missing/corrupt continuation-state tests in `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/`.
- [X] T091 [P] [US4] Add explicit and implicit fallback tests in `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/`.

### Implementation

- [X] T092 [US4] Route errors through protocol-aware, redacted diagnostics in `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiProtocolRouter.java`.
- [X] T093 [US4] Fail closed when continuation state is absent, corrupt or mismatched in `ResponsesContinuationCodec.java` and `SpringAiResponsesAdapter.java`.
- [X] T094 [US4] Preserve current per-call fallback semantics in `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM.java` and `LlmModelFallback.java`, rebuilding cross-protocol requests from normalized messages.
- [X] T095 [US4] Ensure API/model protocol errors do not auto-switch protocols when no explicit fallback exists in `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/retry/`.
- [X] T096 [US4] Add redaction checks for `contracts/stream-events.md` and `contracts/admin-config-api.md` error payloads.

---

## Phase 9: User Story 6 - MCP Input, Prompts and Cancellation Work (Priority: P2)

**Goal**: Add MCP InputRequired HITL, explicit Prompts/Completions and cancellation propagation.

**Independent Test**: MCP tool pauses for input, survives refresh/resume, prompt usage requires explicit selection, and stop cancels the call and ignores late events.

### Tests

- [X] T097 [P] [US6] Add MCP Prompts/Completions contract tests in `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/`.
- [X] T098 [P] [US6] Add InputRequired/resume/cancel tests in `Cute-agent-case/src/test/java/org/wwz/ai/test/application/agent/askuser/` and `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/`.

### Implementation

- [X] T099 [US6] Add prompt and completion models/ports under `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/mcp/`.
- [X] T100 [US6] Implement prompt list/get/completion in `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java`.
- [X] T101 [US6] Add explicit prompt selection APIs in `Cute-agent-case/src/main/java/org/wwz/ai/application/catalog/mcp/` and `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/`.
- [X] T102 [US6] Add prompt preview/completion UI to `ui/src/pages/CapabilityLibrary/index.tsx` and `ui/src/services/mcpAdmin.ts`.
- [X] T103 [US6] Extend `HITL User Question.resume_context_json` with the `mcpInput` shape defined in `data-model.md` in `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/askuser/UserQuestionResumeContext.java`.
- [X] T104 [US6] Map MCP InputRequired to the existing AskUserQuestion flow in `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java` and `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/askuser/`.
- [X] T105 [US6] Propagate cancellation from `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/cancel/` into MCP async calls and progress subscriptions.
- [X] T106 [US6] Drop late MCP results/progress using run and toolCallId guards in `McpRegistry.java` and `ToolExecutionPipeline.java`.
- [X] T107 [US6] Document Prompt/Completion and InputRequired contracts in `contracts/admin-config-api.md` and `contracts/stream-events.md`.

---

## Phase 10: Polish & Cross-Cutting Concerns

**Purpose**: Full validation, compatibility and cleanup across all stories.

- [X] T108 [P] Add any missing unit tests for new utilities under `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/` and `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/`.
- [X] T109 [P] Add UI regression tests for replay compatibility and missing progress fields in `ui/src/utils/chat.test.ts`.
- [X] T110 Run `mvn clean test-compile -DskipTests` and fix all compile errors.
- [X] T111 Run targeted backend tests from `specs/031-dual-llm-protocol/quickstart.md`.
- [X] T112 Run `pnpm --dir ui test` and `pnpm --dir ui build`; compare failures to the existing baseline.
- [ ] T113 Execute the end-to-end scenarios in `specs/031-dual-llm-protocol/quickstart.md` and record actual outcomes.
- [X] T114 Run `git diff --check` and inspect changed files without staging them.
- [X] T115 Update `docs/README.md` or relevant operational notes with the new protocol/MCP defaults and migration steps.
- [X] T116 Verify no `provider_state_json`, `requestState`, tool delta or MCP progress leaked into user-facing history or logs.
- [X] T117 Confirm no `git add`, commit, push, unrelated revert, or accidental runtime artifact was produced.

---

## Dependencies & Execution Order

### Phase Dependencies

- Phase 1 Setup: no dependencies.
- Phase 2 Foundational: depends on Phase 1 and blocks all stories.
- US1: depends on Phase 2; establishes the baseline for protocol work.
- US2: depends on Phase 2; can start after platform compile.
- US3: depends on US2 for API protocol routing and probe/config contracts.
- US5: depends on Phase 2; can run in parallel with US1/US2 after MCP compile baseline.
- US7: depends on US1 and US3 for both protocol stream sources; UI portions can start after contract review.
- US4: depends on US2 and US3.
- US6: depends on US5.
- Polish: depends on all selected stories.

### Story Dependency Graph

```text
Setup
  -> Foundational
      -> US1
      -> US2 -> US3 -> US7
      -> US5 -> US6
      -> US4 (after US2 + US3)
```

### Within Each Story

- Write/execute the focused regression test first when the task is test-first.
- Models and contracts before services.
- Services before controllers/UI integration.
- Run the story's independent test before moving to the next dependent story.

---

## Parallel Opportunities

- `T005-T008` setup types/helpers can run in parallel after `T003-T004` schema shape is fixed.
- `T018-T020`, `T028-T030`, `T044-T046`, `T061-T063`, `T079-T081`, `T090-T091`, `T097-T098` are test-only parallel groups.
- US1 and US5 backend work can run in parallel after Phase 2 if they do not touch the same MCP runtime files.
- US2 config/UI and US5 config/UI can run in parallel once shared schema and DTO conventions are agreed.
- US7 frontend work (`T085-T088`) can run in parallel with backend delta emitter (`T082-T084`) after the stream-event contract is accepted.

---

## Implementation Strategy

### MVP

1. Complete Setup + Foundational.
2. Complete US1.
3. Validate old Chat Completions, MCP and HITL behavior.

This is the minimum safe platform-upgrade increment. It is not sufficient for the full feature release.

### Incremental Delivery

1. Platform upgrade + US1 regression.
2. US2 API protocol selection and probe.
3. US3 Responses adapter + continuation.
4. US5 MCP client modernization.
5. US7 tool streaming + MCP progress.
6. US4 failure/fallback behavior.
7. US6 MCP InputRequired/Prompts/Completions.

### Release Gate

The feature is not complete until all P1 stories and the two P2 stories have passing independent tests, `quickstart.md` scenarios are executed, and the final `git diff --check` is clean.

---

## Notes

- `data-model.md` is canonical for field constraints; task citations use the exact `Entity.field` names above.
- Do not commit after each task; this repository run is explicitly no-add/no-commit/no-push.
- Keep unrelated pre-existing changes untouched.
- Do not run parallel MCP compiles or evals in the same workspace.
- Record actual command results; do not report a scenario as passing based only on compilation.
- 2026-11-23 offline validation: backend `test-compile`, targeted protocol/MCP/HITL tests, UI `tsc`, UI full Vitest (217 files / 1961 tests) and production build passed; details are in `quickstart.md`.
- T113 remains open. No real Chat Completions, Responses, legacy MCP, MODERN MCP and InputRequired service credentials were available, so external E2E scenarios were not claimed as passed.
- `git diff --check` was executed and found pre-existing whitespace warnings in unrelated UI files (new blank line at EOF); no files were staged or rewritten.
