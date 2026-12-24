import { describe, expect, it } from 'vitest';
import { applyCuteUiRepair } from './repair';

describe('applyCuteUiRepair', () => {
  it('applies a unique minimal patch', () => {
    const result = applyCuteUiRepair(
      'function Block() { useEffect(() => {}, []); return <Stack />; }',
      [{ searchText: 'useEffect(() => {}, []);', replaceText: 'const ready = true;' }],
    );
    expect(result.failures).toEqual([]);
    expect(result.source).toContain('const ready = true;');
    expect(result.source).not.toContain('useEffect');
  });

  it('rejects a missing or duplicated search fragment', () => {
    const result = applyCuteUiRepair('a + a', [
      { searchText: 'a', replaceText: 'b' },
      { searchText: 'missing', replaceText: 'x' },
    ]);
    expect(result.source).toBe('a + a');
    expect(result.failures).toEqual([
      { index: 0, reason: 'not_unique' },
      { index: 1, reason: 'not_found' },
    ]);
  });
});
