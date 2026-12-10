"use client";

import { defineComponent } from "@openuidev/react-lang";
import {
  CalendarHeatmap,
  FunnelChart,
  HeatmapChart,
  MiniAreaChart,
  MiniBarChart,
  MiniLineChart,
} from "@openuidev/react-ui";
import { z } from "zod/v4";

import { isNumericLike, parseChartNumber } from "./chartData";

const rowSchema = z.record(z.string(), z.union([z.string(), z.number()]));
const rowsSchema = z.array(rowSchema);

/** 官方行数据图表都吃同一份 rows；这里只做"把给人看的数字变成数字"。 */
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

export const HeatmapChartView = defineComponent({
  name: "HeatmapChart",
  props: z.object({
    data: rowsSchema,
    categoryKey: z.string(),
    rampMode: z.enum(["sequential", "diverging"]).optional(),
    showCellLabels: z.boolean().optional(),
    legend: z.boolean().optional(),
    height: z.number().optional(),
  }),
  description: `Grid of values: categoryKey names the COLUMN label, every other key becomes a ROW. Use for hour×day, region×month or any matrix. ${DATA_NOTE}`,
  component: ({ props }) => (
    <HeatmapChart
      data={cleanRows(props.data, [props.categoryKey])}
      categoryKey={props.categoryKey}
      rampMode={props.rampMode}
      showCellLabels={props.showCellLabels}
      legend={props.legend}
      height={props.height ?? 260}
      isAnimationActive={false}
    />
  ),
});

export const FunnelChartView = defineComponent({
  name: "FunnelChart",
  props: z.object({
    data: rowsSchema,
    categoryKey: z.string(),
    dataKey: z.string(),
    orientation: z.enum(["horizontal", "vertical"]).optional(),
    showPercentage: z.boolean().optional(),
    height: z.number().optional(),
  }),
  description: `Funnel stages, widest first: categoryKey is the stage name, dataKey the count. ${DATA_NOTE}`,
  component: ({ props }) => (
    <FunnelChart
      data={cleanRows(props.data, [props.categoryKey])}
      categoryKey={props.categoryKey}
      dataKey={props.dataKey}
      orientation={props.orientation}
      showPercentage={props.showPercentage}
      height={props.height ?? 260}
      isAnimationActive={false}
    />
  ),
});

export const CalendarHeatmapView = defineComponent({
  name: "CalendarHeatmap",
  props: z.object({
    data: z.array(
      z.object({
        date: z.string(),
        value: z.union([z.string(), z.number(), z.null()]),
      }),
    ),
    range: z.enum(["6m", "12m"]).optional(),
    height: z.number().optional(),
  }),
  description: `GitHub-style activity calendar. data is one {date: "YYYY-MM-DD", value} per day; days not listed count as 0.`,
  component: ({ props }) => (
    <CalendarHeatmap
      data={props.data.map((item) => ({
        date: item.date,
        value:
          item.value === null || item.value === ""
            ? null
            : isNumericLike(item.value)
              ? parseChartNumber(item.value)
              : null,
      }))}
      range={props.range}
      height={props.height}
      isAnimationActive={false}
    />
  ),
});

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

const MINI_NOTE = "data is a plain array of numbers in order, e.g. [12, 18, 9].";

export const MiniBarChartView = defineComponent({
  name: "MiniBarChart",
  props: z.object({ data: miniDataSchema, size: z.number().optional() }),
  description: `Tiny bar chart for a KPI card. ${MINI_NOTE}`,
  component: ({ props }) => (
    <MiniBarChart data={cleanMiniData(props.data)} size={props.size ?? 96} isAnimationActive={false} />
  ),
});

export const MiniLineChartView = defineComponent({
  name: "MiniLineChart",
  props: z.object({
    data: miniDataSchema,
    size: z.number().optional(),
    variant: z.enum(["linear", "natural", "step"]).optional(),
  }),
  description: `Tiny trend line for a KPI card. ${MINI_NOTE}`,
  component: ({ props }) => (
    <MiniLineChart
      data={cleanMiniData(props.data)}
      size={props.size ?? 96}
      variant={props.variant}
      isAnimationActive={false}
    />
  ),
});

export const MiniAreaChartView = defineComponent({
  name: "MiniAreaChart",
  props: z.object({
    data: miniDataSchema,
    size: z.number().optional(),
    variant: z.enum(["linear", "natural", "step"]).optional(),
  }),
  description: `Tiny filled trend for a KPI card. ${MINI_NOTE}`,
  component: ({ props }) => (
    <MiniAreaChart
      data={cleanMiniData(props.data)}
      size={props.size ?? 96}
      variant={props.variant}
      isAnimationActive={false}
    />
  ),
});

export const extraChartComponents = [
  HeatmapChartView,
  FunnelChartView,
  CalendarHeatmapView,
  MiniBarChartView,
  MiniLineChartView,
  MiniAreaChartView,
];
