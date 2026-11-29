# 012 — Gate hover lift transforms to fine pointers

- **Status**: TODO
- **Commit**: 89e7b2c
- **Severity**: LOW
- **Category**: Accessibility
- **Estimated scope**: `global.css` (+ optional login gate)

## Problem

Hover translation runs on all devices; touch can sticky-hover:

```css
/* ui/src/global.css:1143-1149 area — current pattern */
.hover-float {
  transition: transform 0.4s cubic-bezier(0.16, 1, 0.3, 1), box-shadow 0.4s ease;
}
.hover-float:hover {
  transform: translateY(-4px);
  /* ... */
}
```

```css
/* card-editorial hover translate — same file ~1190 */
.card-editorial:hover {
  transform: translateY(-2px);
}
```

Also hover duration 0.4–0.5s is too slow for dashboard chrome (hover should use short `ease`).

```tsx
/* ui/src/pages/Home/VisitorLoginGate.tsx — whileHover y without fine-pointer/reduce gate */
whileHover={{ y: -1 }}
```

## Target

```css
/* target */
.hover-float {
  transition:
    transform 160ms ease,
    box-shadow 160ms ease;
}

.card-editorial {
  transition:
    transform 160ms ease,
    box-shadow 160ms ease,
    border-color 150ms ease,
    background-color 150ms ease;
}

@media (hover: hover) and (pointer: fine) {
  .hover-float:hover {
    transform: translateY(-4px);
  }
  .card-editorial:hover {
    transform: translateY(-2px);
  }
}
```

Move any existing `:hover { transform... }` for these classes **inside** the media query. Keep non-transform hover styles (border/background) available on all pointers if needed.

Login gate:

```tsx
const reduce = useReducedMotion();
const finePointer =
  typeof window !== "undefined" &&
  window.matchMedia("(hover: hover) and (pointer: fine)").matches;

whileHover={!reduce && finePointer ? { y: -1 } : undefined}
```

Or simply remove `whileHover` y for crisp login (opacity/color only) — preferred if simpler.

Exact values:
- Hover duration **150–160ms**
- Easing **`ease`** (AUDIT: hover/color → ease)
- Gate: `@media (hover: hover) and (pointer: fine)`

## Repo conventions to follow

- Utilities in `ui/src/global.css`.
- Prefer CSS media queries over JS for pure CSS components.

## Steps

1. Locate `.hover-float` and `.card-editorial` rules; shorten transitions; wrap transform hovers in fine-pointer media query.
2. Grep `translateY(-` hover rules in `global.css` and apply the same gate if they are decorative lifts.
3. Soften or remove `whileHover` y on VisitorLoginGate.
4. Do not change active/focus rings.

## Boundaries

- Do NOT remove hover background color changes on touch (those are OK without transform).
- Do NOT alter reduced-motion global policy beyond compatibility with plan 004.

## Verification

- **Mechanical**: transform hover rules sit under `@media (hover: hover) and (pointer: fine)`.
- **Feel check**: desktop hover lifts cards ~2–4px in ≤160ms; emulate touch in DevTools — no stuck translateY.
- **Done when**: no ungated decorative hover translation on these utilities.
