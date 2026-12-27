import { z } from 'zod/v4';
import type { ComponentRegistry } from './registry';
import { chartClickRenderers } from './components/chart-events';
import { legacyChoiceComponent } from './components/interactive';
import { normalizeLegacyTagProps } from './components/legacy-component';

function normalizePieChartProps(
  props: Record<string, unknown>,
): Record<string, unknown> {
  const labels = Array.isArray(props.labels) ? props.labels : [];
  const values = Array.isArray(props.values) ? props.values : [];
  return {
    type: props.variant === 'donut' ? 'donut' : 'pie',
    data: labels.map((label, index) => ({
      category: String(label),
      value: Number(values[index] ?? 0) || 0,
    })),
    x: 'category',
    series: ['value'],
    format: props.format === 'percent' ? 'percent' : 'number',
    height: props.height,
  };
}

function normalizeSeriesChartProps(
  type: 'bar' | 'line' | 'area' | 'horizontalBar' | 'singleStackedBar',
  props: Record<string, unknown>,
): Record<string, unknown> {
  const labels = Array.isArray(props.labels) ? props.labels : [];
  const sourceSeries = Array.isArray(props.series) ? props.series : [];
  const series = sourceSeries.filter(
    (item): item is Record<string, unknown> =>
      typeof item === 'object' && item !== null && !Array.isArray(item),
  );
  const data = labels.map((label, index) => {
    const row: Record<string, string | number | null> = { category: String(label) };
    for (const item of series) {
      const key = String(item.category ?? item.name ?? 'value');
      const values = Array.isArray(item.values) ? item.values : [];
      const value = values[index];
      row[key] =
        typeof value === 'number' || typeof value === 'string' || value === null
          ? value
          : 0;
    }
    if (type === 'singleStackedBar' && series.length === 0) {
      const values = Array.isArray(props.values) ? props.values : [];
      const value = values[index];
      row.value =
        typeof value === 'number' || typeof value === 'string' || value === null
          ? value
          : 0;
    }
    return row;
  });
  const seriesNames = series.map((item) => String(item.category ?? item.name ?? 'value'));
  if (type === 'singleStackedBar' && seriesNames.length === 0) seriesNames.push('value');
  return {
    type,
    data,
    x: 'category',
    series: seriesNames,
    stacked: props.variant === 'stacked' || type === 'singleStackedBar',
    height: props.height,
    format: props.format,
    currency: props.currency,
  };
}

function normalizeRadialChartProps(
  props: Record<string, unknown>,
): Record<string, unknown> {
  const labels = Array.isArray(props.labels) ? props.labels : [];
  const values = Array.isArray(props.values) ? props.values : [];
  return {
    type: 'radial',
    data: labels.map((label, index) => ({
      category: String(label),
      value: values[index] ?? 0,
    })),
    x: 'category',
    series: ['value'],
    height: props.height,
  };
}

function normalizeSparklineProps(
  type: 'bar' | 'line' | 'area',
  props: Record<string, unknown>,
): Record<string, unknown> {
  const { variant, ...rest } = props;
  return { ...rest, type, ...(variant === undefined ? {} : { curve: variant }) };
}

function normalizeTagProps(props: Record<string, unknown>): Record<string, unknown> {
  const normalized = normalizeLegacyTagProps(props);
  const variant =
    typeof normalized.variant === 'string' ? normalized.variant : 'neutral';
  const { variant: _variant, ...rest } = normalized;
  return { ...rest, color: variant };
}

/**
 * 旧组件名 → 新组件的隐藏别名。
 *
 * 这些名字不会进入组件目录和模型提示词，只用于让历史消息里的旧标签继续渲染。
 * 参数在这里转换成新组件的形状，旧实现不保留。
 */
