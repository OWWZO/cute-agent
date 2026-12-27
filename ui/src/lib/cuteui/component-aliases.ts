import { z } from 'zod/v4';
import type { ComponentRegistry } from './registry';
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
  alias('PieChart', 'Chart', normalizePieChartProps);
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
