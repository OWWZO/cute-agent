# Feature Specification: Hermes-Style Full Context Compaction

**Feature Branch**: `024-hermes-full-compact`  
**Created**: 2026-08-31  
**Status**: Draft  
**Input**: User description: "Optimize Reactor-agent full LLM context compaction to align with Hermes full compaction (prompts, windowing, injection, grounding, role selection, fallback). Do not change microcompact or pre-compaction tool-result pruning. Disable session-memory fast path that drops middle turns without LLM merge."

## Existing System Context *(mandatory for brownfield features)*

- **Affected Modules**: `Reactor-agent-domain` (working-memory compaction rules and prompt contract), `Reactor-agent-infrastructure` (session context compaction orchestration), `Reactor-agent-app` (compaction configuration and regression tests). Entry strategies and mid-run hooks may call the same service but are not the primary change surface.
- **Existing Capabilities to Reuse**: Request-entry and mid-run compaction triggers; working-memory projection load/persist; LTM pre-compact flush hooks; token-budget threshold calculation; tool-call/result pair safety; drop-oldest last-resort fallback; compaction audit/projection persistence; Execution Ledger as immutable execution truth.
- **Out of Scope**: Microcompact (remains experimental/disabled); pre-compaction deterministic tool-result pruning/clearing; `ui/`, `reactor-tool/`, `reactor-client/` changes; Execution Ledger schema or semantics; creating a second primary transcript/ledger path.
- **Current Constraints**: Working memory is the only LLM-facing projection that compaction may rewrite; ledger facts must stay unchanged. Sub-agent memory scopes must not flush into the main agent long-term memory. Compaction must preserve tool-call/result pairing integrity.

## Clarifications

### Session 2026-08-31

- Q: On permanent summarizer auth/quota failure, what is the default behavior? → A: Always abort without mutating working memory (no fallback handoff and no drop-oldest for that attempt).
- Q: When the full-LLM compaction circuit is open after consecutive failures, what should over-threshold compaction do first? → A: Skip LLM and build a deterministic local fallback handoff; use drop-oldest only if still over threshold.
- Q: What is the maximum acceptable wait for the full-compaction summarizer call before treating it as a transient failure? → A: 120 seconds; then follow the transient-failure path to local fallback.
- Q: How strictly must compaction handoffs handle secrets/credentials? → A: Prompt-only instruction to the summarizer; no deterministic secret-scanning/redaction pass on summary input or fallback output in this feature.
- Q: Must compaction audit/observability distinguish final strategies? → A: Yes — at least full-llm, local-fallback, abort-unchanged, and drop-oldest.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Long conversation continues with faithful handoff (Priority: P1)

A user works with an agent across many turns until context pressure is high. The system compresses earlier turns into a structured handoff summary, keeps recent turns verbatim, and the agent continues the *latest* user request without inventing a summarizer persona or resurrecting stale tasks.

**Why this priority**: This is the core continuity value of full compaction; without it, long sessions either fail on context limits or lose the active task.

**Independent Test**: Seed a session whose working memory exceeds the compaction threshold with a clear latest user ask and earlier completed work; trigger compaction; verify the next model-facing history contains one handoff summary plus a recent verbatim tail, and that the latest user ask remains actionable.

**Acceptance Scenarios**:

1. **Given** working memory exceeds the compaction threshold and no reusable prior handoff exists, **When** request-entry or mid-run compaction runs, **Then** earlier turns are replaced by a structured checkpoint summary and recent turns remain verbatim after a clear summary end boundary.
2. **Given** compaction has completed, **When** the agent continues, **Then** it treats the handoff as background reference and responds only to the latest user message after the summary, not to historical tasks mentioned only inside the summary.
3. **Given** a successful compaction, **When** the next request loads ready working memory, **Then** it hydrates the compacted projection (summary + recent tail + new user input), not the pre-compaction full history.

---

### User Story 2 - Repeated compaction updates the checkpoint instead of discarding middle work (Priority: P1)

After an earlier compaction, the session grows again past the threshold. The system updates the previous checkpoint with new middle turns rather than silently dropping those turns while only reusing the old summary and a new tail.

**Why this priority**: The current session-memory-style shortcut can lose middle turns; aligning full compaction requires iterative checkpoint updates.

**Independent Test**: Start from a compacted working memory, append enough new middle turns to exceed threshold again, run compaction, and verify the new handoff incorporates the new middle content while keeping a fresh recent tail.

