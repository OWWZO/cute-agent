import { createElement } from 'react';
import { z } from 'zod/v4';
import type { ComponentRegistry } from './registry';
import { chartClickRenderers } from './components/chart-events';
import { legacyChoiceComponent } from './components/interactive';
import {
  normalizeLegacyEntityListProps,
  normalizeLegacyTagProps,
} from './components/legacy-component';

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
  // 官方 TextArea 仅大小写不同：隐藏别名承接，name/rules 丢弃。
  alias('TextArea', 'Textarea', (props) => ({
    value: props.value,
    placeholder: props.placeholder,
    rows: props.rows,
  }));
  alias('IconButton', 'Button');
  alias('Buttons', 'Box', (props) => ({
    direction: props.direction === 'column' ? 'col' : 'row',
    gap: (typeof props.gap === 'number' ? props.gap : 8) / 4,
    wrap: true,
  }));
  alias('Col', 'Box', (props) => ({ ...props, direction: 'col' }));
  alias('Image', 'SearchImage', (props) => ({
    ...props,
    src: typeof props.src === 'string' ? props.src : '',
    alt: typeof props.alt === 'string' ? props.alt : '',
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
      disabled: z.boolean().optional(),
      icon: z.string().optional(),
      name: z.string().optional(),
      defaultChecked: z.boolean().optional(),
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
    // Wizard 的 current 是 0 起、items 常为字符串数组；对象形态原样透传给
    // Steps 的 normalizeProps 归一，避免 String(对象) 变成 [object Object]。
    normalizeProps: (props) => ({
      items: Array.isArray(props.items)
        ? props.items
        : Array.isArray(props.steps)
          ? props.steps
          : [],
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
  alias('MetricIndicatorInline', 'MetricCard', (props) => ({
    ...props,
    variant: 'inline',
  }));
  alias('MetricIndicatorWithStrikethrough', 'MetricCard', (props) => ({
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
  alias('ImageBlock', 'SearchImage', (props) => ({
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

  // ---- 外观收敛批（104 → 94）下架名的历史回放 ----
  const custom = (
    from: string,
    to: string,
    props: z.ZodType,
    component: (view: {
      props: Record<string, unknown>;
      children: unknown;
      on: (eventName: string, payload?: unknown, source?: 'user' | 'synthetic') => void;
    }) => unknown,
    normalizeProps?: (props: Record<string, unknown>) => Record<string, unknown>,
  ) => {
    const target = registry.get(to);
    if (!target) throw new Error(`组件别名 ${from} 指向未注册组件 ${to}`);
    registry.registerAlias(from, target, {
      props,
      normalizeProps,
      component: component as never,
    });
  };
  const textOf = (value: unknown) => (typeof value === 'string' ? value : '');
  const heading = registry.get('Heading');
  const text = registry.get('Text');
  const badge = registry.get('Badge');
  const table = registry.get('Table');
  if (!heading || !text || !badge || !table) throw new Error('外观别名目标组件未注册');

  const titleLevels: Record<string, number> = { sm: 4, md: 3, lg: 3, xl: 2, '2xl': 1, '3xl': 1 };
  custom('Title', 'Heading',
    z.object({ text: z.string(), size: z.enum(['sm', 'md', 'lg', 'xl', '2xl', '3xl']).optional(), color: z.string().optional() }),
    ({ props }) => heading.component({ props: { level: titleLevels[textOf(props.size)] ?? 3 }, children: textOf(props.text), on: () => {} }));
  custom('Caption', 'Text',
    z.object({ text: z.string(), color: z.string().optional() }),
    ({ props }) => text.component({ props: { size: 'xs', tone: 'muted' }, children: textOf(props.text), on: () => {} }));
  custom('Label', 'Text',
    z.object({ text: z.string() }),
    ({ props }) => text.component({ props: { size: 'sm', weight: 'medium' }, children: textOf(props.text), on: () => {} }));
  const textContentSizes: Record<string, Record<string, unknown>> = {
    small: { size: 'sm' },
    default: { size: 'md' },
    large: { size: 'lg' },
    'small-heavy': { size: 'sm', weight: 'semibold' },
    'large-heavy': { size: 'lg', weight: 'semibold' },
  };
  custom('TextContent', 'Text',
    z.object({ text: z.string(), size: z.enum(['small', 'default', 'large', 'small-heavy', 'large-heavy']).optional() }),
    ({ props }) => text.component({ props: textContentSizes[textOf(props.size)] ?? { size: 'md' }, children: textOf(props.text), on: () => {} }));
  custom('BoldText', 'Text',
    z.object({
      variant: z.enum(['text', 'number']).optional(),
      value: z.string(),
      subtext: z.string().optional(),
      subtextVariant: z.enum(['text', 'number', 'metric']).optional(),
      size: z.enum(['xs', 'sm', 'md', 'lg']).optional(),
    }),
    ({ props }) =>
      createElement(
        'div',
        null,
        text.component({ props: { size: props.size ?? 'md', weight: 'semibold' }, children: textOf(props.value), on: () => {} }),
        props.subtext
          ? text.component({ props: { size: 'sm', tone: 'muted' }, children: textOf(props.subtext), on: () => {} })
          : null,
      ));
  custom('CardHeader', 'Heading',
    z.object({ title: z.string().optional(), subtitle: z.string().optional() }),
    ({ props }) => heading.component({ props: { level: 3, subtitle: props.subtitle }, children: textOf(props.title), on: () => {} }));
  custom('InlineHeader', 'Heading',
    z.object({ heading: z.string(), description: z.string().optional() }),
    ({ props }) => heading.component({ props: { level: 3, subtitle: props.description }, children: textOf(props.heading), on: () => {} }));
  alias('SegmentedControl', 'RadioGroup', (props) => ({
    value: props.value,
    options: props.options,
    variant: 'pills',
  }));
  custom('TagBlock', 'Badge',
    z.object({ tags: z.array(z.string()), size: z.enum(['sm', 'md', 'lg']).optional() }),
    ({ props }) =>
      createElement(
        'div',
        { style: { display: 'flex', flexWrap: 'wrap', gap: 6 } },
        (Array.isArray(props.tags) ? props.tags : []).map((tag, index) =>
          createElement(
            'span',
            { key: index },
            badge.component({ props: { text: String(tag) }, children: null, on: () => {} }),
          ),
        ),
      ));
  const entityRow = z.object({
    left: z.string(),
    right: z.string(),
    rightVariant: z.enum(['text', 'number']).optional(),
  });
  custom('EntityList', 'Table',
    z.object({
      rows: z.array(entityRow).optional(),
      size: z.enum(['small', 'default']).optional(),
      header: entityRow.optional(),
      footer: entityRow.optional(),
    }),
    ({ props, on }) => {
      const rows = Array.isArray(props.rows) ? (props.rows as Record<string, unknown>[]) : [];
      const header = props.header as Record<string, unknown> | undefined;
      const footer = props.footer as Record<string, unknown> | undefined;
      const body = rows.map((row) => [textOf(row.left), textOf(row.right)]);
      if (footer) body.push([textOf(footer.left), textOf(footer.right)]);
      return table.component({
        props: {
          columns: header ? [textOf(header.left), textOf(header.right)] : ['', ''],
          rows: body,
        },
        children: null,
        on,
      });
    },
    normalizeLegacyEntityListProps);

  // ---- deferred 重复收敛批（94 → 89）下架名的历史回放 ----
  const list = registry.get('List');
  if (!list) throw new Error('组件别名 ListItem/ListBlock 指向未注册组件 List');
  // 别名校验是「先 normalize 再按 props 解析」，props 必须用承接组件 List 的
  // schema，否则转换后的 description/marker 会被旧形状 schema 剥掉。
  registry.registerAlias('ListBlock', list, {
    props: list.props,
    normalizeProps: (props) => ({
      marker: 'none',
      items: (Array.isArray(props.items) ? props.items : []).map((item) => {
        const row = (item ?? {}) as Record<string, unknown>;
        return {
          id: row.id,
          title: row.title,
          description: row.subtitle,
          actionLabel: row.actionLabel,
        };
      }),
    }),
  });
  registry.registerAlias('ListItem', list, {
    props: list.props,
    normalizeProps: (props) => ({
      marker: 'none',
      items: [
        {
          title: props.title,
          description: props.description,
          marker: props.marker,
        },
      ],
    }),
    // children 是旧 ListItem 的正文插槽，承接组件渲染在列表行下方，不静默丢弃。
    component: ({ props, children, on }) =>
      createElement(
        'div',
        null,
        list.component({ props, children: null, on }),
        children
          ? createElement('div', { className: 'iui-list-children' }, children as never)
          : null,
      ),
  });
  alias('Quote', 'Callout', (props) => ({
    variant: 'quote',
    description: props.text,
    cite: props.cite,
  }));
  alias('IconText', 'ImageText', (props) => ({ ...props }));
  alias('MetricIndicator', 'MetricCard', (props) => ({
    ...props,
    variant: props.variant === 'inline' ? 'inline' : 'strikethrough',
  }));
}
