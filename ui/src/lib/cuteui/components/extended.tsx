import { z } from 'zod/v4';
import { defineComponent, withGroup, type RegisteredComponent } from '../registry';
import { adaptLegacyComponent } from './legacy-adapter';
import { Spacer } from '@/lib/cuteui/legacy/layout';
import { Badge, Link } from '@/lib/cuteui/legacy/text';
import { MathBlock, YouTube } from '@/lib/cuteui/legacy/extra';
import { Chart, ChartElement } from '@/lib/cuteui/legacy/chart';
import { chartProps } from '@/lib/cuteui/legacy/chartData';
import { Icon, SearchImage } from '@/lib/cuteui/legacy/media';
import {
  Circle,
  Ellipse,
  Line,
  Path,
  Polygon,
  Polyline,
  Rect,
  SvgText,
} from '@/lib/cuteui/legacy/svg';
import { extraChartComponents } from '@/lib/cuteui/legacy/charts-extra';
import { interactiveComponents } from './interactive';
import { collectionComponents } from './collections';
import { hostComponents } from './host';
import { ImageText, Markdown, officialVisualComponents } from './official-visuals';
import { advancedGraphicsComponents } from './advanced-graphics';
import { advancedDataComponents } from './advanced-data';
import { advancedInputComponents } from './advanced-input';
import { advancedMediaComponents } from './advanced-media';
import { advancedStructureComponents } from './advanced-structure';
import { normalizeLegacyBadgeProps } from './legacy-component';
import { normalizeLegacySvgProps } from './legacy-svg';
import { Box, Flashcard, G, Svg } from './children-components';
import { basicComponents } from './basics';

const COMPONENT_DESCRIPTION_OVERRIDES: Record<string, string> = {
  SearchImage:
    'Display a real http(s) image URL from web_search (include_images: true) or the user; never invent URLs, never pass a search query. Legacy query-only props show a placeholder and never search.',
  Badge:
    'Pill tag；color 只能是 "neutral" | "info" | "success" | "warning" | "danger" | "purple" | "pink"；icon 是可选 lucide 名称。',
  Circle:
    'SVG 圆形；cx、cy、r 必填，几何/线宽/透明度必须是数字（JSX 写 {50}，不要写 "50"）。',
  Ellipse: 'SVG 椭圆；几何/线宽/透明度必须是数字。',
  Rect: 'SVG 矩形；几何/线宽/透明度必须是数字。',
  Line: 'SVG 线段；坐标/线宽/透明度必须是数字。',
  Path: 'SVG 路径；d 是路径字符串，strokeWidth/opacity 必须是数字。',
  Polyline:
    'SVG 折线；points 形如 "0,0 10,5 20,0"，strokeWidth/opacity 必须是数字。',
  Polygon:
    'SVG 多边形；points 形如 "0,0 10,5 20,0"，strokeWidth/opacity 必须是数字。',
  SvgText: 'SVG 文本；x、y、size 必须是数字。',
};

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
  description: `${Chart.description}；点击数据项触发 onItemClick：分类图 { index, category, row }，饼图/环形/径向/单堆叠 { index, category, value, row }，散点 { seriesIndex, pointIndex, seriesName, x, y, z? }`,
  props: chartProps,
  events: ['onItemClick'],
  component: ({ props, on }) => (
    <ChartElement props={props} onItem={(payload) => on('onItemClick', payload)} />
  ),
});

const registeredLocalComponents = [Box, Svg, G, Flashcard];

function normalizeLegacyLocalProps(
  name: string,
  props: Record<string, unknown>,
): Record<string, unknown> {
  if (name === 'SearchImage') {
    const { query, ...rest } = props;
    return {
      ...rest,
      src: typeof rest.src === 'string' ? rest.src : '',
      alt:
        typeof rest.alt === 'string' && rest.alt
          ? rest.alt
          : typeof query === 'string'
            ? query
            : '',
    };
  }
  return name === 'Badge'
    ? normalizeLegacyBadgeProps(props)
    : normalizeLegacySvgProps(name, props);
}

const legacyLocalComponents = [
  Spacer,
  Badge,
  Link,
  Circle,
  Ellipse,
  Rect,
  Line,
  Path,
  Polyline,
  Polygon,
  SvgText,
  Icon,
  SearchImage,
  MathBlock,
  YouTube,
  ...extraChartComponents,
];

/** 第二批组件：复用现有纯 React 实现，不引入 OpenUI 的 DSL 状态与动作上下文。 */
export const extendedComponents: RegisteredComponent[] = [
  ...withGroup('表单与交互', [Form, ...interactiveComponents]),
  ...withGroup('列表与卡片', collectionComponents),
  ...withGroup('宿主能力', hostComponents),
  ...withGroup('图表', [ChartWithEvents]),
  ...withGroup('图形与画布', advancedGraphicsComponents),
  ...withGroup('数据与实时', advancedDataComponents),
  ...withGroup('输入与编辑', advancedInputComponents),
  ...withGroup('媒体增强', advancedMediaComponents),
  ...withGroup('结构与导航', advancedStructureComponents),
  ...withGroup('布局与内容', [
    ...registeredLocalComponents,
    Markdown,
    ...legacyLocalComponents.map((component) =>
      adaptLegacyComponent(component, {
        description: COMPONENT_DESCRIPTION_OVERRIDES[component.name],
        normalizeProps: (props) => normalizeLegacyLocalProps(component.name, props),
      })
    ),
  ]),
  ...withGroup('内容与数据展示', [ImageText, ...officialVisualComponents]),
  ...withGroup('反馈与状态', basicComponents),
];
