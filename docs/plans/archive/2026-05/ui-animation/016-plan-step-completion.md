# 016 — Micro-motion on plan step completion

- **Status**: TODO
- **Commit**: 89e7b2c
- **Severity**: LOW (missed opportunity)
- **Category**: Missed opportunity · Cohesion
- **Estimated scope**: `PlanView.tsx` (+ tiny CSS optional)

## Problem

Progress bar already springs, but step status changes (pending → running → done) teleport:

```tsx
/* ui/src/components/PlanView/PlanView.tsx:109-117 — progress has motion */
<motion.div
  animate={{ width: `${pct}%` }}
  transition={{ type: "spring", stiffness: 380, damping: 32 }}
/>
```

Step rows (~123-165) use one-shot enter; status icon / active ring swaps without settle feedback. Mid-run completions are medium frequency and deserve a short “check lands” moment (rare delight budget is OK here, but keep crisp).

## Target

1. **Status icon settle** when a step becomes completed:

```tsx
// When status flips to done / success
<motion.span
  key={`${stepId}-done`}
  initial={{ opacity: 0, scale: 0.96 }}
  animate={{ opacity: 1, scale: 1 }}
  transition={{ duration: 0.18, ease: [0.23, 1, 0.32, 1] }}
>
  {/* existing check icon */}
</motion.span>
```

2. **Progress bar**: keep spring but avoid layout thrash if easy — optional follow-up is `scaleX` from `transform-origin: left` instead of `width`. Not required if spring width already ships; only change if you touch this node:

```tsx
// optional better perf
style={{ transformOrigin: "left center" }}
animate={{ transform: `scaleX(${pct / 100})` }}
// element width 100% of track; scaleX 0→1
transition={{ type: "spring", duration: 0.5, bounce: 0.15 }}
// AUDIT spring: { type: "spring", duration: 0.5, bounce: 0.2 } — use bounce 0.15 for crisp dashboard
```

3. **Active step ring**: if a ring/border denotes current step, crossfade border-color **150ms ease** (no bounce).

Exact values:
- Icon settle: **180ms**, scale **0.96→1**, ease-out `[0.23, 1, 0.32, 1]`
- Never `scale(0)`
- Spring bounce ≤ **0.2**
- Reduced motion: opacity only, no scale; progress may jump

## Repo conventions to follow

- Plan UI: `ui/src/components/PlanView/PlanView.tsx`.
- Status colors already use `--status-*` tokens in `global.css`.
- Personality: crisp — no confetti.

## Steps

1. Identify the status icon render branch for completed steps.
2. Wrap icon (or check glyph) with the settle motion when status is done.
3. Optionally convert progress width → scaleX with origin left.
4. Gate with `useReducedMotion`.

## Boundaries

- Do NOT change plan data model or SSE plan events.
- Do NOT add Lottie celebrations.
- Do NOT animate every pending row continuously.

## Verification

- **Feel check**: run a multi-step agent — as each step completes, check icon settles in ~180ms; progress advances smoothly; no bounce carnival.
- **Done when**: completion has ≤180ms scale(0.96) settle; reduced motion opacity-only.
