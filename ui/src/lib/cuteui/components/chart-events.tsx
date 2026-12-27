import { useMemo, type ReactNode } from 'react';
import type { JsonValue } from '../protocol';
import type { ComponentView } from '../registry';
import {
  EChartsView,
  chartInk,
  chartPalette,
  type EChartsOption,
} from '../echarts-view';

type ChartView = ComponentView<Record<string, unknown>>;
type SeriesItem = { category: string; values: Array<number | null> };
/**
 * 雷达图 ECharts 的 dataIndex 是 series 下标（点中哪条多边形），不是维度
 * 下标；旧契约把它当维度 index，category/row 全错位。契约改为：
 * index = series 下标，category = series 名，row = 该 series 的
 * { category, [维度名]: 值 } 对象。series 名缺失时回退到同下标维度名，
 * 避免 category 变成 undefined 显示出来。
 */
export function radarClickPayload(
  labels: string[],
  series: SeriesItem[],
  seriesIndex: number,
): JsonValue | null {
  const item = series[seriesIndex];
  if (!item) return null;
  const category = item.category || labels[seriesIndex] || '';
  const row: Record<string, string | number | null> = { category };
  labels.forEach((label, i) => {
    row[label] = item.values[i] ?? null;
  });
  return { index: seriesIndex, category, row: row as unknown as JsonValue };
}

export function scatterClickPayload(params: {
  seriesIndex?: number;
  dataIndex?: number;
  seriesName?: string;
  value?: unknown;
}): JsonValue | null {
  const value = params.value as number[] | undefined;
  if (!value) return null;
  return {
    seriesIndex: params.seriesIndex ?? 0,
    pointIndex: params.dataIndex ?? 0,
    seriesName: params.seriesName ?? '',
    x: value[0],
    y: value[1],
    ...(typeof value[2] === 'number' ? { z: value[2] } : {}),
  };
}

function RadarView({ view }: { view: ChartView }) {
  const labels = view.props.labels as string[];
  const series = view.props.series as SeriesItem[];
  const option = useMemo<EChartsOption>(() => {
    const ink = chartInk();
    const max = Math.max(
      1,
      ...series.flatMap((item) => item.values.map((v) => v ?? 0)),
    );
    return {
      color: chartPalette(),
      textStyle: { color: ink.text },
      tooltip: {},
      legend:
        series.length > 1
          ? { bottom: 0, textStyle: { color: ink.muted, fontSize: 11 } }
          : undefined,
      radar: {
        indicator: labels.map((name) => ({ name, max })),
        axisName: { color: ink.muted, fontSize: 11 },
        splitLine: { lineStyle: { color: ink.grid } },
        splitArea: { show: false },
        axisLine: { lineStyle: { color: ink.grid } },
      },
      series: [
        {
          type: 'radar',
          data: series.map((item) => ({
            name: item.category,
            value: item.values.map((v) => v ?? 0),
            areaStyle: { opacity: 0.18 },
          })),
        },
      ],
    };
  }, [labels, series]);
  return (
    <EChartsView
      option={option}
      height={280}
      onClick={(params) => {
        const payload = radarClickPayload(labels, series, params.dataIndex ?? 0);
        if (payload) view.on('onItemClick', payload);
      }}
    />
  );
}

function ScatterView({ view }: { view: ChartView }) {
  const datasets = view.props.datasets as Array<{
    name: string;
    points: Array<{ x: number; y: number; z?: number }>;
  }>;
  const option = useMemo<EChartsOption>(() => {
    const ink = chartInk();
    const axisLabel = { color: ink.muted, fontSize: 11 };
    return {
      color: chartPalette(),
      textStyle: { color: ink.text },
      tooltip: { trigger: 'item' },
      legend: { bottom: 0, textStyle: { color: ink.muted, fontSize: 11 } },
      grid: { left: 48, right: 16, top: 24, bottom: 44 },
      xAxis: {
        type: 'value',
        name: view.props.xLabel as string | undefined,
        nameTextStyle: axisLabel,
        axisLabel,
        splitLine: { lineStyle: { color: ink.grid } },
      },
      yAxis: {
        type: 'value',
        name: view.props.yLabel as string | undefined,
        nameTextStyle: axisLabel,
        axisLabel,
        splitLine: { lineStyle: { color: ink.grid } },
      },
      series: datasets.map((dataset) => ({
        type: 'scatter',
        name: dataset.name,
        symbolSize: (value: number[]) =>
          typeof value[2] === 'number' ? Math.max(8, Math.min(36, value[2])) : 10,
        data: dataset.points.map((point) =>
          point.z === undefined ? [point.x, point.y] : [point.x, point.y, point.z],
        ),
      })),
    };
  }, [datasets, view.props.xLabel, view.props.yLabel]);
  return (
    <EChartsView
      option={option}
      height={280}
      onClick={(params) => {
        const payload = scatterClickPayload(params);
        if (payload) view.on('onItemClick', payload);
      }}
    />
  );
}

/** 只为仍保留独立语义的雷达图，以及旧散点消息提供事件映射。 */
export const chartClickRenderers: Record<string, (view: ChartView) => ReactNode> = {
  RadarChart: (view) => <RadarView view={view} />,
  ScatterChart: (view) => <ScatterView view={view} />,
};

export const CHART_EVENT_NAMES = new Set(Object.keys(chartClickRenderers));

export const CHART_EVENT_HINT =
  '点击雷达数据项触发 onItemClick({ index, category, row })：index 是 series 下标（第几条 series），category 是 series 名，row 是 { category, [维度名]: 值 }'
