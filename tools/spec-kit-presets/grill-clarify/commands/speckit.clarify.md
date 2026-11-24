---
description: "Grill the user through the current feature spec's decision tree until nothing is left unsettled, then encode every settled decision back into the spec in a single pass."
---

## User Input

```text
$ARGUMENTS
```

You **MUST** consider the user input before proceeding (if not empty).

## Pre-Execution Checks

**Check for extension hooks (before clarification)**:
- Check if `.specify/extensions.yml` exists in the project root.
- If it exists, read it and look for entries under the `hooks.before_clarify` key
- If the YAML cannot be parsed or is invalid, do not skip silently: tell the user that `.specify/extensions.yml` could not be read (include the parser error) and that no hooks were checked, including any mandatory (`optional: false`) hooks registered there, then continue normally
- Filter out hooks where `enabled` is explicitly `false`. Treat hooks without an `enabled` field as enabled by default.
- For each remaining hook, do **not** attempt to interpret or evaluate hook `condition` expressions:
  - If the hook has no `condition` field, or it is null/empty, treat the hook as executable
  - If the hook defines a non-empty `condition`, skip the hook and leave condition evaluation to the HookExecutor implementation
- When constructing command invocations from hook command names, replace dots (`.`) with hyphens (`-`). For example, `speckit.git.commit` → `$speckit-git-commit`.
- For each executable hook, output the following based on its `optional` flag:
  - **Optional hook** (`optional: true`):
    ```
    ## Extension Hooks

    **Optional Pre-Hook**: {extension}
    Command: `/{command}`
    Description: {description}

    Prompt: {prompt}
    To execute: `/{command}`
    ```
  - **Mandatory hook** (`optional: false`):
    ```
    ## Extension Hooks

    **Automatic Pre-Hook**: {extension}
    Executing: `/{command}`
    EXECUTE_COMMAND: {command}

    Wait for the result of the hook command before proceeding to the Outline.
    ```
    After emitting the block above you MUST actually invoke the hook and wait for it to finish before continuing. Run it the same way you would run the command yourself in this agent/session (the invocation may differ from the literal `{command}` id shown above, e.g. a skills-mode agent runs it as `/skill:speckit-...` or `$speckit-...`). Emitting the block alone does not run the hook.
- If no hooks are registered or `.specify/extensions.yml` does not exist, skip silently

## Outline

Goal: grill the user about the active feature specification until nothing is
left silently assumed, then record every settled decision directly in the spec
file — in one pass, after the user confirms the shared understanding.

This clarification workflow runs (and completes) BEFORE `$speckit-plan`. If the
user explicitly skips it (e.g. exploratory spike), warn that downstream rework
risk increases.

Execution steps:

1. Run `.specify/scripts/powershell/check-prerequisites.ps1 -Json -PathsOnly` from repo root **once** (combined `--json --paths-only` mode / `-Json -PathsOnly`). Parse minimal JSON payload fields:
   - `FEATURE_DIR`
   - `FEATURE_SPEC`
   - (Optionally capture `IMPL_PLAN`, `TASKS` for future chained flows.)
   - If JSON parsing fails, abort and instruct user to re-run `$speckit-specify` or verify feature branch environment.
   - For single quotes in args like "I'm Groot", use escape syntax: e.g 'I'\''m Groot' (or double-quote if possible: "I'm Groot").

2. **IF EXISTS**: Load `.specify/memory/constitution.md` for project principles and governance constraints.

3. Load the current spec file. It is the **root** of the design tree: every
   node is one decision this feature must settle.

4. **Read the external grilling skill and run the interview with it.** Open
   `C:\Users\WWZ\.codex\skills\grilling\SKILL.md` and follow that procedure as
   the authoritative driver for the interview:
   - Map the decisions as a design tree and work it in rounds.
   - Ask only the current frontier, numbering questions continuously, each
     with a recommended answer, then stop and wait for the user.
   - Finding facts is your job, never the user's.
   - The interview is done when the frontier is empty and the user confirms a
     shared understanding.

   Do not approximate or reconstruct those rules from memory. If the file is
   missing or unreadable, stop and report its path; do not silently fall back
   to any copy of the procedure.

