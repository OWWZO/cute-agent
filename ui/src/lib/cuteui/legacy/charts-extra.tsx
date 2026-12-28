"use client";

import { useMemo } from "react";
import { z } from "zod/v4";
import { isNumericLike, parseChartNumber } from "./chartData";
import {
  EChartsView,
  chartInk,
  chartPalette,
  type EChartsOption,
} from "../echarts-view";

/** 特殊图表自研 ECharts 渲染（原 OpenUI 官方 Heatmap/Funnel/Calendar/Mini 已退役），契约不变。 */
const rowSchema = z.record(z.string(), z.union([z.string(), z.number()]));
const rowsSchema = z.array(rowSchema);

function cleanRows(rows: Record<string, string | number>[], textKeys: string[]) {
  return rows.map((row) => {
    const out: Record<string, string | number> = {};
    for (const [key, value] of Object.entries(row)) {
      out[key] = textKeys.includes(key)
        ? String(value ?? "")
        : isNumericLike(value)
          ? parseChartNumber(value)
          : value;
    }
    return out;
  });
}

const DATA_NOTE =
  "Every object key MUST be wrapped in double quotes, especially Chinese keys. Every value MUST be a bare number (never \"1,234\" or \"45%\").";

function HeatmapView({ props }: { props: z.infer<typeof heatmapProps> }) {
  const option = useMemo<EChartsOption>(() => {
    const rows = cleanRows(props.data, [props.categoryKey]);
    const columns = rows.map((row) => String(row[props.categoryKey] ?? ""));
    const rowKeys = [...new Set(rows.flatMap((row) => Object.keys(row)))].filter(
      (key) => key !== props.categoryKey,
    );
    const cells: Array<[number, number, number]> = [];
    let min = Infinity;
    let max = -Infinity;
    rowKeys.forEach((key, y) => {
      rows.forEach((row, x) => {
        const value = typeof row[key] === "number" ? (row[key] as number) : 0;
        cells.push([x, y, value]);
        min = Math.min(min, value);
        max = Math.max(max, value);
      });
    });
    const ink = chartInk();
    const palette = chartPalette();
    return {
      textStyle: { color: ink.text },
      tooltip: { position: "top" },
      grid: { left: 72, right: 16, top: 16, bottom: props.legend === false ? 32 : 64 },
      xAxis: {
        type: "category",
        data: columns,
        splitArea: { show: true },
        axisLabel: { color: ink.muted, fontSize: 11, width: 64, overflow: "truncate", ellipsis: "…", hideOverlap: true },
      },
      yAxis: {
        type: "category",
        data: rowKeys,
        inverse: true,
        splitArea: { show: true },
        axisLabel: { color: ink.muted, fontSize: 11, width: 64, overflow: "truncate", ellipsis: "…", hideOverlap: true },
      },
      visualMap: {
        min: Number.isFinite(min) ? min : 0,
        max: Number.isFinite(max) ? max : 1,
        calculable: false,
        show: props.legend !== false,
        orient: "horizontal",
        left: "center",
        bottom: 0,
        textStyle: { color: ink.muted, fontSize: 11 },
        inRange: {
          color:
            props.rampMode === "diverging"
              ? [palette[4], "#f5f5f7", palette[0]]
              : ["#eef4fb", palette[0]],
        },
      },
      series: [
        {
          type: "heatmap",
          data: cells,
          label: { show: props.showCellLabels === true, fontSize: 11 },
          itemStyle: { borderColor: "transparent", borderWidth: 2, borderRadius: 3 },
        },
      ],
    };
  }, [props]);
  return <EChartsView option={option} height={props.height ?? 260} />;
}

const heatmapProps = z.object({
  data: rowsSchema,
  categoryKey: z.string(),
  rampMode: z.enum(["sequential", "diverging"]).optional(),
  showCellLabels: z.boolean().optional(),
  legend: z.boolean().optional(),
  height: z.number().optional(),
});

export const HeatmapChartView = {
  name: "HeatmapChart",
  props: heatmapProps,
  description: `Grid of values: categoryKey names the COLUMN label, every other key becomes a ROW. Use for hour×day, region×month or any matrix. ${DATA_NOTE}`,
  component: HeatmapView,
};

const funnelProps = z.object({
  data: rowsSchema,
  categoryKey: z.string(),
  dataKey: z.string(),
  orientation: z.enum(["horizontal", "vertical"]).optional(),
  showPercentage: z.boolean().optional(),
  height: z.number().optional(),
});

