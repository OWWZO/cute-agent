# 008 — Calm FilePreview task swap and empty-state pulse

- **Status**: TODO
- **Commit**: 89e7b2c
- **Severity**: MEDIUM
- **Category**: Purpose & frequency · Performance · Interruptibility
- **Estimated scope**: 1 file (`FilePreview.tsx`)

## Problem

During agent runs, FilePreview remounts content on every task key with overlapping enter/exit (`mode="sync"`) and a permanent scale pulse on empty state:

```tsx
/* ui/src/components/ActionView/FilePreview.tsx:23-33 — current */
<motion.div
  className="mb-3 flex h-12 w-12 items-center justify-center rounded-full bg-[#f5f5f7]"
  animate={{
    scale: [1, 1.05, 1],
    opacity: [0.8, 1, 0.8],
  }}
  transition={{
    duration: 2,
    repeat: Infinity,
    ease: "easeInOut",
  }}
```

```tsx
/* FilePreview.tsx:122-137 — current */
<AnimatePresence mode="sync" initial={false}>
  <motion.div
    key={taskRenderKey}
    initial={{ opacity: 0, y: 8 }}
    animate={{ opacity: 1, y: 0 }}
    exit={{ opacity: 0, y: -6 }}
    transition={{ duration: 0.2 }}
```

Footer nav enter lacks explicit duration; page badge uses scale 0.9 (acceptable) but should share ease-out.

## Target

```tsx
/* empty state — opacity only, or static when reduced motion */
const reduce = useReducedMotion();

<motion.div
  className="..."
  animate={
    reduce
      ? { opacity: 1 }
      : { opacity: [0.75, 1, 0.75] }
  }
  transition={
    reduce
      ? { duration: 0 }
      : { duration: 2, repeat: Infinity, ease: "easeInOut" }
  }
/>
/* no scale keyframes */
```

```tsx
/* task content swap */
<AnimatePresence mode="wait" initial={false}>
  <motion.div
    key={taskRenderKey}
    initial={reduce ? { opacity: 0 } : { opacity: 0, y: 6 }}
    animate={{ opacity: 1, y: reduce ? 0 : 0 }}
    exit={reduce ? { opacity: 0 } : { opacity: 0, y: -4 }}
    transition={{ duration: 0.18, ease: [0.23, 1, 0.32, 1] }}
  >
```

```tsx
/* footer / badge — explicit timing */
transition={{ duration: 0.18, ease: [0.23, 1, 0.32, 1] }}
// badge may keep scale 0.96 → 1 (not 0)
initial={{ opacity: 0, scale: 0.96 }}
```

Exact values:
- Task swap: **180ms**, ease-out `cubic-bezier(0.23, 1, 0.32, 1)`, small y (6px)
- `mode="wait"` to avoid double-paint under stream updates (if wait feels laggy on very fast keys, `mode="popLayout"` with opacity-only is acceptable — prefer no overlapping y motion)
- Empty pulse: **opacity only**, never scale
- Reduced motion: static empty icon; opacity-only swaps

## Repo conventions to follow

- File: `ui/src/components/ActionView/FilePreview.tsx` already imports `motion`, `AnimatePresence`.
- Import `useReducedMotion` from `motion/react` (same package).

## Steps

1. Import `useReducedMotion` (or shared `useMotionConfig` from plan 004).
2. Remove scale from empty-state infinite animation; opacity-only; disable loop when reduce.
3. Change `AnimatePresence mode="sync"` → `mode="wait"` (or opacity-only with sync if product requires simultaneous — default to wait).
4. Set duration 0.18 + ease `[0.23,1,0.32,1]` on task, footer, and badge motion.
5. Badge initial scale `0.96` not `0.9` if currently 0.9 (mild improvement within 0.9–0.97 band).

## Boundaries

- Do NOT change file preview renderers (PDF/HTML/etc.).
- Do NOT change task index business logic.
- Do NOT add new deps.

## Verification

- **Mechanical**: no `scale: [1, 1.05, 1]` in FilePreview; `mode="wait"` or documented opacity-only sync.
- **Feel check**:
  - During multi-step agent run, stepping tasks: single fade, no stacked ghost layers.
  - Empty workspace: soft opacity breathe or static — no size pumping.
  - Reduced motion: no loops, instant-ish opacity.
- **Done when**: no infinite scale pulse; task swap ≤180ms ease-out; reduce gated.
