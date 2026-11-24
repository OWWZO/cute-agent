# Grill Clarify

A local Spec Kit preset that overrides `speckit.clarify`.

Instead of scanning a fixed ambiguity taxonomy and asking up to five
multiple-choice questions one at a time, the agent builds a design tree from
the current spec, asks the whole frontier in rounds (each question carrying a
recommended answer), and only writes to the spec after the user confirms that
the shared understanding is complete.

## External dependency

The interview procedure is not inlined. On every run the agent must read
`C:\Users\WWZ\.codex\skills\grilling\SKILL.md` and follow it directly, so
changes to that skill take effect immediately. If the file is missing, the
command stops and reports the path instead of falling back to a copied
procedure.

## Install

From the project root:

```powershell
specify preset add --dev tools/spec-kit-presets/grill-clarify
specify integration upgrade --force
```

`preset add` copies the preset into `.specify/presets/grill-clarify/` and
regenerates the Codex skill from it. If the post-install reconciliation is
blocked by a locked file (Windows reports `WinError 5`), run
`specify integration upgrade --force` to rewrite the skill and refresh the
manifest hash.

## Edit workflow

Edit the files under this directory (the source of truth), never the copies
under `.specify/presets/` or `.agents/skills/`. Then re-apply:

```powershell
specify preset update grill-clarify --dev tools/spec-kit-presets/grill-clarify
specify integration upgrade --force
```

Verify with `specify preset resolve speckit.clarify` (should point at this
preset) and `specify integration status` (should report `OK`).

## Remove

```powershell
specify preset remove grill-clarify
specify integration upgrade --force
```
