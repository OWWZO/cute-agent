import { describe, expect, it } from 'vitest';
import { buildCatalogArtifacts, buildComponentExtended, buildComponentIndex } from './catalog';
import { componentRegistry, CUTE_UI_RESIDENT_NAMES } from './component-registry';
import { buildCuteUiPrompt } from './prompt';

describe('cute-ui component catalog', () => {
  it('keeps resident components only in the resident prompt', () => {
    const index = buildComponentIndex();
    const extended = buildComponentExtended();
    for (const name of CUTE_UI_RESIDENT_NAMES) {
      expect(index).not.toMatch(new RegExp(`^${name}\\(`, 'm'));
      expect(extended).not.toMatch(new RegExp(`^${name}\\(`, 'm'));
    }
  });

  it('lists every non-resident component in both extension artifacts', () => {
    const resident = new Set(CUTE_UI_RESIDENT_NAMES);
    const index = buildComponentIndex();
    const extended = buildComponentExtended();
    for (const component of componentRegistry.list()) {
      if (resident.has(component.name)) continue;
      expect(index).toMatch(new RegExp(`^${component.name}\\(`, 'm'));
      expect(extended).toMatch(new RegExp(`^${component.name}\\(`, 'm'));
    }
  });

  it('builds the resident prompt from the same registry', () => {
    expect(buildCatalogArtifacts().resident).toBe(buildCuteUiPrompt());
  });
});
