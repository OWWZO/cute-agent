import { describe, expect, it } from 'vitest';
import { buildCatalogArtifacts, buildComponentExtended, buildComponentIndex } from './catalog';
import { componentRegistry } from './component-registry';
import { coreRegistry } from './components/core';
import { buildCuteUiPrompt } from './prompt';

describe('cute-ui component catalog', () => {
  it('keeps core components only in the resident prompt', () => {
    const index = buildComponentIndex();
    const extended = buildComponentExtended();
    for (const name of coreRegistry.names()) {
      expect(index).not.toMatch(new RegExp(`^${name}\\(`, 'm'));
      expect(extended).not.toMatch(new RegExp(`^${name}\\(`, 'm'));
    }
  });

  it('lists every non-core component in both extension artifacts', () => {
    const core = new Set(coreRegistry.names());
    const index = buildComponentIndex();
    const extended = buildComponentExtended();
    for (const component of componentRegistry.list()) {
      if (core.has(component.name)) continue;
      expect(index).toMatch(new RegExp(`^${component.name}\\(`, 'm'));
      expect(extended).toMatch(new RegExp(`^${component.name}\\(`, 'm'));
    }
  });

  it('builds the resident prompt from the same registry', () => {
    expect(buildCatalogArtifacts().resident).toBe(buildCuteUiPrompt());
  });
});
