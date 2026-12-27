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

const FALLBACK_PALETTE = ['#0071e3', '#34c759', '#ff9500', '#af52de', '#ff2d55', '#5ac8fa'];

/** 图表配色读主题 CSS 变量，canvas 里 var() 不解析，必须先取计算值。 */
export function chartPalette(): string[] {
  if (typeof document === 'undefined') return FALLBACK_PALETTE;
  const styles = getComputedStyle(document.documentElement);
  return FALLBACK_PALETTE.map((fallback, index) => {
    const value = styles.getPropertyValue(`--iui-chart-${index + 1}`).trim();
    return value || fallback;
  });
}

export function chartInk(): { text: string; muted: string; grid: string } {
  if (typeof document === 'undefined') {
    return { text: '#1d1d1f', muted: '#6e6e73', grid: 'rgba(0,0,0,0.08)' };
  }
  const styles = getComputedStyle(document.documentElement);
  const pick = (name: string, fallback: string) =>
    styles.getPropertyValue(name).trim() || fallback;
  return {
    text: pick('--iui-ink', '#1d1d1f'),
    muted: pick('--iui-ink-2', '#6e6e73'),
    grid: pick('--iui-border', 'rgba(0,0,0,0.08)'),
  };
}

/** ECharts 宿主：懒加载、尺寸跟随容器、点击回调、卸载销毁。动画关，流式不重放。 */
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
      chart.setOption({ animation: false, ...optionRef.current });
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
    chartRef.current?.setOption({ animation: false, ...option }, true);
  }, [option]);

  return <div ref={host} style={{ width: '100%', height }} role="img" />;
}
