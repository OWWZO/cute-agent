import { describe, expect, it } from 'vitest';
import { radarClickPayload, scatterClickPayload } from './chart-events';

describe('specialized chart item click events', () => {
  it('maps a radar click to index, category and row payload', () => {
    expect(
      radarClickPayload(
        ['一月', '二月'],
        [{ category: '销量', values: [10, 20] }],
        1,
      ),
    ).toEqual({
      index: 1,
      category: '二月',
      row: { category: '二月', 销量: 20 },
    });
  });

  it('maps a legacy scatter point click to series and point identity', () => {
    expect(
      scatterClickPayload({
        seriesIndex: 0,
        dataIndex: 1,
        seriesName: '甲',
        value: [3, 4, 5],
      }),
    ).toEqual({
      seriesIndex: 0,
      pointIndex: 1,
      seriesName: '甲',
      x: 3,
      y: 4,
      z: 5,
    });
  });
});
