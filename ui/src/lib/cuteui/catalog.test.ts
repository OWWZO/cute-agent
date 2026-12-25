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

  it('lists every extension component by name and purpose in the resident prompt, without signatures', () => {
    const resident = new Set(CUTE_UI_RESIDENT_NAMES);
    const prompt = buildCuteUiPrompt();
    expect(prompt).toContain('## 扩展组件名单');
    for (const component of componentRegistry.list()) {
      if (resident.has(component.name)) continue;
      // 名单里有名字和分组，但参数签名不进常驻提示词，仍按需查询。
      expect(prompt).toContain(component.name);
      expect(prompt).not.toMatch(new RegExp(`^${component.name}\\(`, 'm'));
      if (component.group) expect(prompt).toContain(`${component.group}：`);
    }
  });

  it('builds the resident prompt from the same registry', () => {
    expect(buildCatalogArtifacts().resident).toBe(buildCuteUiPrompt());
  });
});
