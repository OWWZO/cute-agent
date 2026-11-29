# 015 — Soften Welcome ↔ Chat hard cut

- **Status**: TODO
- **Commit**: 89e7b2c
- **Severity**: LOW (missed opportunity)
- **Category**: Missed opportunity · Interruptibility
- **Estimated scope**: `Home/index.tsx` (+ light CSS)

## Problem

First send / new chat hard-swaps views with no shared transition:

```tsx
/* ui/src/pages/Home/index.tsx:894-937 area — current pattern */
) : canRenderChatView ? (
  <ChatView ... />
) : (
  <WelcomeView ... />
)
```

Welcome exit animations never run; ChatView mounts cold. Medium-high frequency for “start chatting” moment.

## Target

Wrap the branch in `AnimatePresence mode="wait"` with opacity-only crossfade (no large y motion — keep crisp):

```tsx
import { AnimatePresence, motion, useReducedMotion } from "motion/react";

const reduce = useReducedMotion();
const duration = reduce ? 0.12 : 0.22;
const ease = [0.23, 1, 0.32, 1] as const;

<AnimatePresence mode="wait" initial={false}>
  {canRenderChatView ? (
    <motion.div
      key="chat"
      className={contentContainerClassName}
      initial={{ opacity: 0 }}
      animate={{ opacity: 1 }}
      exit={{ opacity: 0 }}
      transition={{ duration, ease }}
    >
      <ChatView ... />
    </motion.div>
  ) : (
    <motion.div
      key="welcome"
      className={contentContainerClassName}
      initial={{ opacity: 0 }}
      animate={{ opacity: 1 }}
      exit={{ opacity: 0 }}
      transition={{ duration, ease }}
    >
      <WelcomeView ... />
    </motion.div>
  )}
</AnimatePresence>
```

Exact values:
- **Opacity only** (no layout morph required for v1)
- Duration **220ms** (120ms if reduced motion)
- Ease-out `[0.23, 1, 0.32, 1]`
- `mode="wait"` so views do not stack opacity messily
- `initial={false}` so first paint of app is not double-faded

Optional polish (only if easy): `filter: blur(2px)` mid-crossfade masked — AUDIT allows ≤2px for crossfade mask; skip if it risks Safari cost.

## Repo conventions to follow

- Home assembly: `ui/src/pages/Home/index.tsx`.
- Motion already used on Welcome children — presence at parent is fine.
- Keep `canRenderChatView` logic unchanged.

## Steps

1. Read the exact JSX around welcome/chat branch and content classNames.
2. Introduce AnimatePresence wrapper without breaking sidebar / workspace layout siblings.
3. Use opacity-only motion config with reduce support.
4. Verify new-chat button (back to welcome) also crossfades.

## Boundaries

- Do NOT remount ChatView in a way that drops SSE state incorrectly — if ChatView must stay mounted for state, use CSS visibility/opacity toggle instead of unmount; **prefer keeping existing mount conditions** and only wrapping presentational shells. If unmount already happens today, wrapping does not worsen state.
- Do NOT animate sidebar in this plan.
- Do NOT reintroduce long welcome delays (plan 009).

## Verification

- **Feel check**: from welcome, send first message — welcome fades out, chat fades in ~220ms, no blank white flash longer than that. New chat returns with same fade.
- **Done when**: no hard cut; opacity crossfade ≤220ms; reduced motion shorter.
