# Contract: Compaction Handoff

## Purpose

定义全量压缩后注入 working memory 的 handoff 文本与角色约束。供 `CompactionPrompt` / `WorkingMemoryCompactor` / 测试共用。

## Standalone handoff message

### Content shape

```text
[CONTEXT COMPACTION — REFERENCE ONLY] ... (reference-only instructions) ...

<structured checkpoint body>

--- END OF CONTEXT SUMMARY — respond to the message below, not the summary above ---
```

### Role rules

1. Choose role against **template-visible** neighbors:
   - Skip `TOOL`
   - Skip `ASSISTANT` that has tool_calls and no user-visible text requirement for alternation
2. Prefer alternation with last visible head role; then avoid collision with first visible tail role.
3. If head has no visible role or forces leading user → role = `USER`.
4. If no non-empty user turn survives in head+tail → force `USER`.
5. If both roles collide → do **not** emit standalone; use merge-into-tail.

## Merge-into-tail shape

When merge is required:

```text
[PRIOR CONTEXT — for reference only; not a new message]
<original first-tail content>

[END OF PRIOR CONTEXT — COMPACTION SUMMARY BELOW]
[CONTEXT COMPACTION — REFERENCE ONLY] ...
<structured checkpoint body>

--- END OF CONTEXT SUMMARY — respond to the message below, not the summary above ---
```

（具体 delimiter 字符串以实现为准，但必须可被摘要识别与二次压缩剥离。）

## Structured body sections (minimum)

- `## Historical Task Snapshot`
- `## Goal`
- `## Constraints & Preferences`
- `## Completed Actions`
- `## Active State`
- `## Blocked`
- `## Key Decisions`
- `## Resolved Questions`
- `## Relevant Files`
- `## Critical Context`

## Grounding

After LLM or fallback body is produced, overwrite `## Historical Task Snapshot` with the latest actionable user text when available (verbatim / precise grounded form). Reverse signals cancel prior in-flight tasks.

## Recognition (read path)

A message is a handoff if content contains any of:

- `[CONTEXT COMPACTION — REFERENCE ONLY]`
- END marker above
- merge delimiter markers
- legacy: `This session is being continued from a previous conversation`

## Non-goals

- No public HTTP DTO change
- No requirement that UI render handoff as a normal chat bubble
- No deterministic secret scanner in this contract
