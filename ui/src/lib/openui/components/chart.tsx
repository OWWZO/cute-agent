"use client";

import { defineComponent } from "@openuidev/react-lang";
import {
  AreaChartCondensed,
  BarChartCondensed,
  HorizontalBarChart,
  LineChartCondensed,
  PieChart,
  RadialChart,
  ScatterChart,
  SingleStackedBar,
} from "@openuidev/react-ui";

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

const PALETTE = Array.from({ length: 6 }, (_, i) => `var(--iui-chart-${i + 1})`);

/**
 * 渲染交给官方图表组件，模型侧契约仍然是 `Chart(type, data, x, series, ...)`。
 * 数值清洗、series 纠偏、中文键兜底都在 chartData 里先做完，官方组件只收干净数字。
 */
function ChartBody({
  spec,
  onItem,
}: {
  spec: ChartSpec;
  onItem?: (payload: Record<string, unknown>) => void;
}) {
  const common = {
    customPalette: PALETTE,
    height: spec.height,
    // 流式渲染时不要重放入场动画，和官方 GenUI 的用法一致。
    isAnimationActive: false,
  };

  if (spec.type === "pie" || spec.type === "donut") {
    return (
      <PieChart
        data={toPieRows(spec)}
        categoryKey="category"
        dataKey="value"
        variant={spec.type}
        format={spec.pieFormat}
        legend
        {...common}
        onClick={
          onItem
            ? (row, index) =>
                onItem({ index, category: row.category, value: row.value })
            : undefined
        }
      />
    );
  }

  if (spec.type === "scatter") {
    return (
      <ScatterChart
        data={toScatterDatasets(spec)}
        xAxisDataKey="x"
        yAxisDataKey="y"
        xAxisLabel={spec.x}
        yAxisLabel={spec.unit}
        legend
        {...common}
        onClick={
          onItem
            ? (point, datasetName, datasetIndex, pointIndex) =>
                onItem({
                  seriesIndex: datasetIndex,
                  pointIndex,
                  seriesName: datasetName,
                  x: point.x,
                  y: point.y,
                  ...(typeof point.z === "number" ? { z: point.z } : {}),
                })
            : undefined
        }
      />
    );
  }

  const data = toCategoryRows(spec);
  if (spec.type === "radial") {
    return (
      <RadialChart
        data={toPieRows(spec)}
        categoryKey="category"
        dataKey="value"
        {...common}
        onClick={
          onItem
            ? (row, index) =>
                onItem({ index, category: row.category, value: row.value })
            : undefined
        }
      />
    );
  }
  if (spec.type === "singleStackedBar") {
    return (
      <SingleStackedBar
        data={toPieRows(spec)}
        categoryKey="category"
        dataKey="value"
        customPalette={PALETTE}
        isAnimationActive={false}
      />
    );
  }
  if (spec.type === "horizontalBar") {
    return (
      <HorizontalBarChart
        data={data}
        categoryKey={CATEGORY_KEY}
        variant={spec.stacked ? "stacked" : "grouped"}
        xAxisLabel={spec.x}
        yAxisLabel={spec.unit}
        {...common}
        onClick={
          onItem
            ? (row, index) =>
                onItem({
                  index,
                  category: String(row[CATEGORY_KEY] ?? ""),
                  row,
                })
            : undefined
        }
      />
    );
  }
  if (spec.type === "bar") {
    return (
      <BarChartCondensed
        data={data}
        categoryKey={CATEGORY_KEY}
        variant={spec.stacked ? "stacked" : "grouped"}
        xAxisLabel={spec.x}
        yAxisLabel={spec.unit}
        {...common}
        onClick={
          onItem
            ? (row, index) =>
                onItem({
                  index,
                  category: String(row[CATEGORY_KEY] ?? ""),
                  row,
                })
            : undefined
        }
      />
    );
  }
  if (spec.type === "line") {
    return (
      <LineChartCondensed
        data={data}
        categoryKey={CATEGORY_KEY}
        variant="linear"
        // 和旧版一致：点少时画点，点多时只保留悬停提示，避免糊成一条珠链。
        showDots={spec.rows.length <= 16}
        xAxisLabel={spec.x}
        yAxisLabel={spec.unit}
        {...common}
        onClick={
          onItem
            ? (row, index) =>
                onItem({
                  index,
                  category: String(row[CATEGORY_KEY] ?? ""),
                  row,
                })
            : undefined
        }
      />
    );
  }
  return (
    <AreaChartCondensed
      data={data}
      categoryKey={CATEGORY_KEY}
      variant="linear"
      stacked={spec.stacked}
      xAxisLabel={spec.x}
      yAxisLabel={spec.unit}
      {...common}
      onClick={
        onItem
          ? (row, index) =>
              onItem({
                index,
                category: String(row[CATEGORY_KEY] ?? ""),
                row,
              })
          : undefined
      }
    />
  );
}

export const Chart = defineComponent({
  name: "Chart",
  props: chartProps,
  description: 'Use one row-object data shape for bar, line, area, horizontalBar, radial, singleStackedBar, pie, donut, and scatter. Keep x and series keys the same when changing type. Every object key MUST be wrapped in double quotes, especially keys containing Chinese, digits, spaces or punctuation. x and series must copy data keys character for character, or omit series to auto-use numeric columns. radial, singleStackedBar, pie, and donut accept one numeric series; scatter may use z as the bubble-size key. Use null for a missing data point. format may be number, currency, or percent.',
  component: function ChartView({ props }) {
    return <ChartElement props={props} />;
  },
});

/** 纯 React 渲染体：旧 DSL 与 JS 链路共用，JS 链路额外传入 onItem 接点击事件。 */
export function ChartElement({
  props,
  onItem,
}: {
  props: Parameters<typeof toSpec>[0];
  onItem?: (payload: Record<string, unknown>) => void;
}) {
  const spec = toSpec(props);
  const issue = chartRenderIssue(spec);
  return (
    <figure className="iui-chart">
      {issue ? (
        <div className="iui-chart-error" role="alert">
          {issue}
        </div>
      ) : (
        spec && <ChartBody spec={spec} onItem={onItem} />
      )}
    </figure>
  );
}
