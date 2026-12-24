# Contract: Compaction Outcome Strategies

## Purpose

统一 `applyIfNeeded` 最终策略命名，供审计表 `strategy` 字段、日志与测试断言使用。

## Strategy enum (full-compact path)

| Strategy | When | Working memory mutation |
|----------|------|-------------------------|
| `full-llm` | Summarizer succeeded and assembled handoff+tail (optionally after PTL retries) | Yes — persist compacted projection |
| `local-fallback` | Transient summarizer failure, empty summary, timeout (>120s), or LLM circuit open; deterministic local checkpoint assembled | Yes — persist compacted projection |
| `abort-unchanged` | Permanent access/quota-class summarizer failure | **No** — leave projection unchanged; still emit observability |
| `drop-oldest` | After handoff path unavailable or assembled result still ≥ threshold; tool-safe oldest deletion | Yes — persist reduced projection |

> Note: existing `micro-only` / legacy `session-memory` may still appear if those paths are explicitly enabled; they are not the default full-compact primary path for this feature.

## Failure classification

| Class | Examples | Outcome |
|-------|----------|---------|
| Permanent | Auth invalid, insufficient quota/billing hard fail | `abort-unchanged` |
| Transient | Timeout >120s, network blip, empty model output, generic 5xx | Prefer `local-fallback` |
| Circuit open | Consecutive full-llm failures ≥ configured max | Skip LLM → `local-fallback` |

## Ordering inside one attempt

```text
1. Classify summarizer result / circuit state
2. If permanent → abort-unchanged (stop)
3. Else if need handoff → LLM or local-fallback assemble
4. If assembled tokens still ≥ threshold → drop-oldest
5. Record final strategy (the last effective outcome for the attempt)
```

If both fallback and subsequent drop-oldest run, the **final** recorded strategy SHOULD be `drop-oldest` while error/context MAY note that fallback was attempted; tests must lock the chosen rule so dashboards stay consistent.

## Audit requirements

- Every over-threshold attempt that enters full-compact decisioning MUST be attributable to exactly one of the four strategies above as its final outcome.
- `abort-unchanged` MUST remain observable even without projection rewrite.

## Non-goals

- Changing ledger run/tool rows
- Requiring UI to display strategy codes
