# 010 — Interruptible sidebar search expand without height:auto thrash

- **Status**: TODO
- **Commit**: 89e7b2c
- **Severity**: MEDIUM
- **Category**: Performance · Interruptibility
- **Estimated scope**: 1 file (`ConversationSidebar.tsx`)

## Problem

Sidebar search open/close animates Motion `height: "auto"`, which forces layout measurement and is awkward to interrupt:

```tsx
/* ui/src/pages/Home/ConversationSidebar.tsx:203-220 — current */
<AnimatePresence>
  {searchOpen && (
    <motion.div
      initial={{ height: 0, opacity: 0 }}
      animate={{ height: "auto", opacity: 1 }}
      exit={{ height: 0, opacity: 0 }}
      transition={{ duration: 0.2, ease: [0.16, 1, 0.3, 1] }}
```

## Target

Prefer CSS grid 0fr→1fr (interruptible, no JS height measure) **or** opacity + clip without auto height.

### Preferred implementation (CSS grid)

```tsx
// Wrapper always mounted; toggle data-state or class
<div
  className={cn(
    "grid transition-[grid-template-rows,opacity] duration-200 ease-[cubic-bezier(0.23,1,0.32,1)]",
    searchOpen ? "grid-rows-[1fr] opacity-100" : "grid-rows-[0fr] opacity-0"
  )}
>
  <div className="overflow-hidden min-h-0">
    {/* existing search field markup */}
  </div>
</div>
```

If you keep Motion:

```tsx
// Only opacity + optional y; do not animate height auto
<AnimatePresence initial={false}>
  {searchOpen && (
    <motion.div
      initial={{ opacity: 0, y: -4 }}
      animate={{ opacity: 1, y: 0 }}
      exit={{ opacity: 0, y: -4 }}
      transition={{ duration: 0.18, ease: [0.23, 1, 0.32, 1] }}
    >
```

Exact values:
- Duration **180–200ms**
- Ease-out `cubic-bezier(0.23, 1, 0.32, 1)`
- No `height: "auto"` animation
- Reduced motion: instant open (plan 004 helper)

## Repo conventions to follow

- File: `ui/src/pages/Home/ConversationSidebar.tsx`
- Already uses `motion` + `AnimatePresence`.
- Exemplar short ease-out: dropdown 100–150ms in `ui/src/components/ui/dropdown-menu.tsx`.

## Steps

1. Replace height-auto motion block with grid rows technique **or** opacity-only motion per Target.
2. Ensure search field remains focusable when open and not interactive when fully collapsed (`pointer-events-none` when closed if always mounted).
3. Gate with `useReducedMotion` if plan 004 helper exists.

## Boundaries

- Do NOT restyle the whole sidebar.
- Do NOT change session list data fetching.
- Do NOT animate session row hover (keep color-only).

## Verification

- **Mechanical**: no `height: "auto"` in ConversationSidebar motion props.
- **Feel check**: spam search icon — panel opens/closes smoothly without jump; focus moves into input when open.
- **Done when**: expand ≤200ms; no height:auto animation.
