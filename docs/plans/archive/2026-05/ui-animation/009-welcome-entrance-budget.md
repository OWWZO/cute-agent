# 009 — Constrain Welcome entrance to crisp budget

- **Status**: TODO
- **Commit**: 89e7b2c
- **Severity**: MEDIUM
- **Category**: Easing & duration · Performance · Cohesion
- **Estimated scope**: `chat-shell.css` + `WelcomeView.tsx` (+ optional `AnimatedOrb.tsx`)

## Problem

First paint of the welcome surface stacks multi-second motion (rare surface, but currently theatrical and heavy):

```css
/* ui/src/components/chat/chat-shell.css:223-275 — current */
@keyframes orb-intro {
  0% {
    transform: translateY(-100px) scale(4);
    filter: blur(30px);
    opacity: 0;
  }
  100% {
    transform: translateY(0) scale(1);
    filter: blur(0px);
    opacity: 1;
  }
}
.orb-intro {
  animation: orb-intro 4s cubic-bezier(0.16, 1, 0.3, 1) forwards;
}
.composer-intro {
  animation: composer-intro 0.8s cubic-bezier(0.16, 1, 0.3, 1) forwards;
}
.text-blur-intro {
  animation: text-blur-intro 1.5s cubic-bezier(0.16, 1, 0.3, 1) forwards;
}
```

```tsx
/* ui/src/pages/Home/WelcomeView.tsx:117-131 — current */
<motion.div
  initial={{ opacity: 0, y: 24, scale: 0.98 }}
  animate={{ opacity: 1, y: 0, scale: 1 }}
  transition={{ duration: 0.8, delay: 0.5, ease: [0.16, 1, 0.3, 1] }}
```

```tsx
/* WelcomeView.tsx:158-170 — featured section */
transition={{ duration: 0.55, delay: 0.15, ease: [0.16, 1, 0.3, 1] }}
```

Also `orb-intro` uses `blur(30px)` (AUDIT: keep transition blur under 20px) and `scale(4)`.

Ambient orbits (4–7s infinite) may stay for personality on welcome only, but intro must not block interaction for seconds.

## Target

```css
/* target — chat-shell.css */
@keyframes orb-intro {
  0% {
    transform: translateY(12px) scale(1.06);
    filter: blur(8px);
    opacity: 0;
  }
  100% {
    transform: translateY(0) scale(1);
    filter: blur(0);
    opacity: 1;
  }
}
.orb-intro {
  animation: orb-intro 500ms cubic-bezier(0.23, 1, 0.32, 1) forwards;
  opacity: 0;
}

@keyframes composer-intro {
  0% { transform: translateY(16px); opacity: 0; }
  100% { transform: translateY(0); opacity: 1; }
}
.composer-intro {
  animation: composer-intro 280ms cubic-bezier(0.23, 1, 0.32, 1) 80ms both;
}

@keyframes text-blur-intro {
  0% {
    filter: blur(6px);
    opacity: 0;
    transform: translateY(8px);
  }
  100% {
    filter: blur(0);
    opacity: 1;
    transform: translateY(0);
  }
}
.text-blur-intro {
  animation: text-blur-intro 320ms cubic-bezier(0.23, 1, 0.32, 1) both;
  opacity: 0;
}
.text-blur-intro-delay {
  animation: text-blur-intro 320ms cubic-bezier(0.23, 1, 0.32, 1) 60ms both;
  opacity: 0;
}
```

```tsx
/* target — WelcomeView motion */
// composer wrapper
transition={{ duration: 0.28, delay: 0.08, ease: [0.23, 1, 0.32, 1] }}
initial={{ opacity: 0, y: 12, scale: 0.98 }}

// featured
transition={{ duration: 0.28, delay: 0.12, ease: [0.23, 1, 0.32, 1] }}
initial={{ opacity: 0, y: 10 }}
```

Exact constraints:
- Total staged entrance **≤ ~600ms** to interactive composer
- Blur ≤ **12px** (prefer 6–8)
- Scale start ≤ **1.06** (not 4; not 0)
- Enter ease: `cubic-bezier(0.23, 1, 0.32, 1)`
- Keep existing `prefers-reduced-motion` block in chat-shell.css (already zeros these classes)

Optional: leave infinite orb orbits as-is (decorative ambient on rare surface). If performance is poor on low-end GPUs, reduce to 2 orbiting layers — only if easy; not required.

## Repo conventions to follow

- Welcome classes applied in `WelcomeView.tsx` (`orb-intro`, `text-blur-intro`, etc.).
- CSS in `chat-shell.css` imported via `global.css`.
- Product personality: crisp editorial — delight is allowed on rare surfaces but must stay short.

## Steps

1. Rewrite `orb-intro`, `composer-intro`, `text-blur-intro` (+ delay variant) per Target in `chat-shell.css`.
2. Shorten WelcomeView motion durations/delays per Target; remove the 0.5s dead delay before composer appears.
3. Confirm reduced-motion media query still lists these classes.
4. Smoke-check `VisitorBootstrapScreen` / login gate only if they reuse the same CSS classes — do not redesign login (separate optional polish).

## Boundaries

- Do NOT remove AnimatedOrb entirely.
- Do NOT change typewriter copy or HERO texts.
- Do NOT touch chat message enters (plans 001/005).
- Do NOT add packages.

## Verification

- **Mechanical**: no `4s` / `1.5s` / `0.8s` on these three intro classes; no `scale(4)`; no `blur(30px)`.
- **Feel check**:
  - Hard refresh Home welcome: orb + title + composer readable within ~0.6s; can focus input immediately after.
  - 10% speed: small travel, no giant zoom from off-screen.
  - Reduced motion: instant static welcome (existing CSS).
- **Done when**: intro durations within Target; blur ≤12px; composer delay ≤100ms.
