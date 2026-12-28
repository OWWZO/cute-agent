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
  dimensionIndex?: number,
): JsonValue | null {
  const item = series[seriesIndex];
  if (!item) return null;
  const category = item.category || labels[seriesIndex] || '';
  const dim =
    dimensionIndex !== undefined && labels[dimensionIndex] !== undefined
      ? dimensionIndex
      : undefined;
  const row: Record<string, string | number | null> = { category };
  // 被点维度放 row 首位：模型常用 Object.keys(row).find(k => k !== 'category')
  // 取当前维度，首位不是被点维度时点击永远切到第一个维度。
  if (dim !== undefined) row[labels[dim]] = item.values[dim] ?? null;
  labels.forEach((label, i) => {
    if (!(label in row)) row[label] = item.values[i] ?? null;
  });
  return {
    index: seriesIndex,
    category,
    ...(dim !== undefined
      ? { dimensionIndex: dim, dimension: labels[dim], value: item.values[dim] ?? null }
      : {}),
    row: row as unknown as JsonValue,
  };
}

/**
 * ECharts 雷达点击只给 series 下标，不给维度下标；按点击角度反推：
 * 首维度在正上方（startAngle 90°），维度按逆时针排布（y 轴翻转）。
 * 中心固定 50%/50%（RadarView 显式设置），坐标缺失时返回 undefined。
 */
export function radarDimensionIndex(
  labelCount: number,
  offsetX?: number,
  offsetY?: number,
  width?: number,
  height?: number,
): number | undefined {
  if (!labelCount || offsetX === undefined || offsetY === undefined || !width || !height) {
    return undefined;
  }
  const dx = offsetX - width / 2;
  const dy = offsetY - height / 2;
  if (dx === 0 && dy === 0) return undefined;
  const angle = Math.atan2(-dy, dx); // 数学角，y 翻转
  const step = (Math.PI * 2) / labelCount;
  const idx = Math.round((angle - Math.PI / 2) / step);
  return ((idx % labelCount) + labelCount) % labelCount;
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
          ? { type: 'scroll', bottom: 0, textStyle: { color: ink.muted, fontSize: 11, width: 96, overflow: 'truncate', ellipsis: '…' } }
          : undefined,
      radar: {
        center: ['50%', '50%'],
        indicator: labels.map((name) => ({ name, max })),
        radius: '62%',
        axisName: { color: ink.muted, fontSize: 11, width: 72, overflow: 'truncate', ellipsis: '…' },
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
        const payload = radarClickPayload(
          labels,
          series,
          params.dataIndex ?? 0,
          radarDimensionIndex(
            labels.length,
            params.event?.offsetX,
            params.event?.offsetY,
            params.chartWidth,
            params.chartHeight,
          ),
        );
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
      legend: { type: 'scroll', bottom: 0, textStyle: { color: ink.muted, fontSize: 11, width: 96, overflow: 'truncate', ellipsis: '…' } },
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
  '点击雷达数据项触发 onItemClick({ index, category, dimensionIndex, dimension, value, row })：index 是 series 下标，category 是 series 名，dimension 是被点击的维度名、value 是该维度值，row 是 { category, [被点维度]: 值, 其余维度... }，取当前维度直接用 e.dimension'
