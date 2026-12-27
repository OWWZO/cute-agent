import { describe, expect, it } from 'vitest';
import { normalizeLegacyChartProps } from './legacy-chart';

describe('legacy chart props', () => {
  it('wraps plain JS series objects for the legacy chart builder', () => {
    expect(
      normalizeLegacyChartProps({
        labels: ['一月', '二月'],
        series: [{ category: '访问量', values: [12, 18] }],
      }),
    ).toEqual({
      labels: ['一月', '二月'],
      series: [
        {
          type: 'element',
          props: { category: '访问量', values: [12, 18] },
        },
      ],
    });
  });

  it('keeps tabular rows and already wrapped elements unchanged', () => {
    const rows = { labels: ['月份', '访问量'], series: [['一月', 12]] };
    expect(normalizeLegacyChartProps(rows)).toBe(rows);

    const wrapped = {
      labels: ['一月'],
      series: [{ type: 'element', props: { category: '访问量', values: [12] } }],
    };
    expect(normalizeLegacyChartProps(wrapped).series).toEqual([
      { type: 'element', props: { category: '访问量', values: [12] } },
    ]);
  });
});
