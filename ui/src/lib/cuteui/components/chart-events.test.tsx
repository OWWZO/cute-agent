import { describe, expect, it } from 'vitest';
import { radarClickPayload, scatterClickPayload } from './chart-events';

describe('specialized chart item click events', () => {
  it('maps radar dataIndex (series index) to that series name and values row', () => {
    // ECharts 雷达 dataIndex 是 series 下标：dataIndex=1 必须给出第二条
    // series 的名字，而不是第二个维度名。
    expect(
      radarClickPayload(
        ['时效', '包装', '客服'],
        [
          { category: '本周', values: [96, 92, 89] },
          { category: '上周', values: [91, 90, 86] },
        ],
        1,
      ),
    ).toEqual({
      index: 1,
      category: '上周',
      row: { category: '上周', 时效: 91, 包装: 90, 客服: 86 },
    });
  });

  it('falls back to the dimension label when a radar series has no name', () => {
    expect(
      radarClickPayload(['甲', '乙'], [{ category: '', values: [1, null] }], 0),
    ).toEqual({ index: 0, category: '甲', row: { category: '甲', 甲: 1, 乙: null } });
    expect(radarClickPayload(['甲'], [], 0)).toBeNull();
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
