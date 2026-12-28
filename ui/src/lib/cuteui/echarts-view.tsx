import { useEffect, useRef } from 'react';
import { loadEcharts } from '@/lib/lazy/echarts';

export type EChartsOption = Record<string, unknown>;
export interface EChartsClickParams {
  dataIndex?: number;
  seriesIndex?: number;
  seriesName?: string;
  name?: string;
  value?: unknown;
  data?: unknown;
  /** 原生点击坐标（画布内 offset），雷达图靠它反推被点维度。 */
  event?: { offsetX?: number; offsetY?: number };
  /** 画布宽高，配合 event 坐标用。 */
  chartWidth?: number;
  chartHeight?: number;
}

const CHART_TOKEN_NAMES = [
  '--iui-chart-1',
  '--iui-chart-2',
  '--iui-chart-3',
  '--iui-chart-4',
  '--iui-chart-5',
  '--iui-chart-6',
] as const;

/** 图表配色读主题 CSS 变量，canvas 里 var() 不解析，必须先取计算值。 */
export function chartPalette(): string[] {
  if (typeof document === 'undefined') return [];
  const styles = getComputedStyle(document.documentElement);
  return CHART_TOKEN_NAMES.map((name) =>
    styles.getPropertyValue(name).trim(),
  ).filter(Boolean);
}

export function chartInk(): { text: string; muted: string; grid: string } {
  if (typeof document === 'undefined') {
    return { text: '', muted: '', grid: '' };
  }
  const styles = getComputedStyle(document.documentElement);
  const pick = (...names: string[]) => {
    for (const name of names) {
      const value = styles.getPropertyValue(name).trim();
      if (value) return value;
    }
    return '';
  };
  return {
    text: pick('--iui-ink', '--apple-label'),
    muted: pick('--apple-label-2', '--iui-muted'),
    grid: pick('--iui-border', '--apple-separator'),
  };
}

function optionSignature(option: EChartsOption): string {
  const series = Array.isArray(option.series) ? option.series : [];
  const seriesShape = series
    .map((item) =>
      item && typeof item === 'object'
        ? String((item as Record<string, unknown>).type ?? '')
        : '',
    )
    .join(',');
  return `${Object.keys(option).sort().join(',')}|${seriesShape}`;
}

function prefersReducedMotion(): boolean {
  return (
    typeof window !== 'undefined' &&
    window.matchMedia?.('(prefers-reduced-motion: reduce)').matches === true
  );
}

/**
 * ECharts 宿主：懒加载、尺寸跟随容器、点击回调、卸载销毁。
 * 首次挂载播入场动画；数据更新走增量动画（merge，不全量替换硬切），
 * 流式高频更新时缩短时长防动画堆积；结构（系列类型/顶层键）变化才全量替换。
 */
export function EChartsView({
  option,
  height = 260,
  onClick,
}: {
  option: EChartsOption;
  height?: number;
  onClick?: (params: EChartsClickParams) => void;
}) {
  const host = useRef<HTMLDivElement>(null);
  const chartRef = useRef<{ setOption: (o: unknown, notMerge?: boolean) => void; resize: () => void; dispose: () => void; on: (e: string, h: (p: EChartsClickParams) => void) => void } | null>(null);
  const signatureRef = useRef('');
  const lastUpdateRef = useRef(0);
  const optionRef = useRef(option);
  optionRef.current = option;
  const clickRef = useRef(onClick);
  clickRef.current = onClick;

  useEffect(() => {
    let disposed = false;
    let observer: ResizeObserver | undefined;
    void loadEcharts().then((echarts) => {
      if (disposed || !host.current) return;
      const chart = echarts.init(host.current);
      chartRef.current = chart as never;
      signatureRef.current = optionSignature(optionRef.current);
      lastUpdateRef.current = Date.now();
      chart.setOption({
        ...optionRef.current,
        animation: !prefersReducedMotion(),
        animationDuration: 600,
        animationEasing: 'cubicOut',
        animationDurationUpdate: 300,
        animationEasingUpdate: 'cubicOut',
      });
      chart.on('click', (params: EChartsClickParams) =>
        clickRef.current?.({
          ...params,
          chartWidth: (chart as unknown as { getWidth?: () => number }).getWidth?.(),
          chartHeight: (chart as unknown as { getHeight?: () => number }).getHeight?.(),
        }),
      );
      observer = new ResizeObserver(() => chart.resize());
      observer.observe(host.current);
    });
    return () => {
      disposed = true;
      observer?.disconnect();
      chartRef.current?.dispose();
      chartRef.current = null;
    };
  }, []);

  useEffect(() => {
    const chart = chartRef.current;
    if (!chart) return;
    const signature = optionSignature(option);
    const structureChanged = signature !== signatureRef.current;
    signatureRef.current = signature;
    const now = Date.now();
    const rapid = now - lastUpdateRef.current < 120;
    lastUpdateRef.current = now;
    chart.setOption(
      {
        ...option,
        animation: !prefersReducedMotion(),
        animationDuration: 600,
        animationEasing: 'cubicOut',
        // 流式高频更新缩短增量动画，避免新数据追不上动画。
        animationDurationUpdate: rapid ? 120 : 300,
        animationEasingUpdate: 'cubicOut',
      },
      structureChanged,
    );
  }, [option]);

  return <div ref={host} style={{ width: '100%', height }} role="img" />;
}
