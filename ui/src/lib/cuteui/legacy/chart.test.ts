import { describe, expect, it } from 'vitest';

import {
  CATEGORY_KEY,
  chartRenderIssue,
  parseChartNumber,
  toCategoryRows,
  toPieRows,
  toScatterDatasets,
  toSpec,
} from './chartData';

describe('parseChartNumber', () => {
  it('passes clean numbers and numeric strings through', () => {
    expect(parseChartNumber(12)).toBe(12);
    expect(parseChartNumber("12")).toBe(12);
    expect(parseChartNumber("-3.5")).toBe(-3.5);
  });

  it('strips thousand separators, spaces and percent signs', () => {
    expect(parseChartNumber("1,234.5")).toBe(1234.5);
    expect(parseChartNumber("45%")).toBe(45);
    expect(parseChartNumber("12 元")).toBe(12);
    expect(parseChartNumber(" 88 ")).toBe(88);
  });

  it('converts Chinese magnitude suffixes', () => {
    expect(parseChartNumber("12.4万")).toBe(124000);
    expect(parseChartNumber("1.2亿")).toBe(120000000);
    expect(parseChartNumber("12")).toBe(12);
  });

  it('normalizes full-width digits and punctuation', () => {
    expect(parseChartNumber("１２３")).toBe(123);
    expect(parseChartNumber("１，２３４")).toBe(1234);
  });

  it('falls back to zero for unparseable input without guessing', () => {
    expect(parseChartNumber("abc")).toBe(0);
    expect(parseChartNumber(null)).toBe(0);
    expect(parseChartNumber(undefined)).toBe(0);
    expect(parseChartNumber("１月")).toBe(0);
  });

  it('keeps non-finite numbers at zero', () => {
    expect(parseChartNumber(Number.NaN)).toBe(0);
    expect(parseChartNumber(Number.POSITIVE_INFINITY)).toBe(0);
  });
});

describe('toSpec series guard', () => {
  const data = [
    {
      month: "1月",
      营收: 120,
      成本: 80
    },
    {
      month: "2月",
      营收: 150,
      成本: 90
    },
  ];

  it('keeps explicit series that exist in the data', () => {
    const spec = toSpec({
      type: "bar",
      data,
      x: "month",
      series: ["营收"]
    } as never);
    expect(spec?.series).toEqual(["营收"]);
  });

  it('drops phantom series and keeps the real ones', () => {
    // 模型给 series 补了单位，data key 没有 —— 脏 key 剔除，真 key 保留。
    const spec = toSpec({
      type: "bar",
      data,
      x: "month",
      series: ["营收(元)", "成本"]
    } as never);
    expect(spec?.series).toEqual(["成本"]);
  });

  it('falls back to every number key when all explicit series are phantoms', () => {
    const spec = toSpec({
      type: "bar",
      data,
      x: "month",
      series: ["营收(元)", "成本(元)"]
    } as never);
    expect(spec?.series).toEqual(["营收", "成本"]);
  });

  it('defaults to number keys when series is omitted', () => {
    const spec = toSpec({
      type: "bar",
      data
    } as never);
    expect(spec?.series).toEqual(["营收", "成本"]);
    expect(spec?.x).toBe("month");
  });

  it('returns null for empty data', () => {
    expect(toSpec({
      type: "bar",
      data: []
    } as never)).toBeNull();
  });
});

describe('chartRenderIssue', () => {
  it('reports discarded Chinese keys instead of drawing an empty chart', () => {
    const spec = toSpec({
      type: 'bar',
      data: [{ '?': 180 }],
      x: '阶段',
      series: ['预算'],
    } as never);

    expect(chartRenderIssue(spec)).toContain('字段无法识别');
  });

  it('accepts a chart with a real series', () => {
    const spec = toSpec({
      type: 'bar',
      data: [{ 阶段: 'P1', 预算: 180 }],
      x: '阶段',
      series: ['预算'],
    } as never);

    expect(chartRenderIssue(spec)).toBeNull();
  });
});

describe('series auto-detection', () => {
  it('detects columns written as decorated numeric strings', () => {
    const spec = toSpec({
      type: 'bar',
      data: [{ 月份: '1月', 营收: '1,234', 备注: '持平' }],
    } as never);

    expect(spec?.series).toEqual(['营收']);
    expect(spec?.x).toBe('月份');
  });
});

describe('toCategoryRows', () => {
  const spec = toSpec({
    type: 'bar',
    data: [
      { 月份: '1月', 营收: '1,234', 成本: 80 },
      { 月份: '2月', 营收: '12.4万', 成本: '90' },
    ],
    x: '月份',
    series: ['营收', '成本'],
  } as never);

  it('cleans decorated values and keeps Chinese category labels', () => {
    expect(toCategoryRows(spec!)).toEqual([
      { [CATEGORY_KEY]: '1月', 营收: 1234, 成本: 80 },
      { [CATEGORY_KEY]: '2月', 营收: 124000, 成本: 90 },
    ]);
  });

  it('treats a missing series value as zero instead of dropping the row', () => {
    const sparse = toSpec({
      type: 'line',
      data: [{ 月份: '1月', 营收: 120 }, { 月份: '2月' }],
      x: '月份',
      series: ['营收'],
    } as never);

    expect(toCategoryRows(sparse!)).toEqual([
      { [CATEGORY_KEY]: '1月', 营收: 120 },
      { [CATEGORY_KEY]: '2月', 营收: 0 },
    ]);
  });
});

describe('toPieRows', () => {
  it('uses the first series and clamps negatives', () => {
    const spec = toSpec({
      type: 'donut',
      data: [
        { 渠道: '线上', 占比: '45%' },
        { 渠道: '线下', 占比: -5 },
      ],
      x: '渠道',
      series: ['占比'],
    } as never);

    expect(toPieRows(spec!)).toEqual([
      { category: '线上', value: 45 },
      { category: '线下', value: 0 },
    ]);
  });
});

describe('toScatterDatasets', () => {
  it('maps each series to a named dataset with cleaned points', () => {
    const spec = toSpec({
      type: 'scatter',
      data: [
        { 身高: '170', 体重: '60' },
        { 身高: 180, 体重: '75.5' },
      ],
      x: '身高',
      series: ['体重'],
    } as never);

    expect(toScatterDatasets(spec!)).toEqual([
      {
        name: '体重',
        data: [
          { x: 170, y: 60 },
          { x: 180, y: 75.5 },
        ],
      },
    ]);
  });

  it('preserves bubble size and omits rows with missing coordinates', () => {
    const spec = toSpec({
      type: 'scatter',
      data: [
        { x: 1, y: 2, size: 8 },
        { x: 2, y: null, size: 12 },
      ],
      x: 'x',
      series: ['y'],
      z: 'size',
    } as never);

    expect(toScatterDatasets(spec!)).toEqual([
      { name: 'y', data: [{ x: 1, y: 2, z: 8 }] },
    ]);
  });
});
