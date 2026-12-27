import { describe, expect, it } from 'vitest';
import {
  radarClickPayload,
  radarDimensionIndex,
  scatterClickPayload,
} from './chart-events';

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

  it('puts the clicked radar dimension first in row and exposes dimension fields', () => {
    // R16 模型代码用 Object.keys(e.row).find(k => k !== 'category') 取维度，
    // 被点维度不在首位时永远切到第一个维度。
    const payload = radarClickPayload(
      ['算法', '工程', '沟通'],
      [{ category: '本月', values: [90, 80, 70] }],
      0,
      2,
    ) as { dimension: string; dimensionIndex: number; value: number; row: object };
    expect(payload.dimension).toBe('沟通');
    expect(payload.dimensionIndex).toBe(2);
    expect(payload.value).toBe(70);
    expect(Object.keys(payload.row).find((k) => k !== 'category')).toBe('沟通');
  });

  it('derives radar dimension from click angle (first at top, counter-clockwise)', () => {
    // 画布 400x280，中心 200,140；6 维每 60 度。
    expect(radarDimensionIndex(6, 200, 40, 400, 280)).toBe(0); // 正上方
    expect(radarDimensionIndex(6, 113, 90, 400, 280)).toBe(1); // 左上
    expect(radarDimensionIndex(6, 113, 190, 400, 280)).toBe(2); // 左下
    expect(radarDimensionIndex(6, 200, 240, 400, 280)).toBe(3); // 正下方
    expect(radarDimensionIndex(6, 287, 190, 400, 280)).toBe(4); // 右下
    expect(radarDimensionIndex(6, 287, 90, 400, 280)).toBe(5); // 右上
    expect(radarDimensionIndex(6, undefined, 40, 400, 280)).toBeUndefined();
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
