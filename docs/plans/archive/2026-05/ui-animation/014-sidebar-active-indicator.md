# 014 — Sliding active indicator for conversation sidebar

- **Status**: TODO
- **Commit**: 89e7b2c
- **Severity**: LOW (missed opportunity)
- **Category**: Missed opportunity · Cohesion
- **Estimated scope**: `ConversationSidebar.tsx` (+ maybe `RecentSessionList.tsx`)

## Problem

Session selection is color-only (`transition-colors`). Jumping between sessions has no spatial continuity.

Rows around `ConversationSidebar.tsx:335+` use:

```tsx
"group flex h-9 w-full items-center gap-2.5 rounded-[10px] px-2.5 text-left transition-colors"
// active = background/text token change only
```

## Target

Add a single absolute pill that moves with `transform` + optional width, matching the existing Tabs pattern.

Exemplar to copy:

```tsx
/* ui/src/components/Tabs/index.tsx:68 — current exemplar */
className="absolute h-8 rounded-lg bg-[var(--chat-surface)] shadow-[var(--shadow-xs)] transition-[width,transform] duration-200 ease-out will-change-transform"
// position set via slideRef style width + translateX
```

For sidebar:

```tsx
// Inside the scrollable session list container (position: relative)
<div
  aria-hidden
  className="pointer-events-none absolute left-1 right-1 h-9 rounded-[10px] bg-[var(--chat-interactive-hover)] transition-transform duration-200 ease-[cubic-bezier(0.23,1,0.32,1)] will-change-transform"
  style={{ transform: `translateY(${activeTop}px)` }}
/>
// activeTop measured from active row offsetTop relative to list
```

Exact values:
- Duration **200ms**
- Ease-out `cubic-bezier(0.23, 1, 0.32, 1)`
- Animate **transform only** (not top)
- Reduced motion: snap without transition (`transition-none` when reduce)

If measurement is too heavy for this pass, minimum viable: animate background with a shared `layoutId` from motion:

```tsx
{isActive && (
  <motion.div
    layoutId="sidebar-active"
    className="absolute inset-0 rounded-[10px] bg-[var(--chat-interactive-hover)]"
    transition={{ duration: 0.2, ease: [0.23, 1, 0.32, 1] }}
  />
)}
```

`layoutId` is acceptable here (low frequency vs chat stream). Prefer transform indicator if easy.

## Repo conventions to follow

- Tabs sliding pill is the gold exemplar (`Tabs/index.tsx`).
- Sidebar colors use `--chat-*` tokens.

## Steps

1. Choose transform pill **or** `layoutId` approach; implement one.
2. Ensure only one active indicator in the list.
3. Gate transition with reduced motion.
4. If `RecentSessionList` is a separate welcome list, either share a tiny subcomponent or skip if out of main sidebar path — document choice.

## Boundaries

- Do NOT change session API or ordering.
- Do NOT animate every row enter on load.
- Do NOT use `transition: all`.

## Verification

- **Feel check**: click session A → B: indicator slides within 200ms; text/selection updates correctly.
- **Done when**: active change has transform/layout continuity ≤200ms ease-out.
