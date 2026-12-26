import { describe, expect, it } from 'vitest';
import { normalizeLegacySvgProps } from './legacy-svg';

describe('normalizeLegacySvgProps', () => {
  it('coerces finite numeric strings for SVG geometry and text props', () => {
    expect(
      normalizeLegacySvgProps('Circle', { cx: '50', cy: ' 40 ', r: '20', fill: 'info' }),
    ).toEqual({ cx: 50, cy: 40, r: 20, fill: 'info' });
    expect(normalizeLegacySvgProps('SvgText', { x: '10', y: '20', size: '14' })).toEqual({
      x: 10,
      y: 20,
      size: 14,
    });
    expect(
      normalizeLegacySvgProps('Polyline', {
        points: '0,0 10,5 20,0',
        strokeWidth: '2',
        opacity: '0.5',
      }),
    ).toEqual({
      points: '0,0 10,5 20,0',
      strokeWidth: 2,
      opacity: 0.5,
    });
    expect(
      normalizeLegacySvgProps('Polygon', { points: '0,0 10,5 20,0', strokeWidth: '2' }),
    ).toEqual({ points: '0,0 10,5 20,0', strokeWidth: 2 });
    expect(normalizeLegacySvgProps('Path', { d: 'M0 0 L10 10', strokeWidth: '2' })).toEqual({
      d: 'M0 0 L10 10',
      strokeWidth: 2,
    });
  });

  it('leaves units and non-SVG components unchanged', () => {
    const circle = { cx: '50%', cy: 50, r: 20 };
    expect(normalizeLegacySvgProps('Circle', circle)).toBe(circle);
    const card = { title: 'CPU' };
    expect(normalizeLegacySvgProps('Card', card)).toBe(card);
  });
});