**Acceptance Scenarios**:

1. **Given** working memory already begins with a prior handoff summary and later exceeds threshold again, **When** full compaction runs, **Then** the system produces an updated checkpoint that merges still-relevant prior summary content with newly compacted middle turns.
2. **Given** session-memory fast-path reuse is disabled by default, **When** threshold is exceeded with an existing summary, **Then** the system does not choose a “keep old summary + new tail and drop middle without merge” strategy as the primary path.

---

### User Story 3 - Active task and recent visible reply survive windowing (Priority: P2)

During compaction window selection, the system protects a small early head on first compaction, keeps a recent tail sized relative to the pressure threshold, and forcibly retains the latest actionable user turn and the latest user-visible assistant reply so the active task and last shown answer are not absorbed only into opaque summary text.

**Why this priority**: Continuity failures most often come from losing the current ask or the last visible answer even when a summary exists.

**Independent Test**: Build a transcript where the latest actionable user message and latest visible assistant reply would fall outside a naive token tail; run windowing; verify both remain in the verbatim tail and that first-compaction head protection decays on later compactions.

**Acceptance Scenarios**:

1. **Given** first full compaction of a session, **When** the compress window is chosen, **Then** a small protected head of early non-system turns may remain verbatim in addition to the recent tail.
2. **Given** a later full compaction after a handoff already exists, **When** the compress window is chosen, **Then** extra early-head protection decays so early turns do not permanently fossilize.
3. **Given** any full compaction, **When** the recent tail is selected, **Then** the latest actionable user turn and latest user-visible assistant reply are included in the verbatim tail whenever they exist outside the protected head.

---

### User Story 4 - Compaction remains usable when summarization fails (Priority: P2)

If the summarization attempt fails or returns empty, the system still produces a deterministic local fallback checkpoint when possible, instead of immediately deleting oldest turns with no continuity record. Only after fallback/assembly still cannot fit, or under permanent abort conditions, does it fall back further or leave the transcript unchanged.

**Why this priority**: Provider outages should degrade continuity gracefully rather than erase middle context without a handoff.

**Independent Test**: Force summarization failure on an over-threshold transcript; verify a structured local fallback handoff is inserted when allowed; verify permanent credential/quota-style failures can abort without mutating working memory; verify still-over-budget results may then drop oldest tool-safe prefixes as last resort.

**Acceptance Scenarios**:

1. **Given** full summarization fails transiently, or the full-LLM circuit is open after consecutive failures, **When** over-threshold compaction still needs a handoff, **Then** the system inserts a deterministic structured handoff covering recoverable local anchors and still preserves the recent tail (without calling the summarizer while the circuit is open).
2. **Given** summarization fails for a permanent access/quota class failure, **When** that failure is classified as permanent, **Then** compaction aborts for the attempt: working memory is left unchanged, and neither local fallback handoff nor drop-oldest runs.
3. **Given** a handoff (LLM or fallback) still leaves context over threshold, **When** last-resort reduction runs, **Then** oldest tool-safe prefixes may be dropped until under threshold while keeping at least a minimal usable remainder.

---

### User Story 5 - Handoff injection stays provider-safe and role-clear (Priority: P3)

The injected handoff uses an explicit reference-only prefix and end marker. Its role is chosen to avoid invalid adjacent role sequences; when no standalone role works, the handoff is merged into the first suitable tail message with clear delimiters. The historical-task section is grounded to the real latest unresolved user text when available.

**Why this priority**: Prevents poisoned histories, summarizer-persona leakage, and “resume stale task” behavior after compaction.

**Independent Test**: Construct head/tail role combinations that would collide; verify standalone role selection or merge-into-tail; verify historical-task section matches the real latest actionable user text even if the raw summary drifted.

**Acceptance Scenarios**:

1. **Given** a successful summary body, **When** it is reinjected, **Then** it carries a reference-only prefix and an explicit end boundary telling the agent to answer the message below, not the summary.
2. **Given** neighboring visible roles would make either user or assistant summary invalid, **When** assembly runs, **Then** the system merges the handoff into the appropriate tail message with prior-context delimiters instead of emitting a colliding standalone message.
3. **Given** a real latest actionable user turn exists in the compacted region or anchors, **When** post-processing runs, **Then** the Historical Task Snapshot section is overwritten to that verbatim user text (or a precise grounded form), not left to an untrusted paraphrase.

---

### Edge Cases

