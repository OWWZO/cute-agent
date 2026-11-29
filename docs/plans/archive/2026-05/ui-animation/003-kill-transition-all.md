# 003 — Kill `transition: all` and fix button press feedback

- **Status**: TODO
- **Commit**: 89e7b2c
- **Severity**: HIGH
- **Category**: Performance · Physicality · Easing
- **Estimated scope**: ~6 files, property lists only

## Problem

`transition: all` forces the browser to animate unintended properties (layout + paint) and is always a finding. Shared Button uses it with a slow default and weak press feedback.

```css
/* ui/src/global.css:587-588 — current */
.transition-apple {
  transition: all 0.3s cubic-bezier(0.16, 1, 0.3, 1);
}
```

```css
/* ui/src/global.css:613 — current */
[data-slot="prompt-input-body"] {
  ...
  transition: all 0.3s cubic-bezier(0.16, 1, 0.3, 1) !important;
}
```

```css
/* ui/src/global.css:636 — current */
[data-slot="prompt-input-button"] {
  ...
  transition: all 0.2s ease !important;
}
```

```css
/* ui/src/global.css:818-819 — current */
.panel-transition {
  transition: all 0.3s cubic-bezier(0.25, 0.46, 0.45, 0.94);
}
```

```css
/* ui/src/global.css:1190-1191 — current (approx) */
.card-editorial {
  transition: all 0.5s cubic-bezier(0.16, 1, 0.3, 1);
}
```

```tsx
/* ui/src/components/ui/button.tsx:8 — current (excerpt) */
"group/button ... transition-all ... active:translate-y-px ..."
```

Also high-traffic:

```tsx
/* ui/src/components/ai-elements/prompt-input/index.tsx — chips / speech use transition-all */
```

## Target

Prefer plan 002 tokens if present (`var(--ease-out)`, `var(--duration-press)`). Hardcoded fallbacks below are exact AUDIT values.

```css
/* target */
.transition-apple {
  transition:
    transform 200ms cubic-bezier(0.23, 1, 0.32, 1),
    opacity 200ms cubic-bezier(0.23, 1, 0.32, 1),
    background-color 150ms ease,
    border-color 150ms ease,
    box-shadow 200ms ease,
    color 150ms ease;
}

[data-slot="prompt-input-body"] {
  transition:
    border-color 200ms cubic-bezier(0.23, 1, 0.32, 1),
    box-shadow 200ms cubic-bezier(0.23, 1, 0.32, 1) !important;
}

[data-slot="prompt-input-button"] {
  transition:
    background-color 150ms ease,
    color 150ms ease,
    opacity 150ms ease,
    transform 150ms cubic-bezier(0.23, 1, 0.32, 1) !important;
}

.panel-transition {
  transition:
    width 250ms cubic-bezier(0.77, 0, 0.175, 1),
    opacity 200ms cubic-bezier(0.23, 1, 0.32, 1),
    transform 250ms cubic-bezier(0.77, 0, 0.175, 1);
}

.card-editorial {
  transition:
    transform 200ms cubic-bezier(0.23, 1, 0.32, 1),
    box-shadow 200ms ease,
    border-color 150ms ease,
    background-color 150ms ease;
}
```

Button base classes (replace `transition-all` + press):

```tsx
// target excerpt for buttonVariants base string
"... transition-[transform,background-color,border-color,color,box-shadow,opacity] duration-150 ease-out active:scale-[0.97] ..."
// remove active:translate-y-px OR keep both only if design requires; prefer scale(0.97) alone
```

Exact press feedback from AUDIT.md:
- `transform: scale(0.97)` on `:active`
- duration **100–160ms** → use **150ms**
- easing **ease-out** → `cubic-bezier(0.23, 1, 0.32, 1)` or Tailwind `ease-out` after tokens land

## Repo conventions to follow

- Global utilities live in `ui/src/global.css`.
- Shared Button is `ui/src/components/ui/button.tsx` (CVA `buttonVariants`).
- Exemplar of scoped transitions: `ui/src/components/Tabs/index.tsx` uses `transition-[width,transform] duration-200 ease-out`.
- Exemplar of scoped composer shell: `GeneralInput` already uses `transition-[border-color,box-shadow] duration-200`.

## Steps

1. Replace every `transition: all` occurrence listed in Problem inside `ui/src/global.css` with the scoped property lists in Target. Grep the file for `transition: all` and `transition-all` to catch any missed siblings in the same file.
2. In `ui/src/components/ui/button.tsx`, change base CVA string: `transition-all` → `transition-[transform,background-color,border-color,color,box-shadow,opacity] duration-150`; replace `active:translate-y-px` with `active:scale-[0.97]`.
3. Grep `ui/src` for `transition-all` and `transition: all`. For each hit in interactive UI (prompt-input chips, speech button, etc.), replace with the minimal property set that class actually changes on hover/active. Do **not** change layout-only or third-party generated CSS outside `ui/src`.
4. Leave `ChatView` width `transition-all` alone if present — that is plan **006**.

## Boundaries

- Do NOT change animation keyframes in this plan.
- Do NOT implement reduced-motion (plan 004).
- Do NOT refactor component structure.
- Do NOT add dependencies.
- If a `transition: all` is intentional for a one-off demo outside chat shell and commented as deliberate, note it and skip.

## Verification

- **Mechanical**: `rg "transition:\\s*all|transition-all" ui/src` — remaining hits only if documented out-of-scope (e.g. ChatView until 006).
- **Feel check**:
  - Hover/press shared Button: scales to ~0.97 and returns within ~150ms; no layout jump.
  - Focus prompt input: only border/shadow animate, not width/height.
  - Animations panel 10%: confirm no unexpected properties animating on button hover.
- **Done when**: listed global utilities and Button no longer use `transition: all` / `transition-all`; press uses scale 0.97.
