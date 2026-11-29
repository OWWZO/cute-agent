# 011 — Shorten ActionView / ChatRag panel enters

- **Status**: TODO
- **Commit**: 89e7b2c
- **Severity**: MEDIUM
- **Category**: Easing & duration
- **Estimated scope**: 2 files

## Problem

Occasional panels still open slower than the 300ms UI budget and use weaker/mismatched curves:

```tsx
/* ui/src/components/ActionView/ActionView.tsx:342-352 — current */
<motion.div
  ...
  initial={{ opacity: 0 }}
  animate={{ opacity: 1 }}
  transition={{
    duration: 0.35,
    ease: [0.25, 0.46, 0.45, 0.94],
  }}
```

```tsx
/* ui/src/components/ChatRagPanel/index.tsx:231-234 — current */
<motion.div
  initial={{ opacity: 0, y: 12 }}
  animate={{ opacity: 1, y: 0 }}
  transition={{ duration: 0.4, ease: [0.16, 1, 0.3, 1] }}
```

Dropdown in same file is already fine at 150ms — leave it unless reducing motion.

## Target

```tsx
/* ActionView shell */
transition={{ duration: 0.22, ease: [0.23, 1, 0.32, 1] }}
// keep opacity-only enter (good for centered/side panel shell)
```

```tsx
/* ChatRag query card */
initial={{ opacity: 0, y: 8 }}
animate={{ opacity: 1, y: 0 }}
transition={{ duration: 0.25, ease: [0.23, 1, 0.32, 1] }}
```

```tsx
/* ChatRag result/error swaps — align if missing transition */
transition={{ duration: 0.2, ease: [0.23, 1, 0.32, 1] }}
```

Exact values:
- Panel shell fade: **220ms**, ease-out `[0.23, 1, 0.32, 1]`
- Card enter: **250ms**, y **8px** (not 12), same ease
- Dropdown: keep **≤150ms** (already OK)
- Reduced motion: duration 0.12, opacity-only (plan 004)

## Repo conventions to follow

- ActionView: `ui/src/components/ActionView/ActionView.tsx`
- RAG: `ui/src/components/ChatRagPanel/index.tsx`
- Prefer importing `EASE_OUT` from `ui/src/lib/motion.ts` if plan 002 added it.

## Steps

1. Update ActionView transition to 0.22 / ease-out array above.
2. Update ChatRag card enter to 0.25 / y:8 / ease-out; ensure error branch has the same transition prop as result.
3. Optionally align empty-hint `transition={{ delay: 0.3 }}` to `delay: 0.05` so empty state is not sluggish.
4. Apply reduce gate if helper exists.

## Boundaries

- Do NOT redesign RAG layout.
- Do NOT change ActionView tab logic or file pills.
- Do NOT touch FilePreview (plan 008).

## Verification

- **Mechanical**: no `duration: 0.35` / `0.4` on these two enters.
- **Feel check**: open action panel — fade completes ~220ms; open RAG card — small rise, done by 250ms.
- **Done when**: both enters ≤250ms with strong ease-out.
