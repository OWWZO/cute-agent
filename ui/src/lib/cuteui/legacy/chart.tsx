"use client";

import { useMemo } from "react";
import {
  CATEGORY_KEY,
  chartProps,
  chartRenderIssue,
  toCategoryRows,
  toPieRows,
  toScatterDatasets,
  toSpec,
  type ChartSpec,
} from "./chartData";
import {
  EChartsView,
  chartInk,
  chartPalette,
  type EChartsOption,
} from "../echarts-view";

/**
 * 图表渲染走自研 ECharts 层（原 OpenUI 官方图表已退役），
 * 模型侧契约仍是 Chart(type, data, x, series, ...)；数据清洗在 chartData。
 */
export function buildChartOption(spec: ChartSpec): EChartsOption {
  const palette = chartPalette();
  const ink = chartInk();
  const base: EChartsOption = {
    color: palette,
    textStyle: { color: ink.text },
    tooltip: { trigger: "item" },
  };
  const axisLabel = { color: ink.muted, fontSize: 11 };
  const splitLine = { lineStyle: { color: ink.grid } };

  if (spec.type === "pie" || spec.type === "donut" || spec.type === "radial") {
    const rows = toPieRows(spec);
    return {
      ...base,
      legend: { type: "scroll", bottom: 0, textStyle: { color: ink.muted, fontSize: 11, width: 96, overflow: "truncate", ellipsis: "…" } },
      series: [
        {
          type: "pie",
          radius: spec.type === "donut" ? ["42%", "66%"] : spec.type === "radial" ? ["24%", "66%"] : "62%",
          center: ["50%", "44%"],
          minAngle: 1.5,
          avoidLabelOverlap: true,
          data: rows.map((row) => ({ name: row.category, value: row.value })),
          labelLayout: { hideOverlap: true },
          labelLine: { length: 10, length2: 6 },
          label: {
            color: ink.muted,
            fontSize: 11,
            width: 110,
            overflow: "truncate",
            ellipsis: "…",
            formatter:
              spec.pieFormat === "percentage" ? "{b} {d}%" : "{b} {c}",
          },
          itemStyle: { borderColor: "transparent", borderWidth: 2 },
        },
      ],
    };
  }

  if (spec.type === "singleStackedBar" && spec.series.length > 1) {
    // 多数值列写法：每行一条横条、按列堆叠（如通过/失败）。
    const rows = toCategoryRows(spec);
    return {
      ...base,
      tooltip: { trigger: "item" },
      legend: { type: "scroll", bottom: 0, textStyle: { color: ink.muted, fontSize: 11, width: 96, overflow: "truncate", ellipsis: "…" } },
      grid: { left: 72, right: 16, top: 8, bottom: 36 },
      xAxis: { type: "value", axisLabel, splitLine },
      yAxis: {
        type: "category",
        inverse: true,
        data: rows.map((row) => String(row[CATEGORY_KEY] ?? "")),
        axisLabel,
        axisLine: { lineStyle: { color: ink.grid } },
      },
      series: spec.series.map((name, index) => ({
        type: "bar",
        name,
        stack: "total",
        barWidth: 22,
        data: rows.map((row) => row[name] ?? null),
        itemStyle: { color: palette[index % palette.length] },
        labelLayout: { hideOverlap: true },
        label: {
          show: true,
          color: "#fff",
          fontSize: 11,
          // 小段不塞字：占比不足 8% 只留色块，数值看 tooltip/图例。
          formatter: (params: { value: number; dataIndex: number }) => {
            const total = spec.series.reduce(
              (sum, key) => sum + (typeof rows[params.dataIndex]?.[key] === "number" ? (rows[params.dataIndex][key] as number) : 0),
              0,
            );
            return total > 0 && params.value / total >= 0.08 ? String(params.value) : "";
          },
        },
      })),
    };
  }

  if (spec.type === "singleStackedBar") {
    const rows = toPieRows(spec);
    return {
      ...base,
      tooltip: { trigger: "item" },
      legend: { type: "scroll", bottom: 0, textStyle: { color: ink.muted, fontSize: 11, width: 96, overflow: "truncate", ellipsis: "…" } },
      xAxis: { type: "value", show: false },
      yAxis: { type: "category", data: [""], show: false },
      grid: { left: 8, right: 8, top: 8, bottom: 36 },
      series: rows.map((row, index) => ({
        type: "bar",
        name: row.category,
        stack: "total",
        // 条厚与容器高解耦：模型给 height={280} 时不再是一整块色带。
        barWidth: 28,
        data: [row.value],
        itemStyle: { color: palette[index % palette.length] },
labelLayout: { hideOverlap: true },
        label: {
          show: true,
          color: "#fff",
          fontSize: 11,
          width: 96,
          overflow: "truncate",
          ellipsis: "…",
          // 小段只留色块+图例，不把类名挤进窄段。
          formatter:
            rows.reduce((sum, item) => sum + Math.max(0, item.value), 0) > 0 &&
            row.value / rows.reduce((sum, item) => sum + Math.max(0, item.value), 0) >= 0.1
              ? row.category
              : "",
        },
      })),
    };
  }

  if (spec.type === "scatter") {
    const datasets = toScatterDatasets(spec);
    return {
      ...base,
      legend: { type: "scroll", bottom: 0, textStyle: { color: ink.muted, fontSize: 11, width: 96, overflow: "truncate", ellipsis: "…" } },
      grid: { left: 48, right: 16, top: 24, bottom: 44 },
      xAxis: { type: "value", name: spec.x, nameTextStyle: axisLabel, axisLabel, splitLine },
      yAxis: { type: "value", name: spec.unit, nameTextStyle: axisLabel, axisLabel, splitLine },
      series: datasets.map((dataset, index) => ({
        type: "scatter",
        name: dataset.name,
        symbolSize: (value: number[]) =>
          typeof value[2] === "number" ? Math.max(8, Math.min(36, value[2])) : 10,
        data: dataset.data.map((point) =>
          point.z === undefined ? [point.x, point.y] : [point.x, point.y, point.z],
        ),
        itemStyle: { color: palette[index % palette.length], opacity: 0.85 },
      })),
    };
  }

  const rows = toCategoryRows(spec);
  const categories = rows.map((row) => String(row[CATEGORY_KEY] ?? ""));
  const horizontal = spec.type === "horizontalBar";
  const crowded =
    categories.length > 8 || categories.some((label) => label.length > 6);
  const categoryAxis = {
    type: "category",
    data: categories,
    axisLabel: {
      ...axisLabel,
      hideOverlap: true,
      width: horizontal ? 72 : 84,
      overflow: "truncate",
      ellipsis: "…",
      // 类别多/标签长时斜排，避免横轴文字互相压住。
      rotate: !horizontal && crowded ? 30 : 0,
    },
    axisLine: { lineStyle: { color: ink.grid } },
  };
  const valueAxis = {
    type: "value",
    name: spec.unit,
    nameTextStyle: axisLabel,
    axisLabel,
    splitLine,
  };
  const seriesType =
    spec.type === "line" || spec.type === "area" ? "line" : "bar";
  return {
    ...base,
    tooltip: { trigger: "axis" },
    legend:
      spec.series.length > 1
        ? { type: "scroll", bottom: 0, textStyle: { color: ink.muted, fontSize: 11, width: 96, overflow: "truncate", ellipsis: "…" } }
        : undefined,
    grid: { left: horizontal ? 88 : 48, right: 16, top: 24, bottom: spec.series.length > 1 ? 52 : crowded && !horizontal ? 52 : 32 },
    xAxis: horizontal ? valueAxis : { ...categoryAxis, name: spec.x, nameTextStyle: axisLabel },
    yAxis: horizontal ? { ...categoryAxis, inverse: true } : valueAxis,
    series: spec.series.map((name, index) => ({
      type: seriesType,
      name,
      data: rows.map((row) => row[name] ?? null),
      stack: spec.stacked ? "total" : undefined,
      smooth: false,
      showSymbol: spec.rows.length <= 16,
      symbolSize: 6,
      areaStyle:
        spec.type === "area" ? { opacity: spec.stacked ? 0.75 : 0.25 } : undefined,
      lineStyle: { width: 2 },
      itemStyle: { color: palette[index % palette.length], borderRadius: seriesType === "bar" ? [3, 3, 0, 0] : undefined },
      barMaxWidth: 36,
    })),
  };
}


