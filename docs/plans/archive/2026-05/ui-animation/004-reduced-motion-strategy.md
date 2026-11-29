# 004 — Fix reduced-motion: stop nuking feedback; gate Motion JS

- **Status**: TODO
- **Commit**: 89e7b2c
- **Severity**: HIGH
- **Category**: Accessibility
- **Estimated scope**: `global.css` + small helper + high-traffic motion entry points

## Problem

Global reduced-motion zeros **all** transitions and animations, including helpful opacity/color feedback:

```css
/* ui/src/global.css:591-599 — current */
@media (prefers-reduced-motion: reduce) {
  *,
  *::before,
  *::after {
    animation-duration: 0.01ms !important;
    animation-iteration-count: 1 !important;
    transition-duration: 0.01ms !important;
    scroll-behavior: auto !important;
  }
}
```

Separately, `useReducedMotion` from `motion/react` is **never** used under `ui/src`, so Framer/Motion enters, infinite pulses, and springs still run full movement for users who prefer reduced motion.

A better partial pattern already exists for thinking shimmer:

```css
/* ui/src/global.css:976-982 — keep this spirit */
@media (prefers-reduced-motion: reduce) {
  .thinking-shimmer {
    animation: none;
    /* solid color remains */
  }
}
```

And chat-shell already disables decorative CSS only:

```css
/* ui/src/components/chat/chat-shell.css:279-295 — good direction */
@media (prefers-reduced-motion: reduce) {
  .user-message-enter,
  .image-bounce,
  .orb-intro,
  ...
  {
    animation: none !important;
    opacity: 1 !important;
    filter: none !important;
    transform: none !important;
  }
}
```

## Target

### CSS (`global.css`)

Replace the nuclear `*` rule with a movement-focused policy:

```css
/* target */
@media (prefers-reduced-motion: reduce) {
  html:focus-within {
    scroll-behavior: auto !important;
  }

  /* Drop large movement utilities; keep short opacity/color transitions */
  .animate-fade-in-up,
  .animate-scale-in,
  .animate-slide-in-right,
  .animate-fade-in,
  .message-appear,
  .timeline-segment-enter,
  .panel-transition,
  .transition-apple,
  .hover-float,
  .card-editorial,
  .float-up,
  .line-reveal,
  .scale-reveal,
  .char-reveal,
  .workspace-fade-in,
  .tab-content-enter {
    animation: none !important;
    transition-property: opacity, color, background-color, border-color, box-shadow !important;
    transition-duration: 120ms !important;
    transform: none !important;
    filter: none !important;
  }

  /* Infinite decorative loops → static */
  .ai-stream-cursor,
  .thinking-shimmer,
  .animate-marquee,
  .animate-blink {
    animation: none !important;
  }
}
```

Do **not** set `transition-duration: 0.01ms` on `*`. Allow 100–150ms opacity/color feedback.

Keep `chat-shell.css` reduced-motion block as-is (already correct direction).

### JS helper

Create `ui/src/lib/motion-reduced.ts` (or add to `ui/src/lib/motion.ts` if plan 002 created it):

```ts
import { useReducedMotion } from "motion/react";

/** When true, skip transform movement; opacity-only OK. */
export function useMotionConfig() {
  const reduce = useReducedMotion();
  return {
    reduce: !!reduce,
    // enter for panels/messages
    fade: reduce
      ? { initial: { opacity: 0 }, animate: { opacity: 1 }, exit: { opacity: 0 } }
      : {
          initial: { opacity: 0, y: 8 },
          animate: { opacity: 1, y: 0 },
          exit: { opacity: 0, y: -6 },
        },
    duration: reduce ? 0.12 : 0.22,
    ease: [0.23, 1, 0.32, 1] as const,
    // infinite loops
    loop: reduce ? false : Infinity,
  };
}
```

### Wire high-traffic Motion sites (minimum set)

At least these files must respect reduced motion (use `useReducedMotion()` or `useMotionConfig()`):

1. `ui/src/components/ai-elements/animated-message.tsx` — if `reduce`, `initial={false}` or opacity-only; no `y`/`scale`; no `layout` when reduce.
2. `ui/src/components/ActionView/FilePreview.tsx` — empty-state pulse: if reduce, static opacity 1; task swap opacity-only.
3. `ui/src/pages/Home/WelcomeView.tsx` — if reduce, `initial={false}` on motion children (CSS orb already gated).
4. `ui/src/components/ActionView/ActionView.tsx` — panel enter opacity-only (already is) with duration 0.12 when reduce.
5. `ui/src/components/ChatRagPanel/index.tsx` — dropdown/card: opacity-only when reduce.
6. `ui/src/pages/Home/ConversationSidebar.tsx` — search expand: when reduce, skip height animation (instant open or opacity only).
7. `ui/src/pages/Home/VisitorLoginGate.tsx` — disable `whileHover` y and long stagger when reduce.

Pattern:

```tsx
const reduce = useReducedMotion();
// ...
initial={reduce ? { opacity: 0 } : { opacity: 0, y: 8 }}
animate={{ opacity: 1, y: reduce ? undefined : 0 }}
transition={{ duration: reduce ? 0.12 : 0.22, ease: [0.23, 1, 0.32, 1] }}
```

## Repo conventions to follow

- `motion/react` is already a dependency (`package.json` → `"motion"`).
- CSS motion lives in `global.css` + `chat-shell.css`.
- Exemplar of reduce-without-nuking: thinking shimmer block ~976 in `global.css`.

## Steps

1. Replace nuclear `@media (prefers-reduced-motion: reduce)` block at `global.css:591-599` with the targeted rule set in Target (adjust class list to match classes that actually exist in the file at edit time).
2. Add `useMotionConfig` helper under `ui/src/lib/`.
3. Gate the seven Motion call sites listed above.
4. Grep `from "motion/react"` under `ui/src` and note any remaining infinite `repeat: Infinity` without a reduce branch; gate those that are user-visible chrome (skip pure dead code).

## Boundaries

- Do NOT remove all animation from the product under reduce — keep short opacity/color.
- Do NOT change business logic of chat/SSE.
- Do NOT add packages beyond existing `motion`.
- Do NOT rewrite welcome orb CSS (already has reduce block).

## Verification

- **Mechanical**: `rg "useReducedMotion|useMotionConfig" ui/src` returns the helper + ≥5 call sites. Nuclear `* { transition-duration: 0.01ms }` gone.
- **Feel check**:
  - Chrome DevTools → Rendering → Emulate CSS `prefers-reduced-motion: reduce`.
  - Send a message: no large slide; content still appears; buttons still show hover color change.
  - Welcome page: no 4s orb flight; content visible immediately.
  - FilePreview empty state: no pulsing scale.
- **Done when**: reduce keeps opacity/color feedback; Motion high-traffic paths skip transform movement.
