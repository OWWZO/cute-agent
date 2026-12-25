import {
  AreaChartCondensed,
  BarChartCondensed,
  HorizontalBarChart,
  LineChartCondensed,
  RadarChart,
  RadialChart,
  ScatterChart,
} from '@openuidev/react-ui';
import type { ReactNode } from 'react';
import type { JsonValue } from '../protocol';
import type { ComponentView } from '../registry';

type ChartView = ComponentView<Record<string, unknown>>;
type SeriesItem = { category: string; values: Array<number | null> };
type CategoryRow = Record<string, string | number | null>;

const CATEGORY_KEY = 'category';

function seriesRows(labels: string[], series: SeriesItem[]): CategoryRow[] {
  return labels.map((label, index) => {
    const row: CategoryRow = { [CATEGORY_KEY]: label };
    for (const item of series) {
      row[item.category] = item.values[index] ?? null;
    }
    return row;
  });
}

function pickRows(view: ChartView): CategoryRow[] {
  return seriesRows(
    view.props.labels as string[],
    view.props.series as SeriesItem[],
  );
}

function rowPayload(row: CategoryRow, index: number): JsonValue {
  return {
    index,
    category: String(row[CATEGORY_KEY] ?? ''),
    row: row as unknown as JsonValue,
  };
}

const horizontalBar = (view: ChartView): ReactNode => (
  <HorizontalBarChart
    data={pickRows(view)}
    categoryKey={CATEGORY_KEY}
    variant={view.props.variant as 'grouped' | 'stacked' | undefined}
    xAxisLabel={view.props.xLabel as string | undefined}
    yAxisLabel={view.props.yLabel as string | undefined}
    isAnimationActive={false}
    onClick={(row, index) => view.on('onItemClick', rowPayload(row, index))}
  />
);

const scatter = ({ props, on }: ChartView): ReactNode => {
  const datasets = props.datasets as Array<{
    name: string;
    points: Array<{ x: number; y: number; z?: number }>;
  }>;
  return (
    <ScatterChart
      data={datasets.map((dataset) => ({
        name: dataset.name,
        data: dataset.points.map((point) => ({
          x: point.x,
          y: point.y,
          ...(point.z === undefined ? {} : { z: point.z }),
        })),
      }))}
      xAxisDataKey="x"
      yAxisDataKey="y"
      xAxisLabel={props.xLabel as string | undefined}
      yAxisLabel={props.yLabel as string | undefined}
      isAnimationActive={false}
      onClick={(point, datasetName, datasetIndex, pointIndex) =>
        on('onItemClick', {
          seriesIndex: datasetIndex,
          pointIndex,
          seriesName: datasetName,
          x: point.x,
          y: point.y,
          ...(point.z === undefined ? {} : { z: point.z as number }),
        })
      }
    />
  );
};

const radial = ({ props, on }: ChartView): ReactNode => {
  const labels = props.labels as string[];
  const values = props.values as number[];
  const data = labels.map((label, index) => ({
    category: label,
    value: typeof values[index] === 'number' ? values[index] : 0,
  }));
  return (
    <RadialChart
      data={data}
      categoryKey={CATEGORY_KEY}
      dataKey="value"
      isAnimationActive={false}
      onClick={(row, index) =>
        on('onItemClick', {
          index,
          category: row.category,
          value: row.value,
        })
      }
    />
  );
};

/** 图表单项点击：底层 @openuidev/react-ui 已提供 onClick，这里只负责转成沙箱事件。 */
export const chartClickRenderers: Record<string, (view: ChartView) => ReactNode> = {
  BarChart: (view) => (
    <BarChartCondensed
      data={pickRows(view)}
      categoryKey={CATEGORY_KEY}
      variant={view.props.variant as 'grouped' | 'stacked' | undefined}
      xAxisLabel={view.props.xLabel as string | undefined}
      yAxisLabel={view.props.yLabel as string | undefined}
      height={view.props.height as number | undefined}
      isAnimationActive={false}
      onClick={(row, index) => view.on('onItemClick', rowPayload(row, index))}
    />
  ),
  LineChart: (view) => (
    <LineChartCondensed
      data={pickRows(view)}
      categoryKey={CATEGORY_KEY}
      variant={view.props.variant as 'linear' | 'natural' | 'step' | undefined}
      xAxisLabel={view.props.xLabel as string | undefined}
      yAxisLabel={view.props.yLabel as string | undefined}
      height={view.props.height as number | undefined}
      isAnimationActive={false}
      onClick={(row, index) => view.on('onItemClick', rowPayload(row, index))}
    />
  ),
  AreaChart: (view) => (
    <AreaChartCondensed
      data={pickRows(view)}
      categoryKey={CATEGORY_KEY}
      variant={view.props.variant as 'linear' | 'natural' | 'step' | undefined}
      xAxisLabel={view.props.xLabel as string | undefined}
      yAxisLabel={view.props.yLabel as string | undefined}
      height={view.props.height as number | undefined}
      isAnimationActive={false}
      onClick={(row, index) => view.on('onItemClick', rowPayload(row, index))}
    />
  ),
  HorizontalBarChart: horizontalBar,
  RadarChart: (view) => (
    <RadarChart
      data={pickRows(view)}
      categoryKey={CATEGORY_KEY}
      isAnimationActive={false}
      onClick={(row, index) => view.on('onItemClick', rowPayload(row, index))}
    />
  ),
  RadialChart: radial,
  ScatterChart: scatter,
};

export const CHART_EVENT_NAMES = new Set(Object.keys(chartClickRenderers));

export const CHART_EVENT_HINT =
  '点击数据项触发 onItemClick：分类图 { index, category, row }，径向/饼图 { index, category, value }，散点 { seriesIndex, pointIndex, seriesName, x, y, z? }';
