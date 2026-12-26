import { describe, expect, it } from 'vitest';
import {
  normalizeLegacyBadgeProps,
  normalizeLegacyEntityListProps,
  normalizeLegacyTagProps,
} from './legacy-component';

describe('normalizeLegacyBadgeProps', () => {
  it('maps common color names to the Badge enum', () => {
    expect(normalizeLegacyBadgeProps({ text: '完成', color: 'orange' })).toEqual({
      text: '完成',
      color: 'warning',
    });
    expect(normalizeLegacyBadgeProps({ text: '提示', color: 'Blue' })).toEqual({
      text: '提示',
      color: 'info',
    });
  });

  it('keeps valid and unknown colors for strict validation', () => {
    const valid = { text: '完成', color: 'success' };
    expect(normalizeLegacyBadgeProps(valid)).toBe(valid);
    const unknown = { text: '完成', color: 'ultraviolet' };
    expect(normalizeLegacyBadgeProps(unknown)).toBe(unknown);
  });
});

describe('normalizeLegacyTagProps', () => {
  it('maps common tag colors to the five allowed variants', () => {
    expect(normalizeLegacyTagProps({ text: 'GPU', variant: 'purple' })).toEqual({
      text: 'GPU',
      variant: 'info',
    });
    expect(normalizeLegacyTagProps({ text: '告警', variant: 'orange' })).toEqual({
      text: '告警',
      variant: 'warning',
    });
  });

  it('keeps unknown tag variants for strict validation', () => {
    const unknown = { text: 'GPU', variant: 'ultraviolet' };
    expect(normalizeLegacyTagProps(unknown)).toBe(unknown);
  });
});

describe('normalizeLegacyEntityListProps', () => {
  it('uses default size when header or footer is present', () => {
    expect(
      normalizeLegacyEntityListProps({
        rows: [],
        size: 'small',
        header: { left: '规格', right: '说明' },
      }),
    ).toEqual({
      rows: [],
      size: 'default',
      header: { left: '规格', right: '说明' },
    });
  });

  it('keeps small lists without header or footer unchanged', () => {
    const props = { rows: [], size: 'small' };
    expect(normalizeLegacyEntityListProps(props)).toBe(props);
  });

  it('normalizes size casing before validation', () => {
    expect(normalizeLegacyEntityListProps({ rows: [], size: 'Default' })).toEqual({
      rows: [],
      size: 'default',
    });
  });
});
