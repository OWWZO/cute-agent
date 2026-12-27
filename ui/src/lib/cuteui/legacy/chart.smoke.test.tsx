import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import { buildChartOption, Chart, chartClickPayload } from "./chart";
import { toSpec } from "./chartData";

const component = (Chart as unknown as {
  component: (input: { props: unknown }) => React.ReactElement;
}).component;

const render = (props: unknown) => renderToStaticMarkup(component({ props }));

describe("Chart renderer smoke", () => {
  const data = [
    { 月份: "1月", 营收: "1,234", 成本: 80 },
    { 月份: "2月", 营收: "12.4万", 成本: 90 },
  ];

  it.each(["bar", "line", "area", "pie", "donut"])("mounts %s", (type) => {
    const html = render({ type, data, x: "月份", series: ["营收", "成本"], height: 240 });
    expect(html).toContain("iui-chart");
  });

  it.each(["horizontalBar", "radial", "singleStackedBar"])("mounts %s from the shared row data", (type) => {
    const html = render({ type, data, x: "月份", series: ["营收"], height: 240 });
    expect(html).toContain("iui-chart");
  });

  it("mounts scatter", () => {
    const html = render({
      type: "scatter",
      data: [{ 身高: 170, 体重: 60 }],
      x: "身高",
      series: ["体重"],
    });
    expect(html).toContain("iui-chart");
  });

  it("keeps singleStackedBar thickness fixed instead of filling the container height", () => {
    const spec = toSpec({
      type: "singleStackedBar",
      data: [
        { 季度: "Q1", 数值: 10 },
        { 季度: "Q2", 数值: 20 },
        { 季度: "Q3", 数值: 30 },
        { 季度: "Q4", 数值: 40 },
      ],
      x: "季度",
      series: ["数值"],
      height: 280,
    });
    expect(spec).not.toBeNull();
    const option = buildChartOption(spec!) as { series: Array<{ barWidth?: number }> };
    expect(option.series).toHaveLength(4);
    expect(option.series.every((item) => item.barWidth === 28)).toBe(true);
  });

  it("includes row in pie-family and singleStackedBar click payloads", () => {
    const stacked = toSpec({
      type: "singleStackedBar",
      data: [
        { 季度: "Q1", 数值: 10 },
        { 季度: "Q2", 数值: 20 },
      ],
      x: "季度",
      series: ["数值"],
      height: 280,
    });
    expect(chartClickPayload(stacked!, { seriesIndex: 1 })).toEqual({
      index: 1,
      category: "Q2",
      value: 20,
      row: { category: "Q2", value: 20 },
    });
    const pie = toSpec({
      type: "pie",
      data: [{ 类别: "甲", 金额: 3 }],
      x: "类别",
      series: ["金额"],
    });
    expect(chartClickPayload(pie!, { dataIndex: 0 })).toEqual({
      index: 0,
      category: "甲",
      value: 3,
      row: { category: "甲", value: 3 },
    });
  });

  it("shows the error box instead of an empty chart", () => {
    const html = render({ type: "bar", data: [{ "?": 180 }], x: "阶段", series: ["预算"] });
    expect(html).toContain("字段无法识别");
  });
});