5. **Bind the tree to this spec.** Seed it from the spec's goals and success
   criteria, scope and roles, domain and data, interaction and UX,
   non-functional constraints, integrations, edge cases, constraints and
   tradeoffs, terminology, and completion signals. Mark each node Settled (the
   spec or constitution already answers it), Conflicted (two statements
   contradict), or Open (missing or only a vague adjective). Do not ask what
   the spec, the constitution, `IMPL_PLAN`, or the repository already answers.
   Do not output the raw tree; it is working memory. Ask in the language the
   user is currently using. Early termination ("stop", "done", "够了",
   "先这样") ends the interview; carry the remaining Open nodes forward as
   Deferred.

6. **Confirmation gate.** When the frontier is empty (or the user ended early),
   output a shared-understanding summary before touching any file:
   - One line per settled decision: the decision, and which spec section it
     will update.
   - One line per Deferred item: what is still open and the risk of leaving it
     open.
   - Then ask exactly one closing question: whether this summary is confirmed,
     and state that you will edit the spec in one pass after confirmation.

   **Do not write to disk until the user explicitly confirms.** If the user
   corrects the summary, apply the correction and re-present the summary.

7. **Single batched write-back.** Only after confirmation:
   - Ensure a `## Clarifications` section exists (create it just after the
     highest-level contextual/overview section per the spec template if
     missing). Under it, create `### Session YYYY-MM-DD` for today.
   - Append one bullet per settled decision:
     `- Q: <question> → A: <final answer>`.
     Exactly one bullet per decision, no duplicates, no narrative.
   - Apply each decision to the most appropriate section(s):
     - Functional ambiguity → update or add a bullet in Functional Requirements.
     - User interaction / actor distinction → update User Stories or Actors
       (if present) with the clarified role, constraint, or scenario.
     - Data shape / entities → update Data Model (fields, types, relationships)
       preserving ordering; note added constraints succinctly.
     - Non-functional constraint → add or modify a measurable criterion in
       Success Criteria / Measurable Outcomes (replace vague adjectives with a
       metric or explicit target).
     - Edge case / negative flow → add a bullet under Edge Cases / Error
       Handling (create the subsection if the template provides a placeholder).
     - Terminology conflict → normalize the term across the whole spec; keep
       the original only once as `(formerly referred to as "X")`.
     - Constraint / rejected alternative → record it under the constraints or
       decisions section, including why it was rejected.
   - If a clarification invalidates an earlier statement, replace that statement
     instead of leaving both. No obsolete contradictory text may remain.
   - Preserve formatting: do not reorder unrelated sections, keep heading
     hierarchy intact, and keep every inserted clarification minimal and
     testable (no narrative drift).
   - Write the updated spec back to `FEATURE_SPEC` in one atomic save. Do not
     write incrementally while the interview is running.

8. Validation (after the single write):
    - `## Clarifications` contains exactly one bullet per settled decision.
    - Updated sections contain no lingering vague placeholder that the answer
      was meant to resolve.
    - No contradictory earlier statement remains.
    - Markdown structure is valid; the only new headings are
      `## Clarifications` and `### Session YYYY-MM-DD`.
    - The same canonical term is used across every updated section.

9. **Re-validate Spec Quality Checklist** (if it exists):
    - Check if `FEATURE_DIR/checklists/requirements.md` exists.
    - If it does NOT exist, skip this step silently.
    - If it exists:
      1. Read the checklist file.
      2. Identify all GitHub task-list checkbox lines — lines matching
         `- [ ]`, `- [x]`, or `- [X]` (case-insensitive, tolerant of leading
         whitespace for nested items) outside of code fences. Ignore all other
         content (headings, notes, non-checkbox bullets, metadata).
      3. For each checkbox line, record its current marker state (checked or
         unchecked) and item text into a before-snapshot list.
      4. Re-evaluate each checkbox item against the **updated** spec.
      5. Update only the items whose checked/unchecked state actually changes.
      6. Save the checklist file. **Only toggle the `[ ]`/`[x]` marker portion
         of checkbox lines whose state changed.** All other content must remain
         unchanged to avoid noisy diffs.
      7. Compute **Newly passing**, **Regressions**, and **Still unchecked**
         for the Completion Report.
      8. Record before/after pass counts as checked/total
         (e.g. "12/16 → 15/16 items passing").

