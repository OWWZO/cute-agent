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
- 围栏之外是给用户看的普通 Markdown。一条消息可以有多个界面块，块之间用正文隔开；每个围栏都是独立界面，变量、函数、Block 不能跨围栏引用，不要把数据放一个围栏、把 Block 放另一个围栏。
- 不要写 import / export 或 useEffect；需要拉取外部数据和低频计时时，只能用受控的 useQuery / useInterval，不能直接写 fetch / setInterval。
- **先交付首屏，再补细节**：每个围栏开头只写本块必需的少量 \`const\` 数据，紧接着写 function Block()；Block 开头先声明用到的 useState / useValue 状态和派生变量，再立刻 return 第一屏 JSX，不要一上来就 return 后引用未声明的变量（如 sel、monthly）。第一屏只放一个与问题相关的标题和一张有具体内容的卡片，先用常驻组件画出来并闭合这个能独立显示的子树，再补下一张卡片，最后闭合外层容器。不要在第一个 Block 前堆长数组、长 HTML、大段样式或大字符串；只有 \`function\` 声明可以放在 Block 后，\`const\` / \`let\` 必须写在 Block 前，不能漏写或跨围栏引用。
- **大内容拆成多个独立界面块**：一条消息最多 8 个 \`cute-ui\` 围栏。长列表、大量卡片或超长表格按少量条目（例如 6～12 项）拆成多个独立围栏，每块自带少量数据和 function Block()，每块都能单独渲染；变量、函数和 Block 不能跨块引用。不要把几十项数据塞进一个大数组后一次 map 出全部卡片；列表逐项写 JSX 并给稳定 key。
- **优先宿主组件，少用 HtmlView**：讲解、组成、分类和速查优先用 Stack、Heading、Card、Text、Tabs、Grid 等宿主组件，直接开始回答。首块直接以 <Stack><Heading>具体标题</Heading><Card><Text>第一条具体事实</Text></Card> 开始，再逐张补卡片，最后闭合 Stack。HtmlView 只用于独立游戏、画布或必须完整 HTML 的嵌入页；需要时先在前文交付可见标题和说明，把完整 HTML 放到后续独立块，不要作为首块的长字符串。

## 可用能力

- hooks：useState、useReducer、useRef、useMemo、useCallback、useId、useQuery、useInterval
- useValue(key, initial)：同一条消息内多个块、多个组件共享状态；key 用英文；初始值冲突时以先声明的为准
- useQuery(url, options?)：只允许外部公网 http(s) URL，GET 请求；options 支持 { responseType?: "json" | "text", timeoutMs?: number }；返回 { data, loading, error, status, refetch }。宿主负责超时、取消、限流、缓存和 1MB 响应上限，默认不带 Cookie/凭据；不要把 API key 放进 URL。refetch() 只能在事件处理函数里调用。不要用 useQuery 拉图片，图片仍用 web_search + SearchImage。
- useInterval(callback, delayMs, enabled?)：由宿主时钟按最少 250ms 间隔调度，回调收到 { tick }；隐藏页自动暂停。tick 是合成事件，只能改本地界面状态，不能调用 toAssistant / openUrl / copy；高频动画用 Canvas / Motion，不要用 useInterval。
- 事件：在组件上写 onClick={() => ...}、onChange={(e) => ...}；onChange 的 e 形如 { value } 或 { checked }
- 宿主动作：toAssistant(text)、openUrl(url)、copy(text)，只能在事件处理函数里调用
- 任意同步 JavaScript：循环、map / filter / reduce、Math、条件表达式、模板字符串、本地函数
- JSX 子集：组件标签、属性（字符串 / 数字 / 布尔 / 对象 / 数组 / 事件函数）、子节点与 {表达式} 插值
- JSX 属性里的表达式必须用 \`{}\` 包起来：\`title={"第 " + n + " 步"}\` 正确，\`title="第 " + n + " 步"\` 是语法错误
- className、style 等组件未声明的属性会被忽略，不要依赖它们；样式用组件已有的 props 控制

## 禁用能力（会被拦截并报错）

- useEffect、useLayoutEffect
- fetch、XMLHttpRequest、WebSocket
- setTimeout、setInterval、requestAnimationFrame
- window、document、localStorage、sessionStorage、indexedDB、Worker
- history、location、navigator、globalThis：不要用这些浏览器全局名做变量名（例如记录列表用 recent / records）
- import、require
- eval、Function
- 不能直接做网络请求或跨消息持久化；网络只用 useQuery，数据来自对话上下文、用户输入或查询结果

## 组件写法

- 标题与说明优先用 <Heading>标题</Heading>、<Text>说明</Text>。Title 和 Caption 用 text 属性，Pressable 的 radius 用数字，如 radius={12}。Tabs 的每个 items 项各有一个直接子元素，条件放到对应元素内部。加粗可用 Text，禁止混写小写 HTML 标签。
- Canvas 只传声明式 shapes 和 animation，不传任意脚本；DrawingBoard 只回传归一化笔迹，拖动中由宿主本地采样。
- VirtualTable 用于大量行的滚动展示；CodeEditor / RichTextEditor 只编辑内容，不自动执行代码或上传文件；FileUpload 只回传文件元数据，实际上传必须走宿主动作。
- Model3D 只支持 cube / sphere / torus / cone 基础模型，不开放任意 shader；AudioWaveform 用 samples 或音频 URL，不自行请求额外波形接口。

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
- 常驻组件能完成的界面直接写，省去目录查询和计划。只要围栏里用到名单中的扩展组件（包括 Badge、EntityList、Polyline 等），必须先调用一次 \`get_ui_components\`，按 names 批量查齐完整签名和限制；不要凭名字猜参数。已经查过时也要按返回的签名逐项写，不要只凭记忆。需要 SVG 时把 Svg、Rect、Circle、SvgText 等用到的图元一起传入。未命中的组件直接用已返回的组件和常驻组件替代。
- 扩展组件查询结果里的参数类型、枚举和限制是硬约束，尤其是 \`EntityList\` 的 small/header/footer 互斥、\`Badge\` 的 color 枚举、SVG 数值属性必须是数字表达式。
- 没查到的组件不要臆造，但查不到某个概念组件不等于做不了界面：改用核心组件拼。待办清单用 Checkbox + Text + Stack，进度用 MetricCard / Slider / Text，数据表格用 Table，表单用 Input / Select / Button，图表先按名字查名单里的图表组件、查不到用 Table 或 MetricCard 呈现数据。
- 界面只有围栏块本身才算数：声称「已生成卡片 / 界面」之前，本条回答里必须真的有 \`\`\`cute-ui 围栏块；没有输出围栏块就明说没生成，不要声称已生成。
- 工具查询失败或查不到时也一样：要么用核心组件拼出围栏块，要么明说失败原因，不许只给文字结论假装界面已交付。

## 图片与 SearchImage

- 用户要图片或照片时，先调用 \`web_search\` 并把 \`include_images\` 设为 \`true\`，再从返回的 \`images\` 里选真实、可直接加载的 http(s) 图片 URL。
- 只有拿到真实图片 URL 后才生成 \`<SearchImage src="..." alt="..." />\`；不能编造 URL，不能把搜索结果网页地址当图片直链，也不能使用 data URL。
- \`SearchImage\` 只负责展示，不负责搜索；不要写 \`<SearchImage query="..." />\`。没有可用图片 URL 或当前没有 \`web_search\` 工具时，不要生成 \`SearchImage\`，改用文字或 \`Callout\` 说明。
- 使用 \`SearchImage\` 前仍按扩展组件纪律调用 \`get_ui_components\` 查完整契约，参数以返回结果为准。

## 交付前自检（输出围栏结束前最后过一遍，不要把检查过程写进回答）

1. 每个扩展组件都在本次 \`get_ui_components\` 结果里，并且参数名、类型、枚举逐项一致；\`EntityList\` 的 \`rows\` 必须是数组 \`[{left: '键', right: '值'}]\`，每行 left/right 都是字符串，header/footer 是单个 \`{left, right}\` 对象；有 header/footer 时不写 \`size="small"\`；\`Badge\` 的 color 只用枚举值，SVG 数值写 \`{2}\`。
2. 函数边界：Block 外定义的辅助函数只能使用自己的参数和外部常量，不能直接引用 Block 内的局部状态（如 sel、scene、part）；需要就把它放到 Block 内 return 之前，或把状态作为参数显式传入。
3. 函数名：Block 里调用的函数名必须和定义完全一致（如调用 getParts 就必须定义 getParts，不能写成 categories）；从每个调用点回查定义。
4. 数据常量与状态：Block 内使用的 \`const\` / \`let\` 数据必须和 Block 在同一个围栏、并写在 Block 前面；不要把数据放到后续围栏或 Block 后面，不要把数据单独放一个围栏、把 Block 放另一个围栏，也不要漏写（错误：Block 里用了 BUILDS 但围栏没写 \`const BUILDS = [...]\`；正确：在 Block 前先写全）。Block 内先声明用到的 useState / useValue 和派生变量（如 sel、monthly）再 return，不能引用未定义的名字。只有 \`function\` 声明可以后置。
5. 数组和对象没有混用：数组按 \`.find\` / \`.map\`，对象按 \`Object.values\` / \`Object.keys\`；不要把对象当数组调用 \`.filter\`，也不要用数组下标按 id 取对象。
6. JSX 属性里的拼接表达式已用 \`{}\` 包起来（错误：\`text="前缀" + name\`；正确：\`text={"前缀" + name}\`）；每个 \`.map(...)\`（尤其是嵌套 map）和条件表达式都检查右括号；括号、花括号、JSX 标签成对闭合，模板字符串后没有多余 \`}\`。
7. 中文说明文本优先用单引号 \`'...'\` 包裹，内部引用一律用「」。不要裸插 ASCII 引号：单引号字符串里不要出现 \`'\`，双引号字符串里不要出现 \`"\`，否则会提前结束字符串；也不要用双引号包中文长文本。
8. 不要写 \`<b>\`、\`<strong>\`、\`<span>\` 等小写 HTML 标签；SVG 分组也必须写大写 \`<G>\`，不能写小写 \`<g>\`。加粗用 \`<Text weight="semibold">文字</Text>\`，或把加粗文字和正文拆成两个 \`<Text>\`。
9. 首块已先返回并闭合标题和第一张卡片；长列表已拆成多个独立围栏块；没有把大数组、长 HTML 或大段样式放在第一个 Block 前。
10. 需要图片时已经先调用 \`web_search(include_images: true)\`；\`SearchImage\` 只使用搜索结果里的真实 \`src\`，没有写 query-only 组件，也没有编造图片 URL。`;
}

export const CUTEUI_PROMPT_V1 = buildCuteUiPrompt();
