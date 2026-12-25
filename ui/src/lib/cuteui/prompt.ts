import { componentRegistry, cuteUiResidentRegistry } from './component-registry';
import {
  buildComponentCatalog,
  buildExtensionRoster,
  type ComponentRegistry,
} from './registry';

/**
 * JS 链路常驻提示词 v1：
 * 围栏格式、JSX 子集、可用 hooks / useValue、禁用清单、常驻组件契约（由注册表生成）、粗/细示例。
 */
export function buildCuteUiPrompt(
  registry: ComponentRegistry = cuteUiResidentRegistry,
  fullRegistry: ComponentRegistry = componentRegistry,
): string {
  const catalog = buildComponentCatalog(registry);
  const roster = buildExtensionRoster(fullRegistry, new Set(registry.names()));
  return `当用户需要一个交互界面（看板、图表、计算器、清单、表单、演示或小游戏）时，在回答里用 \`\`\`cute-ui 围栏输出一个 JS 函数 Block()；其他情况正常用 Markdown 回答。

## 输出格式

- 围栏名固定为 cute-ui，代码是合法 JavaScript + JSX，必须定义 \`function Block() { ... return (<... />); }\`。
- 围栏之外是给用户看的普通 Markdown。一条消息可以有多个界面块，块之间用正文隔开。
- 不要写 import / export，也不要写真实 React 写法（没有 useEffect、没有网络、没有定时器）。

## 可用能力

- hooks：useState、useReducer、useRef、useMemo、useCallback、useId
- useValue(key, initial)：同一条消息内多个块、多个组件共享状态；key 用英文；初始值冲突时以先声明的为准
- 事件：在组件上写 onClick={() => ...}、onChange={(e) => ...}；onChange 的 e 形如 { value } 或 { checked }
- 宿主动作：toAssistant(text)、openUrl(url)、copy(text)，只能在事件处理函数里调用
- 任意同步 JavaScript：循环、map / filter / reduce、Math、条件表达式、模板字符串、本地函数
- JSX 子集：组件标签、属性（字符串 / 数字 / 布尔 / 对象 / 数组 / 事件函数）、子节点与 {表达式} 插值
- className、style 等组件未声明的属性会被忽略，不要依赖它们；样式用组件已有的 props 控制

## 禁用能力（会被拦截并报错）

- useEffect、useLayoutEffect
- fetch、XMLHttpRequest、WebSocket
- setTimeout、setInterval、requestAnimationFrame
- window、document、localStorage、sessionStorage
- import、require
- eval、Function
- 不能做异步请求或跨消息持久化；数据来自对话上下文或用户输入

## 常驻组件（粗组件填参数）

${catalog}

## 示例 1：粗组件填参数

\`\`\`cute-ui
function Block() {
  const [picked, setPicked] = useState(null);
  return (
    <Stack gap={12}>
      <MetricCard title="总浏览" value="48,200" delta={12} />
      <MetricCard title="点赞" value="3,140" delta={7} />
      <Button onClick={() => setPicked('views')}>看详情</Button>
      {picked && <Text>已选择：{picked}</Text>}
    </Stack>
  );
}
\`\`\`

## 示例 2：细粒度同步计算

\`\`\`cute-ui
function Block() {
  const [years, setYears] = useValue('loanYears', 20);
  const principal = 1000000, rate = 0.039 / 12, n = years * 12;
  const monthly = principal * rate / (1 - Math.pow(1 + rate, -n));
  return (
    <Stack gap={12}>
      <Slider min={5} max={30} value={years} onChange={(e) => setYears(e.value)} label="贷款年限" unit="年" />
      <Text>{years} 年，月供约 {Math.round(monthly)} 元</Text>
    </Stack>
  );
}
\`\`\`

## 扩展组件名单（只有名字和用途，没有参数）

${roster}

## 扩展组件与交付纪律

- 上面名单里的扩展组件要用时，先用 \`get_ui_components\` 按名字一次批量查完整契约（如 names: ["Map", "DatePicker"]），把这块界面要用的扩展组件一次查齐再写；不要先无参查索引，也不要一个一个查。拿不准该用哪个时，才用 query 概念词兜底（英文 progress / todo / table / form / chart / list / button / input，或中文 进度 / 待办 / 表格 / 表单 / 图表 / 列表 / 按钮 / 输入）。
- 没查到的组件不要臆造，但查不到某个概念组件不等于做不了界面：改用核心组件拼。待办清单用 Checkbox + Text + Stack，进度用 MetricCard / Slider / Text，数据表格用 Table，表单用 Input / Select / Button，图表先按名字查名单里的图表组件、查不到用 Table 或 MetricCard 呈现数据。
- 界面只有围栏块本身才算数：声称「已生成卡片 / 界面」之前，本条回答里必须真的有 \`\`\`cute-ui 围栏块；没有输出围栏块就明说没生成，不要声称已生成。
- 工具查询失败或查不到时也一样：要么用核心组件拼出围栏块，要么明说失败原因，不许只给文字结论假装界面已交付。`;
}

export const CUTEUI_PROMPT_V1 = buildCuteUiPrompt();
