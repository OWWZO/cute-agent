# Contract: Compaction Windowing

## Purpose

定义 full compact 切窗输入/输出约定，供 `WorkingMemoryCompactor` 与 `SessionContextCompactionServiceImpl.fullCompact` 使用。

## Inputs

| Input | Meaning |
|-------|---------|
| `messages` | Current working-memory message list (usually no live system prompt) |
| `budget.threshold()` | Token pressure threshold |
| `budget.summaryTargetRatio` | Default `0.20` |
| `budget.protectFirstN` | Default `3` |
| `budget.protectLastN` | Default `8` (hard cap for floor calc) |

## Outputs

| Output | Meaning |
|--------|---------|
| `head` | `messages[0:headEnd)` verbatim |
| `middle` | `messages[headEnd:tailStart)` to summarize |
| `tail` | `messages[tailStart:)` verbatim |
| `previousSummary` | Unwrapped prior handoff body if present |

## Algorithm constraints

1. **Head**
   - If first compaction (no prior handoff in list): protect first `protectFirstN` non-system messages.
   - If prior handoff exists: extra head protection decays to 0 (do not fossilize early turns).
2. **Tail budget**
   - Primary: walk backward until ~`threshold * summaryTargetRatio` tokens.
   - Soft ceiling: `1.5 *` budget to avoid splitting one oversized message.
   - Message floor: bounded by `protectLastN` (≤8) and leave compressible middle when possible.
3. **Anchors (monotonic: tail can only grow)**
   - Ensure latest actionable user turn (non-handoff, non-empty) is in tail.
   - Ensure latest user-visible assistant reply (non-empty text, non-handoff) is in tail.
4. **Tool safety**
   - Never split `assistant(tool_calls)` from following matching `tool` results at headEnd/tailStart.
5. **Empty middle**
   - If `headEnd >= tailStart`, full compact is a no-op for summarization.

## Summarizer serialization (middle only)

- Labels: `[USER]:`, `[ASSISTANT]:`, `[TOOL RESULT <id>]:`
- Per message: max 6000 chars with head 4000 + tail 1500
- Tool args truncated
- Aggregate cap 160000 chars (keep ends, mark omitted middle)
- Images → `[image]`
- Exclude `reasoningContent`

## Iterative update

If `previousSummary` present:

- Prompt mode = update previous summary with `NEW TURNS TO INCORPORATE`
- Do not keep the old handoff message verbatim in head/tail assembly; fold into previousSummary

## Non-goals

- Microcompact keep-recent-tool-results policy
- Pre-compaction tool-result prune/clear
- Changing Execution Ledger rows
