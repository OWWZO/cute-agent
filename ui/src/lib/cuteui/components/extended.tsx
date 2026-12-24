import { openuiLibrary } from '@openuidev/react-ui/genui-lib';
import { z } from 'zod/v4';
import { defineComponent, withGroup, type RegisteredComponent } from '../registry';
import { adaptLegacyComponent } from './legacy-adapter';
import { Box, Col, Divider, Spacer } from '@/lib/openui/components/layout';
import { Badge, Caption, Label, Link, Markdown, Title } from '@/lib/openui/components/text';
import { Code, Flashcard, MathBlock, Quote, YouTube } from '@/lib/openui/components/extra';
import { Chart } from '@/lib/openui/components/chart';
import { Icon, SearchImage } from '@/lib/openui/components/media';
import {
  Circle,
  Ellipse,
  G,
  Line,
  Path,
  Polygon,
  Polyline,
  Rect,
  Svg,
  SvgText,
} from '@/lib/openui/components/svg';
import { extraChartComponents } from '@/lib/openui/components/charts-extra';
import { interactiveComponents } from './interactive';
import { collectionComponents } from './collections';
import { hostComponents } from './host';
import { chartComponents } from './charts';
import { normalizeLegacyChartProps } from './legacy-chart';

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

const localComponents = [
  Box,
  Col,
  Divider,
  Spacer,
  Title,
  Caption,
  Label,
  Badge,
  Link,
  Markdown,
  Svg,
  Circle,
  Ellipse,
  Rect,
  Line,
  Path,
  Polyline,
  Polygon,
  G,
  SvgText,
  Code,
  Quote,
  Chart,
  Icon,
  MathBlock,
  YouTube,
  Flashcard,
  SearchImage,
  ...extraChartComponents,
];

const officialComponents = OFFICIAL_VISUAL_NAMES.map((name) =>
  adaptLegacyComponent(openuiLibrary.components[name], {
    normalizeProps: LEGACY_SERIES_CHART_NAMES.has(name)
      ? normalizeLegacyChartProps
      : undefined,
  }),
);

/** 第二批组件：复用现有纯 React 实现，不引入 OpenUI 的 DSL 状态与动作上下文。 */
export const extendedComponents: RegisteredComponent[] = [
  ...withGroup('表单与交互', [Form, ...interactiveComponents]),
  ...withGroup('列表与卡片', collectionComponents),
  ...withGroup('宿主能力', hostComponents),
  ...withGroup('图表', chartComponents),
  ...withGroup('布局与内容', localComponents.map((component) => adaptLegacyComponent(component))),
  ...withGroup('内容与数据展示', officialComponents),
];
