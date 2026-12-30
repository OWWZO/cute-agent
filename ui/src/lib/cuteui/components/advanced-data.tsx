import { useEffect, useMemo, useRef, useState } from 'react';
import { EChartsView, chartInk, chartPalette } from '../echarts-view';
import { useVirtualizer } from '@tanstack/react-virtual';
import { z } from 'zod/v4';
import {
  defineComponent,
  type ComponentView,
  type RegisteredComponent,
} from '../registry';

const liveChartProps = z.object({
  initialValues: z.array(z.number()).optional(),
  min: z.number().optional(),
  max: z.number().optional(),
  intervalMs: z.number().optional(),
  maxPoints: z.number().optional(),
  label: z.string().optional(),
  unit: z.string().optional(),
  height: z.number().optional(),
  running: z.boolean().optional(),
});

function LiveChartView({
  props,
  on,
}: ComponentView<z.infer<typeof liveChartProps>>) {
  const initial = useMemo(
    () => props.initialValues ?? [42, 46, 44, 51, 48, 55],
    [props.initialValues],
  );
  const [values, setValues] = useState(initial);
  const valuesRef = useRef(initial);
  const lastEmitRef = useRef(0);
  const onRef = useRef(on);
  onRef.current = on;
  const min = props.min ?? 0;
  const max = props.max ?? 100;
  const intervalMs = Math.min(5000, Math.max(250, props.intervalMs ?? 700));
  const maxPoints = Math.min(240, Math.max(8, props.maxPoints ?? 48));
  const emitEveryMs = Math.max(1000, intervalMs);

  const initialKey = JSON.stringify(initial);
  const appliedInitialKeyRef = useRef(initialKey);
  useEffect(() => {
    // 流式整树替换带来同值新数组时不重置已追加的实时数据。
    if (appliedInitialKeyRef.current === initialKey) return;
    appliedInitialKeyRef.current = initialKey;
    valuesRef.current = initial;
    setValues(initial);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [initialKey]);

  useEffect(() => {
    if (props.running === false) return undefined;
    const timer = window.setInterval(() => {
      if (document.hidden) return;
      const current = valuesRef.current;
      const last = current[current.length - 1] ?? (min + max) / 2;
      const drift = (Math.random() - 0.48) * Math.max(1, (max - min) * 0.06);
      const next = Math.min(max, Math.max(min, Math.round((last + drift) * 10) / 10));
      const valuesNext = [...current, next].slice(-maxPoints);
      valuesRef.current = valuesNext;
      setValues(valuesNext);
      const now = Date.now();
      if (now - lastEmitRef.current >= emitEveryMs) {
        lastEmitRef.current = now;
        onRef.current('onChange', { values: valuesNext, value: next });
      }
    }, intervalMs);
    return () => window.clearInterval(timer);
  }, [emitEveryMs, intervalMs, maxPoints, min, max, props.running]);

  const ink = chartInk();
  const option = {
    color: chartPalette(),
    textStyle: { color: ink.text },
    tooltip: { trigger: 'axis' },
    grid: { left: 48, right: 16, top: 24, bottom: 28 },
    xAxis: {
      type: 'category',
      data: values.map((_, index) => String(index + 1)),
      axisLabel: { color: ink.muted, fontSize: 11, hideOverlap: true },
    },
    yAxis: {
      type: 'value',
      name: props.unit,
      nameTextStyle: { color: ink.muted, fontSize: 11 },
      axisLabel: { color: ink.muted, fontSize: 11, hideOverlap: true },
      splitLine: { lineStyle: { color: ink.grid } },
      min,
      max,
    },
    series: [
      {
        type: 'line',
        data: values,
        showSymbol: false,
        smooth: false,
        areaStyle: { opacity: 0.18 },
        lineStyle: { width: 2 },
      },
    ],
  };

  return (
    <figure className="iui-chart cute-live-chart">
      <EChartsView
        option={option}
        height={Math.min(420, Math.max(160, props.height ?? 240))}
      />
      {props.label ? (
        <figcaption className="cute-caption">
          {props.label} · 最新 {values[values.length - 1] ?? 0}
          {props.unit ?? ''}
        </figcaption>
      ) : null}
    </figure>
  );
}

const LiveChart = defineComponent({
  name: 'LiveChart',
  description:
    '实时折线图；宿主按 intervalMs 追加数据并保留 maxPoints，running=false 暂停；变化触发 onChange({ values, value })',
  props: liveChartProps,
  events: ['onChange'],
  component: (view) => <LiveChartView {...view} />,
});

const cellSchema = z.union([z.string(), z.number()]);

function VirtualTableView({
  props,
  on,
}: ComponentView<{
  columns: { key: string; label: string; width?: number }[];
  rows: Record<string, string | number>[];
  height?: number;
  rowHeight?: number;
}>) {
  const scroll = useRef<HTMLDivElement>(null);
  const height = Math.min(720, Math.max(220, props.height ?? 360));
  const rowHeight = Math.min(72, Math.max(34, props.rowHeight ?? 44));
  const virtualizer = useVirtualizer({
    count: props.rows.length,
    getScrollElement: () => scroll.current,
    estimateSize: () => rowHeight,
    overscan: 6,
  });
  const columns = props.columns;
  const gridTemplateColumns = columns
    .map((column) => (column.width ? `${Math.max(72, column.width)}px` : 'minmax(112px, 1fr)'))
    .join(' ');

  return (
    <div className="cute-virtual-table" style={{ height }}>
      <div ref={scroll} className="cute-virtual-scroll">
        <div className="cute-virtual-head" style={{ gridTemplateColumns }}>
          {columns.map((column) => (
            <span key={column.key}>{column.label}</span>
          ))}
        </div>
        <div className="cute-virtual-body" style={{ height: virtualizer.getTotalSize() + 12 }}>
          {virtualizer.getVirtualItems().map((item) => {
            const row = props.rows[item.index];
            return (
              <div
                key={item.key}
                className="cute-virtual-row"
                style={{
                  gridTemplateColumns,
                  height: rowHeight,
                  transform: `translateY(${item.start}px)`,
                }}
                role="row"
                tabIndex={0}
                onClick={() => on('onItemClick', { index: item.index, row })}
                onKeyDown={(event) => {
                  if (event.key === 'Enter' || event.key === ' ') {
                    event.preventDefault();
                    on('onItemClick', { index: item.index, row });
                  }
                }}
              >
                {columns.map((column) => (
                  <span key={column.key}>{String(row?.[column.key] ?? '')}</span>
                ))}
              </div>
            );
          })}
        </div>
      </div>
    </div>
  );
}

const VirtualTable = defineComponent({
  name: 'VirtualTable',
  description:
    '大表格虚拟滚动；columns 为 {key,label,width?}，rows 为按 key 组织的对象数组，点击行触发 onItemClick({ index, row })',
  props: z.object({
    columns: z.array(z.object({ key: z.string(), label: z.string(), width: z.number().optional() })),
    rows: z.array(z.record(z.string(), cellSchema)),
    height: z.number().optional(),
    rowHeight: z.number().optional(),
  }),
  events: ['onItemClick'],
  component: (view) => <VirtualTableView {...view} />,
});

export const advancedDataComponents: RegisteredComponent[] = [
  LiveChart,
  VirtualTable,
];
