# 005 — Snappy chat message enter; drop layout thrash

- **Status**: TODO
- **Commit**: 89e7b2c
- **Severity**: HIGH
- **Category**: Easing & duration · Performance · Purpose & frequency
- **Estimated scope**: 2–3 files

## Problem

Message list enter is high-frequency and currently slow + layout-heavy:

```tsx
/* ui/src/components/ai-elements/animated-message.tsx:23-35 — current */
<motion.div
  key={index}
  initial={{ opacity: 0, y: 20, scale: 0.98 }}
  animate={{ opacity: 1, y: 0, scale: 1 }}
  exit={{ opacity: 0, y: -10, scale: 0.98 }}
  transition={{
    duration: 0.4,
    delay: index === childrenArray.length - 1 ? 0 : 0,
    ease: [0.25, 0.46, 0.45, 0.94],
  }}
  layout
>
```

Also:

```tsx
/* animated-message.tsx:55-64 — AnimatedMessage */
initial={isNew ? { opacity: 0, y: 15, scale: 0.99 } : false}
transition={{ duration: 0.35, delay, ease: [0.25, 0.46, 0.45, 0.94] }}
layout
```

```css
/* ui/src/global.css:823-824 — current */
.message-appear {
  animation: messageAppear 0.4s cubic-bezier(0.25, 0.46, 0.45, 0.94);
}
```

AUDIT: UI enters ≤300ms; ease-out for enter; avoid layout animations on busy streams. Motion `y`/`scale` shorthands are weaker than a single transform string, but the **must-fix** items are duration, easing, and removing `layout` on the hot path.

## Target

```tsx
/* target — AnimatedMessageList item */
const EASE_OUT = [0.23, 1, 0.32, 1] as const; // or import from ui/src/lib/motion.ts (plan 002)

<motion.div
  key={/* prefer stable message id if available; see Boundaries */}
  initial={{ opacity: 0, y: 8 }}
  animate={{ opacity: 1, y: 0 }}
  exit={{ opacity: 0 }}
  transition={{ duration: 0.22, ease: EASE_OUT }}
  // no layout prop
>
```

```tsx
/* target — AnimatedMessage */
initial={isNew ? { opacity: 0, y: 8 } : false}
animate={{ opacity: 1, y: 0 }}
transition={{ duration: 0.22, delay: reduce ? 0 : delay, ease: EASE_OUT }}
// no layout
```

```css
/* target — global.css */
.message-appear {
  animation: messageAppear 0.22s cubic-bezier(0.23, 1, 0.32, 1) both;
}

@keyframes messageAppear {
  from {
    opacity: 0;
    transform: translateY(8px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}
```

If plan 004 landed, when `useReducedMotion()` is true: `initial={{ opacity: 0 }}` only, duration `0.12`.

Also check `ui/src/components/ai-elements/streaming-text.tsx` for the same `duration: 0.4` + `layout` pattern and apply the same targets if present.

## Repo conventions to follow

- Message chrome: `ui/src/components/ai-elements/*` + Dialogue wrappers.
- User bubble CSS enter is plan **001** (`.user-message-enter`); this plan is Motion wrappers + `.message-appear`.
- Ease target matches AUDIT strong ease-out.

## Steps

1. Edit `animated-message.tsx`: duration 0.22, ease `[0.23,1,0.32,1]`, reduce y offset to 8, remove scale from enter/exit, **delete `layout` props**.
2. Same for `AnimatedMessage` secondary component.
3. Update `.message-appear` + `@keyframes messageAppear` in `global.css` to 0.22s / translateY(8px) / ease-out curve.
4. If `streaming-text.tsx` uses the same 0.4s + layout pattern, mirror the fix.
5. Prefer stable keys: if children already have keys, do not force `key={index}` (changing key strategy is OK only if you can pass message id without markup rewrite; if not, leave key as-is and only change motion props).

## Boundaries

- Do NOT change SSE/chat state logic.
- Do NOT restyle bubbles (colors/radius).
- Do NOT reintroduce bounce (plan 001).
- Do NOT animate layout properties.

## Verification

- **Mechanical**: `rg "layout" ui/src/components/ai-elements/animated-message.tsx` → no `layout` prop. Durations are 0.22 not 0.4.
- **Feel check**:
  - Send several messages quickly: each enters in ~220ms, no bounce, no whole-list reflow jitter from layout animations.
  - 10% animation speed: travel is small (~8px).
  - Reduced motion: opacity only.
- **Done when**: message enter ≤220ms ease-out; no `layout` on message wrappers; CSS `.message-appear` matches.