/**
 * 点击 payload 统一带 row：分类图是整行对象，饼/环/径向/单堆叠是
 * { category, value }，模型用 e.row 不再拿到 undefined。
 */
export function chartClickPayload(
  spec: ChartSpec,
  params: { dataIndex?: number; seriesIndex?: number; seriesName?: string; value?: unknown },
): Record<string, unknown> | null {
  if (spec.type === "singleStackedBar" && spec.series.length > 1) {
    const rows = toCategoryRows(spec);
    const index = params.dataIndex ?? 0;
    const row = rows[index];
    if (!row) return null;
    const seriesName = params.seriesName ?? spec.series[params.seriesIndex ?? 0] ?? "";
    return {
      index,
      category: String(row[CATEGORY_KEY] ?? ""),
      seriesName,
      value: row[seriesName] ?? null,
      row,
    };
  }
  if (spec.type === "pie" || spec.type === "donut" || spec.type === "radial" || spec.type === "singleStackedBar") {
    const rows = toPieRows(spec);
    const index =
      spec.type === "singleStackedBar" ? (params.seriesIndex ?? 0) : (params.dataIndex ?? 0);
    const row = rows[index];
    return row ? { index, category: row.category, value: row.value, row } : null;
  }
  if (spec.type === "scatter") {
    const value = params.value as number[] | undefined;
    if (!value) return null;
    return {
      seriesIndex: params.seriesIndex ?? 0,
      pointIndex: params.dataIndex ?? 0,
      seriesName: params.seriesName ?? "",
      x: value[0],
      y: value[1],
      ...(typeof value[2] === "number" ? { z: value[2] } : {}),
    };
  }
  const rows = toCategoryRows(spec);
  const index = params.dataIndex ?? 0;
  const row = rows[index];
  return row ? { index, category: String(row[CATEGORY_KEY] ?? ""), row } : null;
}