- Working memory already contains a legacy continuation-style summary prefix from older compaction; new compaction must still recognize and update it.
- Transcript contains only tool-call assistant turns with no user-visible assistant text; assistant-tail anchoring must not invent a visible reply.
- No actionable user turn survives in head or tail; assembly must still ensure at least one non-empty user-facing handoff slot when provider rules require a user query.
- Compaction request itself is too large for the summarizer; the system retries after trimming the oldest tool-safe middle prefix a bounded number of times.
- Summarizer call exceeds 120 seconds; the attempt is treated as a transient failure and local fallback handoff is preferred.
- Sub-agent scoped working memory is compacted independently and must not flush into the main agent long-term memory.
- Images and oversized message bodies in the summarizer input are reduced to markers / head-tail excerpts so summarization remains feasible.
- Secrets may appear in middle turns; this feature relies on summarizer prompt instructions not to preserve raw credentials, and does not add a deterministic secret-scanning pass.

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: System MUST trigger full context compaction when estimated working-memory tokens exceed the configured threshold at request entry and, when enabled, before mid-run model calls.
- **FR-002**: System MUST leave Execution Ledger facts unchanged; compaction may rewrite only the working-memory projection used for subsequent model context.
- **FR-003**: System MUST NOT change microcompact behavior in this feature; microcompact remains out of scope and may stay disabled.
- **FR-004**: System MUST NOT add or depend on a pre-compaction tool-result pruning/clearing pass as part of this full-compaction alignment.
- **FR-005**: System MUST disable the default session-memory fast path that keeps an old summary plus a new tail while dropping middle turns without an updating merge; when a prior handoff exists and threshold is exceeded, the primary path MUST iteratively update the checkpoint with the new middle content.
- **FR-006**: System MUST generate full-compaction summaries as structured checkpoints with sections covering at least: Historical Task Snapshot, Goal, Constraints & Preferences, Completed Actions, Active State, Blocked, Key Decisions, Resolved Questions, Relevant Files, and Critical Context.
- **FR-007**: System MUST instruct the summarizer to write only the structured checkpoint body, preserve concrete details, avoid preserving raw secrets/credentials when possible, and (when user turns exist) write in the user's conversation language; this feature does not require a deterministic secret-scanning/redaction implementation.
- **FR-008**: System MUST support first-compaction summarization and iterative update summarization when a previous handoff exists.
- **FR-009**: System MUST serialize middle turns for summarization as labeled role/tool text with bounded per-message and aggregate size limits, replacing images with markers and excluding transient reasoning scratch content from the summarizer input.
- **FR-025**: System MUST treat a full-compaction summarizer call that exceeds 120 seconds as a transient failure and continue on the local-fallback path (unless the failure is separately classified as permanent access/quota).
- **FR-010**: System MUST select a protected head on first compaction and decay that extra head protection after a handoff already exists.
- **FR-011**: System MUST select the recent verbatim tail primarily by a token budget proportional to the compaction threshold (default about one-fifth of threshold), with a bounded message floor, soft overflow to avoid splitting oversized messages, and tool-pair alignment.
- **FR-012**: System MUST forcibly retain the latest actionable user turn and the latest user-visible assistant reply in the verbatim tail when present.
- **FR-013**: System MUST wrap reinjected handoffs with a reference-only prefix and an explicit end marker that directs the continuing agent to answer only the latest post-summary user message and to keep tools active for that active task.
- **FR-014**: System MUST ground the Historical Task Snapshot to the real latest unresolved/actionable user input when available, including reverse signals that cancel earlier in-flight work.
- **FR-015**: System MUST choose a handoff message role that remains valid against neighboring template-visible roles, or merge the handoff into a tail message with clear delimiters when no standalone role works.
- **FR-016**: System MUST recognize both new handoff markers and legacy continuation-summary prefixes so repeated compaction does not treat old summaries as ordinary user tasks.
- **FR-017**: System MUST, on transient summarization failure or while the full-LLM compaction circuit is open, prefer a deterministic local structured fallback handoff rather than immediately dropping oldest turns with no continuity record; drop-oldest remains last resort only if the assembled fallback result is still over threshold.
- **FR-018**: System MUST abort without mutation for permanent access/quota-class summarization failures: working memory stays unchanged, and the attempt MUST NOT insert a local fallback handoff or run drop-oldest.
- **FR-019**: System MAY drop oldest tool-safe prefixes only as last resort after handoff assembly still exceeds threshold, while preserving pairing integrity and a minimal remainder.
- **FR-020**: System MUST keep existing LTM pre-compact flush/hooks for main-agent scope; failures of those hooks MUST NOT block compaction.
- **FR-021**: System MUST continue persisting compacted results only into working-memory projection/audit channels already used by the product, without introducing a second primary ledger.
- **FR-026**: System MUST record the final compaction outcome strategy distinctly as one of: `full-llm`, `local-fallback`, `abort-unchanged`, or `drop-oldest` (plus existing size/error context where already available).
- **FR-022**: System MUST adapt handoff wording about persistent memory to this product's curated long-term / prompt memory semantics rather than external personal-file names.
- **FR-023**: System MUST keep sub-agent compaction scoped to the sub-agent memory space and MUST NOT flush sub-agent compacted content into the main agent long-term memory.
- **FR-024**: Configuration MUST expose the new full-compaction controls (ratio-based tail, head protection, serialization limits, session-memory fast-path default off) while preserving existing enablement switches for overall compaction, LLM compaction, microcompact, and mid-run compaction.

