import { describe, expect, it } from 'vitest';

import {
  diagnoseProgram,
  ensureLegacySpecLoaded,
  isLegacySpecLoaded,
  isRenderableProgram,
  resolveOpenUiLibrary,
} from './openUiValidation';

const LEGACY_PROGRAM = `root = Col([head], 4)
head = Title("旧程序", "lg")`;

describe('legacy spec lazy loading', () => {
  it('does not load legacy spec until official parsing fails and fallback is requested', async () => {
    expect(isLegacySpecLoaded()).toBe(false);
    expect(diagnoseProgram(LEGACY_PROGRAM).renderable).toBe(false);
    expect(isRenderableProgram(LEGACY_PROGRAM)).toBe(false);

    await ensureLegacySpecLoaded();

    expect(isLegacySpecLoaded()).toBe(true);
    expect(diagnoseProgram(LEGACY_PROGRAM).renderable).toBe(true);
    expect(isRenderableProgram(LEGACY_PROGRAM)).toBe(true);
    expect(resolveOpenUiLibrary(LEGACY_PROGRAM)).toBe('legacy');
  });
});
