# 001 — Replace bounce message/image enters with crisp ease-out

- **Status**: TODO
- **Commit**: 89e7b2c
- **Severity**: HIGH
- **Category**: Purpose & frequency · Physicality & origin · Cohesion
- **Estimated scope**: 1 CSS file, ~40 lines

## Problem

Every user chat bubble uses a 500ms overshoot bounce. That is the highest-frequency enter in the product and fights the crisp editorial personality.

```css
/* ui/src/components/chat/chat-shell.css:20-35 — current */
@keyframes slide-up-bounce {
  0% {
    transform: translateY(20px);
    opacity: 0;
  }
  60% {
    transform: translateY(-4px);
  }
  100% {
    transform: translateY(0);
    opacity: 1;
  }
}

.user-message-enter {
  animation: slide-up-bounce 0.5s cubic-bezier(0.34, 1.56, 0.64, 1);
}
```

Applied at:
- `ui/src/components/Dialogue/index.tsx:199` — `className="user-message-enter ..."`
- `ui/src/components/Dialogue/DataDialogue.tsx:18` — same class

Image enter uses `scale(0)` (never allowed) plus the same bounce curve:

```css
/* ui/src/components/chat/chat-shell.css:56-74 — current */
@keyframes image-bounce {
  0% {
    transform: scale(0);
    opacity: 0;
  }
  50% {
    transform: scale(1.1);
  }
  70% {
    transform: scale(0.95);
  }
  100% {
    transform: scale(1);
    opacity: 1;
  }
}

.image-bounce {
  animation: image-bounce 0.4s cubic-bezier(0.34, 1.56, 0.64, 1);
}
```

## Target

```css
/* target — chat-shell.css */
@keyframes user-message-enter {
  from {
    opacity: 0;
    transform: translateY(8px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}

.user-message-enter {
  animation: user-message-enter 200ms cubic-bezier(0.23, 1, 0.32, 1) both;
}

@keyframes image-enter {
  from {
    opacity: 0;
    transform: scale(0.96);
  }
  to {
    opacity: 1;
    transform: scale(1);
  }
}

.image-bounce {
  /* keep class name for call sites; animation is no longer a bounce */
  animation: image-enter 220ms cubic-bezier(0.23, 1, 0.32, 1) both;
}
```

Exact values (from AUDIT.md):
- Enter easing: `cubic-bezier(0.23, 1, 0.32, 1)` (strong ease-out)
- Duration: 200ms (user bubble), 220ms (image) — both under 300ms UI budget
- Initial scale: `0.96` (never `0`; range 0.9–0.97)
- No overshoot keyframes

If plan `002` has already added tokens, prefer:

```css
animation: user-message-enter 200ms var(--ease-out) both;
```

## Repo conventions to follow

- Motion CSS for chat shell lives in `ui/src/components/chat/chat-shell.css` (imported from `global.css`).
- Prefer keeping public class names (`user-message-enter`, `image-bounce`) so TSX call sites need no change.
- Exemplar of crisp short enter already nearby: Radix dropdowns use `duration-100` + `zoom-in-95` in `ui/src/components/ui/dropdown-menu.tsx`.

## Steps

1. In `ui/src/components/chat/chat-shell.css`, replace `@keyframes slide-up-bounce` and `.user-message-enter` with the target `user-message-enter` keyframes and rule above.
2. Replace `@keyframes image-bounce` and update `.image-bounce` to use `image-enter` with `scale(0.96)` start (keep selector name `.image-bounce`).
3. Update the `prefers-reduced-motion` block at the bottom of the same file so it still lists `.user-message-enter` and `.image-bounce` (already present around lines 279–295). No behavior change required beyond existing `animation: none` for reduce.
4. Do **not** rename classes in `Dialogue/index.tsx` or `DataDialogue.tsx` unless a class was deleted by mistake.

## Boundaries

- Do NOT touch welcome orb animations, composer-intro, or text-blur-intro (plan 009).
- Do NOT change message markup or bubble styles (padding, colors, radius).
- Do NOT add dependencies.
- If class names or keyframes have drifted since commit `89e7b2c`, STOP and report.

## Verification

- **Mechanical**: from `ui/`, run `npm run lint` (or project’s eslint). No new errors in touched files.
- **Feel check**:
  - Send a user message in chat: bubble should rise ~8px and fade in, finish in ~200ms, **no bounce past rest**.
  - DevTools Animations panel at 10% speed: confirm no overshoot past `translateY(0)`.
  - If an image uses `.image-bounce`, confirm it starts visible-sized (not a pinprick from scale 0).
  - Toggle `prefers-reduced-motion: reduce` — enter animation disabled, bubble still fully visible.
- **Done when**: no `scale(0)`, no `cubic-bezier(0.34, 1.56, 0.64, 1)` on these two classes; durations ≤220ms.
