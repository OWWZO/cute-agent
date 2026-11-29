# 006 — Animate ChatView split width without `transition-all`

- **Status**: TODO
- **Commit**: 89e7b2c
- **Severity**: HIGH
- **Category**: Performance · Easing (on-screen move)
- **Estimated scope**: 1 file (`ChatView/index.tsx`), ~2 class strings

## Problem

The chat / action-panel split animates **width** under `transition-all`, which also catches unrelated properties and forces broad style recalc:

```tsx
/* ui/src/components/ChatView/index.tsx:498-508 — current */
<div
  className={classNames(
    "flex min-h-0 flex-col overflow-hidden rounded-[24px] bg-white",
    isDragging ? "transition-none" : "transition-all duration-300",
    isLeftCollapsed && !isFocusMode && "w-14 min-w-14",
    (!isLeftCollapsed || isFocusMode) && "shrink-0"
  )}
  style={{
    ...((!isLeftCollapsed || isFocusMode)
      ? {
        width: `${isFocusMode ? leftPanelWidth : leftPanelWidth}%`,
        ...
```

There is a second similar class around line ~657 (right panel / symmetric branch) — fix both.

Width animation is layout-costly but acceptable for occasional panel resize if **scoped** and timed as a move (ease-in-out), not as `all`.

## Target

```tsx
// target className branch
isDragging
  ? "transition-none"
  : "transition-[width,min-width,max-width,opacity] duration-[280ms] ease-[cubic-bezier(0.77,0,0.175,1)]"
```

Exact values:
- Properties: **only** `width`, `min-width`, `max-width`, and `opacity` if opacity is also toggled on the same node
- Duration: **280ms** (under 300ms UI budget; panel band allows up to ~300–500 for larger chrome)
- Easing: **ease-in-out** for on-screen movement → `cubic-bezier(0.77, 0, 0.175, 1)` (AUDIT `--ease-in-out`)
- Keep `transition-none` while `isDragging` is true

If plan 002 tokens exist and you can use arbitrary properties:

```tsx
"transition-[width,min-width,max-width] duration-[280ms] [transition-timing-function:var(--ease-in-out)]"
```

## Repo conventions to follow

- Chat split lives in `ui/src/components/ChatView/index.tsx`.
- Drag already disables transition — preserve that.
- Exemplar scoped multi-prop transition: `ui/src/components/Tabs/index.tsx` — `transition-[width,transform] duration-200 ease-out`.

## Steps

1. Grep `transition-all` inside `ChatView/index.tsx`.
2. Replace each panel resize `transition-all duration-300` with the scoped transition string in Target.
3. Confirm drag path still uses `transition-none`.
4. Do not change width calculation logic, focus mode math, or collapse breakpoints.

## Boundaries

- Do NOT convert width to transform-only in this plan (larger refactor).
- Do NOT touch ActionView internal content transitions (plan 008/011).
- Do NOT change sidebar immersive width in `Home/index.tsx` unless the same anti-pattern is copy-pasted and trivial — prefer a one-line note if left for a follow-up.

## Verification

- **Mechanical**: `rg "transition-all" ui/src/components/ChatView/index.tsx` → no matches (or only unrelated).
- **Feel check**:
  - Toggle collapse / resize split: panel width eases over ~280ms without animating border-radius or background oddly.
  - Drag divider: motion is immediate (no laggy catch-up from transitions).
  - 10% speed: only width-related props animate.
- **Done when**: no `transition-all` on split panels; duration ~280ms ease-in-out; drag still instant.