export function registerComponentAliases(registry: ComponentRegistry): void {
  const alias = (
    from: string,
    to: string,
    normalizeProps?: (props: Record<string, unknown>) => Record<string, unknown>,
  ) => {
    const target = registry.get(to);
    if (!target) throw new Error(`组件别名 ${from} 指向未注册组件 ${to}`);
    registry.registerAlias(from, target, { normalizeProps });
  };

  alias('Scene', 'Canvas');
  alias('Tag', 'Badge', normalizeTagProps);
  alias('Divider', 'Separator');
  alias('IconButton', 'Button');
  alias('Buttons', 'Box', (props) => ({
    direction: props.direction === 'column' ? 'col' : 'row',
    gap: (typeof props.gap === 'number' ? props.gap : 8) / 4,
    wrap: true,
  }));
  alias('Col', 'Box', (props) => ({ ...props, direction: 'col' }));
  alias('SearchImage', 'Image', (props) => ({
    ...props,
    src: typeof props.src === 'string' ? props.src : '',
    alt: typeof props.alt === 'string' ? props.alt : typeof props.query === 'string' ? props.query : '',
  }));
  alias('PieChart', 'Chart', normalizePieChartProps);
  alias('BarChart', 'Chart', (props) => normalizeSeriesChartProps('bar', props));
  alias('LineChart', 'Chart', (props) => normalizeSeriesChartProps('line', props));
  alias('AreaChart', 'Chart', (props) => normalizeSeriesChartProps('area', props));
  alias('HorizontalBarChart', 'Chart', (props) =>
    normalizeSeriesChartProps('horizontalBar', props),
  );
  alias('SingleStackedBarChart', 'Chart', (props) =>
    normalizeSeriesChartProps('singleStackedBar', props),
  );
  alias('RadialChart', 'Chart', normalizeRadialChartProps);
  alias('MiniBarChart', 'Sparkline', (props) => normalizeSparklineProps('bar', props));
  alias('MiniLineChart', 'Sparkline', (props) => normalizeSparklineProps('line', props));
  alias('MiniAreaChart', 'Sparkline', (props) => normalizeSparklineProps('area', props));
  alias('SwitchGroup', 'CheckBoxGroup', (props) => ({ ...props, variant: 'switch' }));
  const legacyChoiceProps = z.object({
    value: z.union([z.string(), z.array(z.string())]).optional(),
    options: z.array(z.union([z.string(), z.object({
      value: z.string(),
      label: z.string(),
      description: z.string().optional(),
    })])),
    multiple: z.boolean().optional(),
    label: z.string().optional(),
  });
  for (const [name, variant] of [['Chips', 'chips'], ['OptionCards', 'cards']] as const) {
    const target = registry.get('RadioGroup');
    if (!target) throw new Error(`组件别名 ${name} 找不到目标组件`);
    registry.registerAlias(name, target, {
      props: legacyChoiceProps,
      component: legacyChoiceComponent(variant),
    });
  }
  const steps = registry.get('Steps');
  if (!steps) throw new Error('组件别名 Wizard 指向未注册组件 Steps');
  registry.registerAlias('Wizard', steps, {
    normalizeProps: (props) => ({
      items: (Array.isArray(props.items) ? props.items : []).map((title) => ({ title: String(title) })),
      current: typeof props.current === 'number' ? props.current + 1 : 1,
    }),
    component: (view) =>
      steps.component({
        ...view,
        on: (eventName, payload, source) => {
          if (eventName === 'onChange' && payload && typeof payload === 'object') {
            const step = (payload as { step?: unknown }).step;
            view.on(eventName, { step: typeof step === 'number' ? step - 1 : 0 }, source);
            return;
          }
          view.on(eventName, payload, source);
        },
      }),
  });
  const chart = registry.get('Chart');
  if (!chart) throw new Error('组件别名 ScatterChart 指向未注册组件 Chart');
  registry.registerAlias('ScatterChart', chart, {
    props: z.object({
      datasets: z.array(
        z.object({
          name: z.string(),
          points: z.array(
            z.object({ x: z.number(), y: z.number(), z: z.number().optional() }),
          ),
        }),
      ),
      xLabel: z.string().optional(),
      yLabel: z.string().optional(),
      height: z.number().optional(),
    }),
    component: chartClickRenderers.ScatterChart,
  });
  alias('SnippetCardBlock', 'CardGrid', (props) => ({
    ...props,
    variant: 'snippet',
  }));
  alias('OverviewCardBlock', 'CardGrid', (props) => ({
    ...props,
    variant: 'overview',
  }));
  alias('ContextCardBlock', 'CardGrid', (props) => ({
    ...props,
    variant: 'context',
  }));
  alias('CompositeCardBlock', 'CardGrid', (props) => ({
    ...props,
    variant: 'composite',
  }));
  alias('VisualCardBlock', 'CardGrid', (props) => ({
    ...props,
    variant: 'visual',
  }));
  alias('MetricIndicatorInline', 'MetricIndicator', (props) => ({
    ...props,
    variant: 'inline',
  }));
  alias('MetricIndicatorWithStrikethrough', 'MetricIndicator', (props) => ({
    ...props,
    variant: 'strikethrough',
  }));
  alias('ImageTextLarge', 'ImageText', (props) => ({
    ...props,
    size: 'large',
  }));
  alias('Code', 'CodeBlock', (props) => ({
    ...props,
    codeString: props.code ?? '',
    language: props.language ?? 'text',
  }));
  alias('TextCallout', 'Callout');
  alias('ImageBlock', 'Image', (props) => ({
    ...props,
    src: props.src ?? '',
    alt: props.alt ?? '',
  }));
  alias('MarkDownRenderer', 'Markdown', (props) => ({
    ...props,
    text: props.textMarkdown ?? '',
  }));

  const map = registry.get('Map');
  if (!map) throw new Error('组件别名 MapMarker 指向未注册组件 Map');
  registry.registerAlias('MapMarker', map, {
    props: z.record(z.string(), z.unknown()),
    component: () => null,
  });
}
