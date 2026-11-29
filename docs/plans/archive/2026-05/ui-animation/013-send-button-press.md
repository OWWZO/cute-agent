# 013 — Add crisp press feedback on Send / Stop

- **Status**: TODO
- **Commit**: 89e7b2c
- **Severity**: LOW (missed opportunity — high leverage for feel)
- **Category**: Missed opportunity · Physicality
- **Estimated scope**: CSS for submit slot + optional GeneralInput class

## Problem

The highest-rate primary control only fades opacity; no tactile press:

```css
/* ui/src/global.css:649-661 — current */
[data-slot="prompt-input-submit"] {
  ...
  transition: opacity 0.15s ease !important;
}
[data-slot="prompt-input-submit"]:hover:not(:disabled) {
  ...
  opacity: 0.9;
  transform: none;
}
```

```tsx
/* ui/src/components/GeneralInput/index.tsx ~463 — PromptInputSubmit classes */
"reactor-send-btn relative flex size-8 ... transition-opacity"
```

Keyboard send itself must stay un-animated (no page transition on Enter). Only the **button press** should feedback.

## Target

```css
/* target */
[data-slot="prompt-input-submit"] {
  transition:
    opacity 150ms ease,
    transform 150ms cubic-bezier(0.23, 1, 0.32, 1) !important;
}
[data-slot="prompt-input-submit"]:hover:not(:disabled) {
  opacity: 0.9;
  transform: none; /* hover does not scale up */
}
[data-slot="prompt-input-submit"]:active:not(:disabled) {
  transform: scale(0.97);
  opacity: 0.92;
}
[data-slot="prompt-input-submit"]:disabled {
  transform: none !important;
}
```

Optional asymmetric feel (CSS-only approximation): keep 150ms both ways — full asymmetric press needs JS; 150ms ease-out is enough.

Also apply to `.reactor-send-btn` if that class is the one painted:

```css
.reactor-send-btn:active:not(:disabled) {
  transform: scale(0.97);
}
```

Exact values from AUDIT:
- Press scale **0.97**
- Duration **100–160ms** → **150ms**
- Ease-out `cubic-bezier(0.23, 1, 0.32, 1)`
- No scale on hover (avoid sticky hover growth)

## Repo conventions to follow

- Prompt slots styled in `global.css` under `[data-slot="prompt-input-*"]`.
- GeneralInput composes `PromptInputSubmit` from ai-elements.

## Steps

1. Update `[data-slot="prompt-input-submit"]` transitions and `:active` scale in `global.css`.
2. Remove `transform: none` on hover only if it blocks active — keep hover without scale; allow active scale.
3. Mirror on `.reactor-send-btn` if needed for specificity wars.
4. Confirm Stop state (same component when streaming) also presses.

## Boundaries

- Do NOT animate the message list on send.
- Do NOT add confetti or long success motion.
- Do NOT change submit disabled logic.

## Verification

- **Feel check**: mousedown on Send — button scales to 0.97 within 150ms; release returns. Keyboard Enter still sends with no extra page motion.
- **Done when**: active scale 0.97 on enabled submit/stop; hover does not scale.