function formatFunnelValue(value: number): string {
  if (Math.abs(value) >= 10000) {
    const wan = value / 10000;
    return `${Number.isInteger(wan) ? wan : wan.toFixed(1)}万`;
  }
  return String(value);
}

/** 阶段多时按每段至少 46px 撑高，标签才不会挤成一团（模型给的 height 是下限）。 */
export function funnelChartHeight(props: z.infer<typeof funnelProps>): number {
  const stages = Math.max(1, props.data.length);
  const requested = props.height ?? 260;
  const needed = props.orientation === "horizontal" ? 240 : stages * 46 + 32;
  return Math.min(560, Math.max(requested, needed));
}

export function buildFunnelOption(props: z.infer<typeof funnelProps>): EChartsOption {
  const rows = cleanRows(props.data, [props.categoryKey]);
  const ink = chartInk();
  const first = typeof rows[0]?.[props.dataKey] === "number" ? (rows[0][props.dataKey] as number) : 0;
  const horizontal = props.orientation === "horizontal";
  return {
    color: chartPalette(),
    textStyle: { color: ink.text },
    tooltip: { trigger: "item" },
    series: [
      {
        type: "funnel",
        orient: props.orientation ?? "vertical",
        // 标签外置 + minSize：数据悬殊（48万→3120）时末段不缩成尖，
        // 标签锚点不塌到一起；hideOverlap 兜底避让，超长截断。
        left: horizontal ? "4%" : "4%",
        width: horizontal ? "92%" : "46%",
        top: 16,
        bottom: horizontal ? 48 : 16,
        sort: "descending",
        gap: 3,
        minSize: "16%",
        maxSize: "100%",
        labelLayout: { hideOverlap: true },
        label: {
          show: true,
          position: horizontal ? "bottom" : "right",
          color: ink.text,
          fontSize: 12,
          width: horizontal ? 132 : 168,
          overflow: "break",
          ellipsis: "…",
          formatter: (params: { name: string; value: number }) => {
            const valueText =
              props.showPercentage && first > 0
                ? `${formatFunnelValue(params.value)} (${((params.value / first) * 100).toFixed(1)}%)`
                : formatFunnelValue(params.value);
            // 横向标签锚点窄，名称与数值分两行，避免省略号截断数值
            return horizontal ? `${params.name}\n${valueText}` : `${params.name} ${valueText}`;
          },
        },
        data: rows.map((row) => ({
          name: String(row[props.categoryKey] ?? ""),
          value: typeof row[props.dataKey] === "number" ? row[props.dataKey] : 0,
        })),
      },
    ],
  };
}

function FunnelView({ props }: { props: z.infer<typeof funnelProps> }) {
  const option = useMemo<EChartsOption>(() => buildFunnelOption(props), [props]);
  return <EChartsView option={option} height={funnelChartHeight(props)} />;
}

export const FunnelChartView = {
  name: "FunnelChart",
  props: funnelProps,
  description: `Funnel stages, widest first: categoryKey is the stage name, dataKey the count. ${DATA_NOTE}`,
  component: FunnelView,
};

const calendarProps = z.object({
  data: z.array(
    z.object({
      date: z.string(),
      value: z.union([z.string(), z.number(), z.null()]),
    }),
  ),
  range: z.enum(["6m", "12m"]).optional(),
  height: z.number().optional(),
});