export const Chart = {
  name: "Chart",
  props: chartProps,
  description:
    'Use one row-object data shape for bar, line, area, horizontalBar, radial, singleStackedBar, pie, donut, and scatter. Keep x and series keys the same when changing type. Every object key MUST be wrapped in double quotes, especially keys containing Chinese, digits, spaces or punctuation. x and series must copy data keys character for character, or omit series to auto-use numeric columns. radial, pie, and donut accept one numeric series; singleStackedBar accepts one numeric series (each row is a segment) or multiple numeric series (one stacked horizontal bar per row, stacked by series); scatter may use z as the bubble-size key. Use null for a missing data point. format may be number, currency, or percent.',
  component: function ChartView({ props }: { props: Parameters<typeof toSpec>[0] }) {
    return <ChartElement props={props} />;
  },
};

/** 纯 React 渲染体：JS 链路额外传入 onItem 接点击事件。 */
export function ChartElement({
  props,
  onItem,
}: {
  props: Parameters<typeof toSpec>[0];
  onItem?: (payload: Record<string, unknown>) => void;
}) {
  const spec = toSpec(props);
  const issue = chartRenderIssue(spec);
  const option = useMemo(() => (spec ? buildChartOption(spec) : null), [spec]);
  return (
    <figure className="iui-chart">
      {issue || !spec || !option ? (
        <div className="iui-chart-error" role="alert">
          {issue ?? "图表数据不足"}
        </div>
      ) : (
        <EChartsView
          option={option}
          height={spec.height}
          onClick={
            onItem
              ? (params) => {
                  const payload = chartClickPayload(spec, params);
                  if (payload) onItem(payload);
                }
              : undefined
          }
        />
      )}
    </figure>
  );
}
