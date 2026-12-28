import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import { buildChartOption, Chart, chartClickPayload } from "./chart";
import { chartRenderIssue, toSpec } from "./chartData";
import { buildFunnelOption, funnelChartHeight } from "./charts-extra";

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

  it("renders multi-series singleStackedBar as stacked bars per row (R6 真实形状)", () => {
    // 2026-12-27 登录态 R6 模型真实写法：多列堆叠，旧校验整图报错成空框。
    const spec = toSpec({
      type: "singleStackedBar",
      data: [
        { 实验: "算法实验", 通过数: 4, 失败数: 1 },
        { 实验: "语法实验", 通过数: 3, 失败数: 2 },
        { 实验: "数据结构", 通过数: 2, 失败数: 3 },
        { 实验: "操作系统", 通过数: 5, 失败数: 0 },
      ],
      x: "实验",
      series: ["通过数", "失败数"],
      height: 220,
    });
    expect(spec).not.toBeNull();
    expect(chartRenderIssue(spec)).toBeNull();
    const option = buildChartOption(spec!) as {
      yAxis: { data: string[] };
      series: Array<{ name: string; stack?: string; barWidth?: number; data: unknown[] }>;
    };
    expect(option.yAxis.data).toEqual(["算法实验", "语法实验", "数据结构", "操作系统"]);
    expect(option.series.map((s) => s.name)).toEqual(["通过数", "失败数"]);
    expect(option.series.every((s) => s.stack === "total" && s.barWidth === 22)).toBe(true);
    expect(option.series[0].data).toEqual([4, 3, 2, 5]);
    expect(option.series[1].data).toEqual([1, 2, 3, 0]);
    expect(
      chartClickPayload(spec!, { dataIndex: 1, seriesIndex: 1, seriesName: "失败数" }),
    ).toMatchObject({ index: 1, category: "语法实验", seriesName: "失败数", value: 2 });
    const html = render({
      type: "singleStackedBar",
      data: [{ 实验: "算法实验", 通过数: 4, 失败数: 1 }],
      x: "实验",
      series: ["通过数", "失败数"],
    });
    expect(html).not.toContain("iui-chart-error");
  });

  it("keeps funnel labels apart when stage values differ by orders of magnitude", () => {
    const props = {
      data: [
        { 阶段: "访问", 人数: 480000 },
        { 阶段: "注册", 人数: 96000 },
        { 阶段: "完成注册", 人数: 21000 },
        { 阶段: "首次支付", 人数: 6400 },
        { 阶段: "复购", 人数: 3120 },
      ],
      categoryKey: "阶段",
      dataKey: "人数",
      showPercentage: true,
      height: 200,
    };
    const option = buildFunnelOption(props) as {
      series: Array<{
        minSize?: string;
        labelLayout?: { hideOverlap?: boolean };
        label?: { width?: number; overflow?: string; formatter?: (p: { name: string; value: number }) => string };
      }>;
    };
    expect(option.series[0].minSize).toBe("16%");
    expect(option.series[0].labelLayout?.hideOverlap).toBe(true);
    expect(option.series[0].label?.overflow).toBe("break");
    expect(option.series[0].label?.formatter?.({ name: "复购", value: 3120 })).toBe("复购 3120 (0.7%)");
    expect(option.series[0].label?.formatter?.({ name: "访问", value: 480000 })).toBe("访问 48万 (100.0%)");
    // 5 段至少 5*46+32 高，模型给的 200 不够时撑高防标签挤压。
    const horizontal = buildFunnelOption({ ...props, orientation: "horizontal" }) as typeof option;
    expect(horizontal.series[0].label?.formatter?.({ name: "访问", value: 480000 })).toContain("\n48");
    expect(horizontal.series[0].label?.formatter?.({ name: "访问", value: 480000 })).not.toContain("480,000");
    expect(funnelChartHeight(props)).toBe(262);
  });

  it("avoids pie label overlap and rotates crowded category labels", () => {
    const pie = toSpec({
      type: "pie",
      data: [
        { 类别: "甲", 金额: 100 },
        { 类别: "乙", 金额: 2 },
        { 类别: "丙", 金额: 1 },
      ],
      x: "类别",
      series: ["金额"],
    });
    const pieOption = buildChartOption(pie!) as {
      series: Array<{ avoidLabelOverlap?: boolean; labelLayout?: { hideOverlap?: boolean } }>;
    };
    expect(pieOption.series[0].avoidLabelOverlap).toBe(true);
    expect(pieOption.series[0].labelLayout?.hideOverlap).toBe(true);

    const bar = toSpec({
      type: "bar",
      data: Array.from({ length: 10 }, (_, i) => ({ 月份: `2026年${i + 1}月`, 营收: i + 1 })),
      x: "月份",
      series: ["营收"],
    });
    const barOption = buildChartOption(bar!) as {
      xAxis: { axisLabel: { rotate?: number; hideOverlap?: boolean } };
    };
    expect(barOption.xAxis.axisLabel.rotate).toBe(30);
    expect(barOption.xAxis.axisLabel.hideOverlap).toBe(true);
  });
  it("shows the error box instead of an empty chart", () => {
    const html = render({ type: "bar", data: [{ "?": 180 }], x: "阶段", series: ["预算"] });
    expect(html).toContain("字段无法识别");
  });
});