### Key Entities

- **Working Memory Projection**: Model-facing compacted conversation used across turns; rewritten by compaction; not the immutable execution history.
- **Compaction Handoff Summary**: Structured checkpoint replacing compacted middle turns; marked as reference-only background for the continuing agent.
- **Protected Head**: Early verbatim turns retained on first compaction and decayed afterward.
- **Recent Tail**: Verbatim recent turns retained after the handoff, sized by threshold-relative budget and forced anchors.
- **Historical Task Snapshot**: Grounded record of the latest unresolved user input inside the handoff.
- **Compaction Audit Record**: Optional record of strategy, before/after size, and outcome for operators; does not replace ledger facts.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: In over-threshold long sessions, after full compaction the model-facing history is reduced below the compaction threshold in at least 95% of successful LLM-or-fallback handoff cases that are not permanent-abort failures.
- **SC-002**: In repeated-compaction scenarios, newly generated middle turns between the prior handoff and the new tail are reflected in the updated checkpoint rather than silently discarded at least 100% of the time on the default primary path.
- **SC-003**: Whenever a latest actionable user turn exists, post-compaction working memory retains that turn verbatim in the recent tail or as the grounded Historical Task Snapshot source, with zero observed losses in acceptance tests.
- **SC-004**: Whenever a latest user-visible assistant reply exists, post-compaction working memory retains it in the recent tail in acceptance tests (no disappearance solely into opaque summary text).
- **SC-005**: After handoff reinjection, the continuing agent does not emit summarizer scaffolding as its own answer format in standard continuation checks, and answers the latest post-summary user request rather than spontaneously finishing stale summary tasks.
- **SC-006**: On forced summarizer outage or summarizer timeout beyond 120 seconds (non-permanent), the session still receives a structured local handoff and remains continuable without requiring the user to start a new conversation.
- **SC-007**: Execution history used for audit/replay remains complete for compacted sessions; compaction changes only the model-facing projection.
- **SC-008**: Existing under-threshold sessions and disabled-compaction configurations behave as before (no unnecessary handoff injection).
- **SC-009**: In acceptance/ops checks, each over-threshold compaction attempt can be attributed to exactly one recorded outcome among full-llm, local-fallback, abort-unchanged, and drop-oldest.

## Assumptions

- Full-compaction alignment targets Hermes-style full compaction behavior only; microcompact and pre-compaction tool-result clearing stay unchanged/out of scope.
- Session-memory fast-path reuse is turned off by default because it conflicts with iterative checkpoint updates; the code path may remain for explicit/debug use but is not the production primary strategy.
- Working-memory lists usually do not include the live system prompt; head protection therefore applies to early non-system working-memory turns.
- Persistent-memory wording in the handoff refers to this product's curated long-term / prompt memory, not external `MEMORY.md` / `USER.md` files.
- FOCUS-topic guided compaction and skill-prune marker reinjection are not required for this feature unless those markers already appear in working memory.
- Drop-oldest remains available as last resort after handoff assembly, preserving current operational safety.
- UI history replay continues to read Execution Ledger / projector replay paths and does not need to render working-memory handoff messages as ordinary chat bubbles for this feature to succeed.
- Existing LTM flush-before-compact behavior remains desirable and compatible with the aligned full-compaction flow.
- Secret handling for this feature is prompt-guided only; stronger deterministic redaction can be a later hardening item if needed.
)