Behavior rules:

- If the spec file is missing, instruct the user to run `$speckit-specify` first
  (do not create a new spec here).
- If the tree has no Open or Conflicted nodes, respond:
  "No critical ambiguities detected worth formal clarification." and suggest
  proceeding to `$speckit-plan`. Do not invent questions to fill a quota.
- There is no question quota. Stop when the frontier is empty, or when the user
  ends the interview.
- Never write to the spec before the confirmation gate in step 6.
- Respect early termination signals ("stop", "done", "proceed", "先这样").
- If Deferred items remain, flag them explicitly with their risk instead of
  silently ignoring them.

Context for prioritization: $ARGUMENTS

## Mandatory Post-Execution Hooks

**You MUST complete this section before reporting completion to the user.**

Check if `.specify/extensions.yml` exists in the project root.
- If it does not exist, or no hooks are registered under `hooks.after_clarify`, skip to the Completion Report.
- If it exists, read it and look for entries under the `hooks.after_clarify` key.
- If the YAML cannot be parsed or is invalid, do not skip silently: tell the user that `.specify/extensions.yml` could not be read (include the parser error) and that no hooks were checked, including any mandatory (`optional: false`) hooks registered there, then continue to the Completion Report.
- Filter out hooks where `enabled` is explicitly `false`. Treat hooks without an `enabled` field as enabled by default.
- For each remaining hook, do **not** attempt to interpret or evaluate hook `condition` expressions:
  - If the hook has no `condition` field, or it is null/empty, treat the hook as executable
  - If the hook defines a non-empty `condition`, skip the hook and leave condition evaluation to the HookExecutor implementation
- When constructing command invocations from hook command names, replace dots (`.`) with hyphens (`-`). For example, `speckit.git.commit` → `$speckit-git-commit`.
- For each executable hook, output the following based on its `optional` flag:
  - **Mandatory hook** (`optional: false`) — **You MUST emit `EXECUTE_COMMAND:` for each mandatory hook**:
    ```
    ## Extension Hooks

    **Automatic Hook**: {extension}
    Executing: `/{command}`
    EXECUTE_COMMAND: {command}
    ```
    After emitting the block above you MUST actually invoke the hook and wait for it to finish before continuing. Run it the same way you would run the command yourself in this agent/session (the invocation may differ from the literal `{command}` id shown above, e.g. a skills-mode agent runs it as `/skill:speckit-...` or `$speckit-...`). Emitting the block alone does not run the hook.
  - **Optional hook** (`optional: true`):
    ```
    ## Extension Hooks

    **Optional Hook**: {extension}
    Command: `/{command}`
    Description: {description}

    Prompt: {prompt}
    To execute: `/{command}`
    ```

## Completion Report

Report completion (after the confirmation gate and the single write-back):
- Rounds asked, and total questions asked & answered.
- Path to the updated spec.
- Sections touched (list names).
- Design-tree status: Settled / Deferred (list each Deferred item and its risk).
- Spec quality checklist status (if `FEATURE_DIR/checklists/requirements.md` was re-validated): show before/after pass counts and any state changes, both newly checked and regressions.
- Suggested next command (`$speckit-plan`, or run `$speckit-clarify` again later for Deferred items).

## Done When

- [ ] External grilling skill read from `C:\Users\WWZ\.codex\skills\grilling\SKILL.md` and followed
- [ ] Design tree built from the spec, with every node marked Settled / Conflicted / Open
- [ ] Every round asked the current frontier only, with a recommended answer per question
- [ ] User explicitly confirmed the shared-understanding summary
- [ ] Spec written in one pass with Clarifications bullets and section updates
- [ ] No contradictory statement remains; no question quota assumed
- [ ] Spec quality checklist re-validated against updated spec (if present)
- [ ] Extension hooks dispatched or skipped according to the rules above
- [ ] Completion reported with rounds, questions, sections touched, tree status, and checklist status
