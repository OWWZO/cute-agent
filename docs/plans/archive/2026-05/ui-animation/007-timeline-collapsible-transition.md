# 007 — Make agent timeline collapsible interruptible

- **Status**: DONE (reverted permanent height lock — streaming content needs height:auto after open)
- **Commit**: 89e7b2c
- **Severity**: MEDIUM
- **Category**: Interruptibility
- **Estimated scope**: 1 CSS block in `global.css`

## Problem

Agent step timeline collapsibles use **keyframes** for open/close. Keyframes restart from endpoints when toggled mid-way, so rapid expand/collapse jumps:

```css
/* ui/src/global.css:850-877 — current */
.agent-step-timeline [data-slot="collapsible-content"][data-state="open"] {
  animation: timelineCollapseOpen 0.22s cubic-bezier(0.25, 0.46, 0.45, 0.94);
}
.agent-step-timeline [data-slot="collapsible-content"][data-state="closed"] {
  animation: timelineCollapseClose 0.18s cubic-bezier(0.25, 0.46, 0.45, 0.94);
}

@keyframes timelineCollapseOpen {
  from { height: 0; opacity: 0; }
  to { height: var(--radix-collapsible-content-height); opacity: 1; }
}
@keyframes timelineCollapseClose {
  from { height: var(--radix-collapsible-content-height); opacity: 1; }
  to { height: 0; opacity: 0; }
}
```

Used heavily during agent runs (`AgentStepTimeline` auto-collapse paths).

## Target

Prefer CSS **transitions** driven by Radix state (interruptible from current height):

```css
/* target */
.agent-step-timeline [data-slot="collapsible-content"] {
  overflow: hidden;
  transition:
    height 200ms cubic-bezier(0.77, 0, 0.175, 1),
    opacity 160ms cubic-bezier(0.23, 1, 0.32, 1);
}

.agent-step-timeline [data-slot="collapsible-content"][data-state="open"] {
  animation: none;
  /* Radix sets --radix-collapsible-content-height; height is typically auto when open.
     Use the official pattern: */
  height: var(--radix-collapsible-content-height);
  opacity: 1;
}

.agent-step-timeline [data-slot="collapsible-content"][data-state="closed"] {
  animation: none;
  height: 0;
  opacity: 0;
}
```

If Radix version in this repo relies on `data-state` + presentational height already, remove the two `@keyframes timelineCollapseOpen/Close` once unused.

Exact values:
- Move (height): **200ms** + `cubic-bezier(0.77, 0, 0.175, 1)` (ease-in-out)
- Opacity: **160ms** + `cubic-bezier(0.23, 1, 0.32, 1)` (ease-out)
- No keyframe restarts

**Fallback** if pure transition on `height: auto` fails in browser testing: keep keyframes only for the open path but document that interruptibility is limited — preferred path is transition.

## Repo conventions to follow

- Timeline styles live under `.agent-step-timeline` in `ui/src/global.css`.
- Collapsible is Radix (`@radix-ui/react-collapsible`) via `ui/src/components/ui/collapsible.tsx`.
- Exemplar of scoped non-all transition: Tabs indicator `transition-[width,transform]`.

## Steps

1. Read current collapsible content markup in `AgentStepTimeline` / `collapsible.tsx` to confirm `data-slot="collapsible-content"` and `data-state` attributes.
2. Replace open/close **animation** rules with transition-based rules in Target.
3. Delete unused `@keyframes timelineCollapseOpen` and `timelineCollapseClose` if nothing else references them (`rg timelineCollapse`).
4. Manually spam-toggle a tool group in a running chat to confirm no jump-to-zero.

## Boundaries

- Do NOT change timeline segment enter (`.timeline-segment-enter`) in this plan unless needed for conflict — segment enter is separate (optional lighten duration to 200ms only if you touch adjacent lines).
- Do NOT rewrite AgentStepTimeline React logic.
- Do NOT add JS height measurement libraries.

## Verification

- **Mechanical**: no `timelineCollapseOpen` keyframe usage remaining (or only if fallback documented).
- **Feel check**:
  - Expand a tool group, reverse before finish: height should reverse from current value, not flash full open/closed.
  - 10% speed: smooth height change.
  - Reduced motion (after plan 004): height animation minimized; content still toggles.
- **Done when**: open/close uses transitions (or documented fallback); spam toggle does not restart from zero.
