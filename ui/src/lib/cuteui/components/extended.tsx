import { openuiLibrary } from '@openuidev/react-ui/genui-lib';
import { z } from 'zod/v4';
import { defineComponent, withGroup, type RegisteredComponent } from '../registry';
import { adaptLegacyComponent } from './legacy-adapter';
import { Divider, Spacer } from '@/lib/openui/components/layout';
import { Badge, Caption, Label, Link, Markdown, Title } from '@/lib/openui/components/text';
import { Code, MathBlock, Quote, YouTube } from '@/lib/openui/components/extra';
import { Chart, ChartElement } from '@/lib/openui/components/chart';
import { chartProps } from '@/lib/openui/components/chartData';
import { Icon, SearchImage } from '@/lib/openui/components/media';
import {
  Circle,
  Ellipse,
  Line,
  Path,
  Polygon,
  Polyline,
  Rect,
  SvgText,
} from '@/lib/openui/components/svg';
import { extraChartComponents } from '@/lib/openui/components/charts-extra';
import { interactiveComponents } from './interactive';
import { collectionComponents } from './collections';
import { hostComponents } from './host';
import { chartComponents } from './charts';
import { chartClickRenderers, CHART_EVENT_HINT } from './chart-events';
import { normalizeLegacyChartProps } from './legacy-chart';
import { Box, Col, Flashcard, G, Svg } from './children-components';

const Form = defineComponent({
  name: 'Form',
  description: '表单容器；内部控件状态由 JS 的 useState / useValue 管理',
  props: z.object({}),
  component: ({ children }) => (
    <form className="iui-form" onSubmit={(event) => event.preventDefault()}>
      {children}
    </form>
  ),
});

const ChartWithEvents = defineComponent({
  name: 'Chart',
  description: `${Chart.description}；点击数据项触发 onItemClick：分类图 { index, category, row }，饼图 { index, category, value }，散点 { seriesIndex, pointIndex, seriesName, x, y, z? }`,
  props: chartProps,
  events: ['onItemClick'],
  component: ({ props, on }) => (
    <ChartElement props={props} onItem={(payload) => on('onItemClick', payload)} />
  ),
});

const OFFICIAL_VISUAL_NAMES = [
  'CardHeader',
  'TextContent',
  'MarkDownRenderer',
  'TextCallout',
  'Image',
  'ImageBlock',
  'ImageGallery',
  'CodeBlock',
  'InlineHeader',
  'BarChart',
  'LineChart',
  'AreaChart',
  'RadarChart',
  'HorizontalBarChart',
  'RadialChart',
  'SingleStackedBarChart',
  'ScatterChart',
  'TagBlock',
  'EntityList',
  'BoldText',
  'IconText',
  'ImageText',
  'ImageTextLarge',
  'MetricIndicatorInline',
  'MetricIndicatorWithStrikethrough',
] as const;

const LEGACY_SERIES_CHART_NAMES = new Set([
  'BarChart',
  'LineChart',
  'AreaChart',
  'RadarChart',
  'HorizontalBarChart',
]);

const registeredLocalComponents = [Box, Col, Svg, G, Flashcard];

const legacyLocalComponents = [
  Divider,
  Spacer,
  Title,
  Caption,
  Label,
  Badge,
  Link,
  Markdown,
  Circle,
  Ellipse,
  Rect,
  Line,
  Path,
  Polyline,
  Polygon,
  SvgText,
  Code,
  Quote,
  Icon,
  MathBlock,
  YouTube,
  SearchImage,
  ...extraChartComponents,
];

const officialComponents = OFFICIAL_VISUAL_NAMES.map((name) => {
  const definition = openuiLibrary.components[name] as { description?: string };
  const render = (chartClickRenderers as Partial<typeof chartClickRenderers>)[name];
  return adaptLegacyComponent(openuiLibrary.components[name], {
    events: render ? ['onItemClick'] : [],
    render,
    description: render
      ? `${definition.description ?? ''}；${CHART_EVENT_HINT}`
      : undefined,
    normalizeProps:
      LEGACY_SERIES_CHART_NAMES.has(name) && !render
        ? normalizeLegacyChartProps
        : undefined,
  });
});

/** 第二批组件：复用现有纯 React 实现，不引入 OpenUI 的 DSL 状态与动作上下文。 */
export const extendedComponents: RegisteredComponent[] = [
  ...withGroup('表单与交互', [Form, ...interactiveComponents]),
  ...withGroup('列表与卡片', collectionComponents),
  ...withGroup('宿主能力', hostComponents),
  ...withGroup('图表', [...chartComponents, ChartWithEvents]),
  ...withGroup('布局与内容', [
    ...registeredLocalComponents,
    ...legacyLocalComponents.map((component) => adaptLegacyComponent(component)),
  ]),
  ...withGroup('内容与数据展示', officialComponents),
];