function CalendarView({ props }: { props: z.infer<typeof calendarProps> }) {
  const option = useMemo<EChartsOption>(() => {
    const points = props.data
      .map((item) => ({
        date: item.date,
        value:
          item.value === null || item.value === ""
            ? null
            : isNumericLike(item.value)
              ? parseChartNumber(item.value)
              : null,
      }))
      .filter((item) => /^\d{4}-\d{2}-\d{2}$/.test(item.date));
    const dates = points.map((item) => item.date).sort();
    const end = dates[dates.length - 1] ?? new Date().toISOString().slice(0, 10);
    const requestedMonths = props.range === "6m" ? 6 : 12;
    // 数据只覆盖几周时不要硬撑 12 个月空白：范围收缩到数据实际跨度（至少 3 个月）。
    const firstDate = dates[0] ? new Date(`${dates[0]}T00:00:00`) : null;
    const spanMonths = firstDate
      ? (new Date(`${end}T00:00:00`).getFullYear() - firstDate.getFullYear()) * 12 +
        (new Date(`${end}T00:00:00`).getMonth() - firstDate.getMonth()) +
        1
      : requestedMonths;
    const months = Math.min(requestedMonths, Math.max(3, spanMonths));
    const endDate = new Date(`${end}T00:00:00`);
    const startDate = new Date(endDate);
    startDate.setMonth(startDate.getMonth() - months + 1);
    startDate.setDate(1);
    const start = startDate.toISOString().slice(0, 10);
    const max = Math.max(1, ...points.map((item) => item.value ?? 0));
    const ink = chartInk();
    const palette = chartPalette();
    return {
      textStyle: { color: ink.text },
      tooltip: { position: "top" },
      visualMap: {
        min: 0,
        max,
        show: false,
        inRange: { color: ["#eef0f2", palette[1]] },
      },
      calendar: {
        range: [start, end],
        cellSize: ["auto", 13],
        left: 36,
        right: 16,
        top: 32,
        bottom: 8,
        itemStyle: { borderColor: "transparent", borderWidth: 2, color: "#eef0f2" },
        splitLine: { show: false },
        yearLabel: { show: false },
        monthLabel: { color: ink.muted, fontSize: 11 },
        dayLabel: { color: ink.muted, fontSize: 10, firstDay: 1 },
      },
      series: [
        {
          type: "heatmap",
          coordinateSystem: "calendar",
          data: points.map((item) => [item.date, item.value ?? 0]),
          itemStyle: { borderRadius: 2 },
        },
      ],
    };
  }, [props]);
  return <EChartsView option={option} height={props.height ?? 180} />;
}

export const CalendarHeatmapView = {
  name: "CalendarHeatmap",
  props: calendarProps,
  description:
    'GitHub-style activity calendar. data is one {date: "YYYY-MM-DD", value} per day; days not listed count as 0.',
  component: CalendarView,
};

const miniDataSchema = z.array(
  z.union([
    z.union([z.string(), z.number(), z.null()]),
    z.object({ value: z.union([z.string(), z.number(), z.null()]), label: z.string().optional() }),
  ]),
);

function cleanMiniData(
  data: z.infer<typeof miniDataSchema>,
): Array<{ value: number | null; label?: string }> {
  return data.map((item) => {
    const isRecord = typeof item === "object" && item !== null && !Array.isArray(item);
    const raw = isRecord ? item.value : item;
    const value =
      raw === null || raw === "" ? null : isNumericLike(raw) ? parseChartNumber(raw) : null;
    return isRecord ? { value, label: item.label } : { value };
  });
}

const sparklineProps = z.object({
  type: z.enum(["bar", "line", "area"]),
  data: miniDataSchema,
  size: z.number().optional(),
  curve: z.enum(["linear", "natural", "step"]).optional(),
});

function SparklineView({ props }: { props: z.infer<typeof sparklineProps> }) {
  const data = cleanMiniData(props.data);
  const size = props.size ?? 96;
  const option = useMemo<EChartsOption>(() => {
    const palette = chartPalette();
    const isBar = props.type === "bar";
    return {
      color: palette,
      grid: { left: 2, right: 2, top: 4, bottom: 2 },
      xAxis: { type: "category", show: false, data: data.map((d, i) => d.label ?? String(i)) },
      yAxis: { type: "value", show: false },
      tooltip: { trigger: "axis" },
      series: [
        {
          type: isBar ? "bar" : "line",
          data: data.map((d) => d.value),
          smooth: props.curve === "natural",
          step: props.curve === "step" ? "middle" : undefined,
          showSymbol: false,
          areaStyle: props.type === "area" ? { opacity: 0.25 } : undefined,
          lineStyle: { width: 2 },
          itemStyle: { color: palette[0], borderRadius: isBar ? [2, 2, 0, 0] : undefined },
          barMaxWidth: 14,
        },
      ],
    };
    // data 每次渲染重算但内容由 props 决定
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [props.type, props.curve, JSON.stringify(data)]);
  return (
    <div style={{ width: size, maxWidth: "100%" }}>
      <EChartsView option={option} height={Math.round(size * 0.42)} />
    </div>
  );
}

export const Sparkline = {
  name: "Sparkline",
  props: sparklineProps,
  description:
    "Mini chart for a KPI card; data is a plain array of numbers in order, e.g. [12, 18, 9]. type selects bar, line, or area. curve is for line and area.",
  component: SparklineView,
};

export const extraChartComponents = [
  HeatmapChartView,
  FunnelChartView,
  CalendarHeatmapView,
  Sparkline,
];
