import { RadarChart, ScatterChart } from '@openuidev/react-ui';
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
    for (const item of series) row[item.category] = item.values[index] ?? null;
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

const radar = (view: ChartView): ReactNode => (
  <RadarChart
    data={pickRows(view)}
    categoryKey={CATEGORY_KEY}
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
      data={datasets.map((dataset) => ({ name: dataset.name, data: dataset.points }))}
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
          ...(point.z === undefined ? {} : { z: point.z }),
        })
      }
    />
  );
};

/** 只为仍保留独立语义的雷达图，以及旧散点消息提供事件映射。 */
export const chartClickRenderers: Record<string, (view: ChartView) => ReactNode> = {
  RadarChart: radar,
  ScatterChart: scatter,
};

export const CHART_EVENT_NAMES = new Set(Object.keys(chartClickRenderers));

export const CHART_EVENT_HINT =
  '点击雷达数据项触发 onItemClick({ index, category, row })';
