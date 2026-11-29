# 002 — Introduce shared motion tokens (ease + duration)

- **Status**: TODO
- **Commit**: 89e7b2c
- **Severity**: HIGH
- **Category**: Cohesion & tokens · Easing & duration
- **Estimated scope**: 1 CSS file primary (`global.css` `:root`), optional light rewires in later plans

## Problem

The UI has no shared motion tokens. Curves are re-inlined in CSS and Motion arrays, so the product feels inconsistent.

Grep for `--ease-` / `--duration-` under `ui/src` → no motion ease tokens.

Competing families today:
- `cubic-bezier(0.16, 1, 0.3, 1)` — global utilities, WelcomeView, chat-shell intros
- `cubic-bezier(0.25, 0.46, 0.45, 0.94)` — animated-message, ActionView, panel-transition
- `cubic-bezier(0.22, 1, 0.36, 1)` — timeline segment
- `cubic-bezier(0.34, 1.56, 0.64, 1)` — bounce (plan 001 removes)

Also Tailwind default:

```css
/* ui/src/global.css:287-288 — current */
@theme {
  --default-transition-duration: 0.3s;
```

300ms is too slow as a default for button/hover chrome (press budget 100–160ms).

## Target

Add tokens on `:root` in `ui/src/global.css` (next to existing design tokens, near the top `:root {` block around lines 11–134 — **not** inside `@theme` unless you also mirror for Tailwind). Exact values from AUDIT.md:

```css
/* target — add inside :root in ui/src/global.css */
  /* Motion tokens */
  --ease-out: cubic-bezier(0.23, 1, 0.32, 1);
  --ease-in-out: cubic-bezier(0.77, 0, 0.175, 1);
  --ease-drawer: cubic-bezier(0.32, 0.72, 0, 1);
  --duration-press: 150ms;
  --duration-tooltip: 150ms;
  --duration-dropdown: 200ms;
  --duration-panel: 250ms;
  --duration-modal: 300ms;
```

Also set a snappier Tailwind default for interactive chrome:

```css
/* target — @theme block */
@theme {
  --default-transition-duration: 0.15s;
  /* keep existing @keyframes dot-pulse etc. */
}
```

Optionally mirror for JS consumers as a tiny constant module **only if** you already have a tokens pattern; otherwise later plans hardcode the same cubic-bezier numbers. Preferred JS array form of `--ease-out`:

```ts
export const EASE_OUT = [0.23, 1, 0.32, 1] as const;
export const EASE_IN_OUT = [0.77, 0, 0.175, 1] as const;
export const DURATION = {
  press: 0.15,
  tooltip: 0.15,
  dropdown: 0.2,
  panel: 0.25,
  modal: 0.3,
  message: 0.22,
} as const;
```

If you add the JS file, place it at `ui/src/lib/motion.ts` (alongside existing `ui/src/lib/utils.ts`). Do not invent a second path.

## Repo conventions to follow

- Design tokens already live as CSS custom properties in `ui/src/global.css` `:root` (colors, shadows, radii).
- Tailwind v4 `@theme` is used in the same file for `--default-transition-duration`.
- Exemplar: color tokens like `--chat-accent` in `:root` — motion tokens should sit in the same file, same style.

## Steps

1. Open `ui/src/global.css`. In the light-theme `:root { ... }` block (starts ~line 11), append the seven motion custom properties listed in Target.
2. Change `@theme { --default-transition-duration: 0.3s; }` to `0.15s`.
3. Optionally create `ui/src/lib/motion.ts` with `EASE_OUT`, `EASE_IN_OUT`, `DURATION` as above. Export only; do not rewire call sites in this plan (later plans import it).
4. Do not bulk-replace every cubic-bezier in this plan — only introduce tokens + default duration. Rewires belong to plans 001, 003, 005, 009, 011, etc.

## Boundaries

- Do NOT rewrite all animations in this plan.
- Do NOT change color/shadow/radius tokens.
- Do NOT add npm packages.
- If `:root` structure differs from commit `89e7b2c`, place tokens with the other design tokens and report the new line range.

## Verification

- **Mechanical**: In DevTools on any page, `getComputedStyle(document.documentElement).getPropertyValue('--ease-out')` returns `cubic-bezier(0.23, 1, 0.32, 1)`.
- **Feel check**: Spot-check a button hover still works after default duration drop to 150ms (should feel snappier, not broken).
- **Done when**: tokens exist in `:root`; `--default-transition-duration` is `0.15s`; no unrelated CSS refactors.
