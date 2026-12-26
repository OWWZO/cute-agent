# Cute 智能界面运行时任务计划书（JS 单链路 · 构建期）

> 日期：2026-12-24
> 状态：进行中（已在独立 Orca worktree 实施；旧 OpenUI 暂不删除）
> 关系：取代同日 13:21 修订版。差异见第 0 节。

---

## 0. 本轮已拍板（相对 13:21 版方案的变更）

1. **历史 OpenUI 界面不管了。** 不做只读旧渲染器，不做离线转换，不做历史块迁移。删除旧链路后，历史消息里的 OpenUI 块按前端已有的兜底形态呈现即可，不投入额外工作。
2. **先建 JS 链路、搬完所有组件并验证，旧链路先不删。** 本期交付物是“JS 链路可用 + 全组件移植 + 验收通过”；旧 OpenUI 的删除（提示词、解析器、Autofix DSL、`openui:build`）单列为阶段 6，等王看过 JS 链路没问题后再确认执行。
3. **OpenUI 仍然直接退役、不做长期双轨。** 开发期新旧并存只是施工隔离；阶段 6 一旦执行，旧链路整体删除，不留双份提示词/目录/修复链。
4. Graal 服务端编译路线已搁置，本期不涉及。

---

## 1. 目标与非目标

### 目标

- 模型写 JS（JSX 函数体 + 任意同步本地逻辑），输出在 Markdown 围栏代码块里。
- 已有 OpenUI 组件全部注册进 JS 链路注册表，模型写一小段 JS、填参数就能渲染粗组件；计算器/模拟/小游戏类写细粒度 JS 现搭，粗细混排。
- 前端增量编译、沙箱执行、宿主真组件渲染；流式生成中可交互；同消息多块通过 `useValue` 共享状态。
- 出错走现有 Autofix 骨架（45 秒预算、修复缓存、意图落库），提示词与诊断改为针对 JS；修不好降级不白屏。
- 保留懒加载：核心组件常驻提示词，其余组件走目录索引 + `GetUiComponentsTool` 按需加载。
- 全组件（约 116 个）移植完成并通过验收评测后，才进入阶段 6 切换与删除。

### 非目标

- 不做服务端流式编译，不养 Node sidecar。
- 不复制 `openblocks-ui` 代码（MITNC-1.0 非标准许可证），clean-room 重实现，只借设计。
- 不整包引入 `xiaoosi/intelligent-ui`（MIT 可用，但输出格式与运行时不在自己手里），只对照设计。
- 不处理历史 OpenUI 界面兼容（见第 0 节）。
- 本期不做真原生（iOS/Android 原生、桌面原生）；Web 先行，桌面 WebView 直接复用，手机后置。
- 不做图形组件可选批（Scene 拖拽、Motion、PointCloud 预设）——除非阶段 4 发现组件清单缺项需要补。

---

## 2. 现状锚点（已核对，开工前复核）

### 前端（`ui/`）

| 角色 | 路径 |
|---|---|
| Markdown 与 UI 块交替渲染入口 | `ui/src/components/openui/OpenUiMarkdown.tsx` |
| 渲染与校验 | `ui/src/components/openui/OpenUiRender.tsx`、`openUiValidation.ts` |
| 宿主动作桥 | `ui/src/components/openui/openUiActionBridge.ts` |
| 围栏分段 | `ui/src/lib/openui/segments.ts` |
| 组件注册 | `ui/src/lib/openui/library.ts`、`library-official.ts`、`library-legacy.ts` |
| 组件实现（复用对象） | `ui/src/lib/openui/components/*`（`layout.tsx`、`controls.tsx`、`chart.tsx`、`svg.tsx`、`text.tsx`、`table.tsx`、`media.tsx`、`map/*` 等） |
| 内置函数 | `ui/src/lib/openui/functions/*` |
| 本地修复 | `ui/src/lib/openui/normalize.ts`、`repairIntent.ts` |
| 生成脚本 | `ui/scripts/openui-generate.mjs`（`npm run openui:build`） |
| 现有依赖 | `@openuidev/lang-core`、`@openuidev/react-headless`、`@openuidev/react-lang`、`@openuidev/react-ui`、`zod` |

### 后端

| 角色 | 路径 |
|---|---|
| 常驻提示词（约 11KB） | `Cute-agent-domain/src/main/resources/openui/prompt-resident.txt` |
| 组件目录 | `Cute-agent-domain/src/main/resources/openui/components-index.txt`、`components-extended.txt` |
| 懒加载工具 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/openui/GetUiComponentsTool.java` |
| Autofix | 以最新 `master` 实际路径为准，开工时核对 |

### 参考仓库（只读对照）

- `D:\Intelligent UI\intelligent-ui`（xiaoosi，878e4e9）：结构与方案最接近。
- `D:\Intelligent UI\openblocks-ui`（c4baa22）：参考 JSX 形态与 `useValue`。

#### 参考项目与许可边界

| 项目 | 许可证（已核对 LICENSE 文件） | 借鉴什么 | 是否复制代码/文本 |
|---|---|---|---|
| xiaoosi/intelligent-ui | MIT | 分层结构与数据流（围栏分段 → 编译 → 沙箱 → 视图树 → 注册表 → 宿主渲染）；`defineComponent` 注册表形状；迷你 hooks 集合与 `useValue` 语义；流式时容忍残缺树、校验通过再发布的思路 | 不复制。全部按本仓库 React 19 + 现有组件自行实现 |
| XiaoDuoYa/openblocks-ui | MITNC-1.0（MIT + 排除 Anthropic 相关方的限制条款，非 OSI 开源） | 仅行为与概念：JSX 函数体形态、`useValue` 命名与跨块共享语义、运行预算数值（堆 32MiB / 栈 512KiB / 500ms、单消息 8 块）；不从参考项目沿用单块源码字符上限 | 不复制任何源码、提示词、文档、测试或配置文本 |

说明：

- 15 核心与约 116 个组件不是从这两个参考仓库搬的，复用对象是本仓库 `ui/src/lib/openui/components/*` 现有实现，只新增 JS 注册层。
- 借鉴方式为“先写行为规格笔记（只记行为、API 形状、数值），再按本仓库约定自行实现”，实现时不照抄参考源码。
- 若后续确需引入 MIT 项目代码，须在仓库第三方声明文件中保留其版权与许可声明；MITNC-1.0 项目任何内容（含提示词、文档）都不进入本仓库，避免把排除条款带入产品。
- 新引入的开源依赖（Lezer、Sucrase、quickjs-emscripten、Zod 等）在阶段 0/1 各自核对许可证后再加。

> 工作树注意：开工时 `master` 上存在未提交改动（`ui/src/components/ui/collapsible*`、`ui/src/lib/motion.ts` 及若干未跟踪文件）。所有开发在 Orca 独立 worktree 进行，不碰主仓库这些改动。

---

## 3. 架构总图

```
模型流式输出 Markdown + ```cute-ui 围栏块（JSX 函数体）
        │  现有 token 通道不变
        ▼
前端主线程：围栏扫描 → 正文 / UI 块分离
        │
        ▼
编译 Worker（V8）：Lezer 解析残缺代码找最后闭合子树
        │         Sucrase 转译，已闭合子树按源码 hash 缓存，只转新增
        ▼
沙箱 Worker（QuickJS WASM）：执行，迷你 React hooks + useValue
        │         新版本试跑校验，成功才发布，失败保留最后有效版
        ▼
序列化视图树（标签名 + props + children + handler id）
        │
        ▼
主线程：查注册表 → Zod 校验 props → 渲染宿主真 React 组件
        │         点击/输入按 handler id 回沙箱；宿主动作走白名单桥
        │
        └─ 编译/校验/运行时出错 → 结构化诊断 → Java 后端 Autofix
                                       （复用预算/缓存/SEARCH-REPLACE）
                                       修好返回补丁 → 前端重编译
```

编译与执行可同 Worker 分阶段，也可双 Worker；阶段 0/1 实测后定（默认单 Worker，减少消息往返）。

---

## 4. 默认决策（原“待拍板”项，本计划直接采用；有异议随时改）

| 项 | 默认取值 |
|---|---|
| 围栏名 | `cute-ui` |
| 目录/模块命名 | `ui/src/lib/cuteui/`、`ui/src/components/cuteui/` |
| 15 核心组件 | Stack、Row、Grid、Card、Text、Heading、Button、Input、Textarea、Select、Slider、Switch、Checkbox、MetricCard（或现有等价）、Table |
| 图表 / 宿主能力（MapView、SearchImage、MathBlock 等） | 不进首批，阶段 4 全量移植时接入 |
| 诊断触发时机 | 生成结束必触发；生成中闭合后连续失败 ≥2 次提前触发；同 `sourceHash` 去重 |
| 修复轮次上限 | 2 轮 |
| 单块长度 / 单消息块数 | 单块不设字符上限；单消息 ≤ 8 块 |
| 资源预算（参考 openblocks） | QuickJS 堆 32MiB、栈 512KiB、单次更新期限 500ms |
| 活跃 Worker 上限 | ≤6，超限最久未用先销毁并留 JSON 状态快照 |
| payload 上限 | 8KB；`openUrl` 仅 http/https；`toAssistant` 标记来源 |
| UI 来源标识 | 沙箱界面容器加与宿主原生 UI 可区分的样式（具体形态阶段 2 出图确认） |
| 目录生成物 | 进 git（与现有 `openui:build` 产物一致） |
| 验收门槛 | 端到端可用率 ≥90%；Autofix 修复后通过率 ≥95%；token 总量与首个可交互时间有上限（阶段 5 前用基线定绝对值） |
| 评测模型 | 王实际在用模型，同一模型同一温度，每题 3 次 |
| worktree 命名 | Orca 独立 worktree，名称开工时自定 |

---

## 5. 分阶段任务

### 阶段 0：前端编译管线地基（约 1 周）

**任务**

1. 新建 `ui/src/lib/cuteui/`，编译 Worker 入口 `compile.worker.ts`，验证 Vite worker 打包。
2. 引入 Lezer（`@lezer/javascript` jsx dialect）+ Sucrase；量包体积增量并记录。
3. 围栏扫描：复用 `segments.ts` 思路，新围栏 `cute-ui` 与 DSL 围栏区分；正文/UI 交替、多块顺序编号；块 id 稳定（内容 hash 前缀 + 顺序号，流式中不因内容增长换 id）。
4. 残缺代码处理：Lezer 找 `return` 下最后闭合子树，最小化补齐父级闭合标签；补齐失败判为“没写完”，不报错。
5. 只转新增缓存：已闭合子树按源码 hash 缓存转译产物；缓存随块销毁。
6. 编译诊断产出：语法错误行列、错误类型枚举（`incomplete` / `syntax` / `banned-api` / `unknown-component` 占位），供阶段 3 协议使用。
7. 节流：有新闭合节点或间隔 30ms 才触发编译，不逐 token 编译。
8. 单元测试：残缺 JSX 样本集（截断在标签内、属性内、表达式内、字符串内）、闭合子树提取、缓存命中、诊断分类。

**动哪些文件**：新增 `ui/src/lib/cuteui/*`；`ui/package.json` 加依赖；不动现有 `openui` 目录。

**验收**

- 50+ 残缺样本全部正确分类（没写完 vs 写错）。
- 5319 字符看板样例：单次编译中位 ≤2ms，整条流式 13 步 ≤10ms（浏览器实测，非 Node 推算）。
- 包体积增量有实数记录。

**回滚**：纯新增，删目录 + 还原 `package.json`。

---

### 阶段 1：沙箱运行时与视图树协议（约 1–1.5 周）

**任务**

1. 引入 QuickJS WASM（`quickjs-emscripten` 或等价），Worker 内实例化；量冷启动与包体积。
2. 迷你 React：`createElement` 返回普通对象；`useState` / `useReducer` / `useRef` / `useMemo` / `useId` / `useCallback`；**不提供** `useEffect`、`fetch`、定时器、DOM、`import`，调用即产出 `banned-api` 诊断。
3. `useValue(key, initial)`：同消息多块共享状态、订阅更新；key 撞名不覆盖已有初始值，开发期告警进诊断。
4. 视图树序列化：节点 `{tag, props, children, handlers, key}`；props 只允许 JSON 可序列化值；函数 props 一律转 handler id；树深与节点数上限。
5. 事件回发：主线程净化事件（只传 `value/checked/key` 等白名单字段）→ handler id → 沙箱执行 → 新视图树全量推送（高频拖动 rAF 节流）。
6. 试跑发布：新版本先在沙箱候选运行，成功才切换发布并迁移控件状态；失败保留最后有效版。
7. 状态快照与虚拟化：块滚出视口销毁 Worker 只留 JSON 快照，滚回重建恢复；同屏活跃 Worker ≤6。
8. 资源预算与看门狗：源码上限、节点数上限、QuickJS 堆/栈上限、单次更新期限（500ms），超时杀 Worker 保留最后有效版并产诊断。
9. 运行时异常捕获转结构化诊断，不白屏。

**动哪些文件**：新增 `ui/src/lib/cuteui/runtime/*`、`ui/src/components/cuteui/CuteUiBlock.tsx`（先接假组件验证协议）。

**验收**

- 计数器、滑杆联动、跨块 `useValue` 可用；死循环被看门狗杀且页面不冻。
- 30 条 UI 回答滚动不爆内存（活跃 Worker ≤6）。
- 单次交互更新中位 ≤16ms。
- 协议字段本阶段定版，阶段 2 后只增不改。

**回滚**：纯新增，删目录。

---

### 阶段 2：组件注册与 15 核心组件（约 1 周）

**任务**

1. 注册表 API：`defineComponent({name, description, props: Zod schema, component, events})`；注册表同时产出提示词目录数据（阶段 4 生成管线复用）。
2. props 适配规则成文：子组件型签名（`TabItem` / `Series` / `SelectItem` 等）改 `children` 或数组 props；事件回调改 `event` 声明；不可序列化 props（函数、ReactNode 直传）逐个给替代形态。
3. 15 核心组件接入（见第 4 节名单），复用现有 `ui/src/lib/openui/components/*` 实现，只加注册层，不重写视觉。
4. 宿主能力组件占位形态定版；先接 1 个（`SearchImage` 或 `MathBlock`）验证。
5. 提示词 v1（新资源文件，不改旧 `prompt-resident.txt`）：围栏格式、JSX 子集规则、禁用能力清单、15 组件契约、粗组件填参数示例 + 细粒度模拟示例各一；体积控制在现有 ~11KB 量级。
6. 输入焦点与中文输入法：受控输入在视图树更新时保焦点与组字状态，专项测试（拼音组字中途重渲染不丢字）。
7. 苹果风 token 与暗色验证（宿主真组件天然继承）。

**动哪些文件**：新增 `ui/src/lib/cuteui/registry.ts`、`ui/src/lib/cuteui/components/*`（注册层）；复用 `ui/src/lib/openui/library*.ts` 的组件实现；后端新增 JS 链路提示词资源（与旧 `prompt-resident.txt` 并存，仅为施工隔离）。

**验收**

- 用王实际模型手测 10 个典型界面（表单、看板、滑杆计算、卡片列表等）能生成、能交互。
- 中文输入法组字不丢；暗色正常。

**回滚**：纯新增；开发期开关仅作施工隔离。

---

### 阶段 3：宿主桥与后端 Autofix 诊断协议（约 1 周）

**任务**

1. 宿主动作白名单：`toAssistant` / `openUrl` / `copy` 起步，复用 `openUiActionBridge.ts` 现有发送链路；动作须用户手势触发，渲染后自动提交一律拒绝并记诊断。
2. payload 防护：大小上限 8KB、文本注入清洗、`openUrl` 协议白名单。
3. 诊断协议定版：`{blockId, phase: compile|validate|runtime, errorType, line, column, snippet, expected?, sourceHash}`。
4. 触发时机：流式没写完不触发；生成结束仍失败立即触发；生成中闭合后连续失败 ≥2 次提前触发；同 `sourceHash` 去重。
5. 后端 Autofix 改造（**新增 JS 诊断入口，与旧 DSL 入口隔离**）：编译错误、props 校验错误、沙箱运行时错误三类统一结构；修复提示词与 SEARCH/REPLACE 针对 JSX 子集与组件契约新写（纠正 `useEffect` / `fetch` / Tailwind / `import` 等真 React 习惯）；复用 45 秒预算、修复缓存、意图落库骨架。
6. 前端修复回路：收到补丁重编译，成功发布并保留用户已操作状态；修复轮次上限 2 轮后降级最后有效版或纯文本，给用户可见降级形态（不白屏、不转圈到死）。
7. 审批与插话红线复核：修复过程不改变现有审批界面行为，审批期间不允许插话。

**动哪些文件**：新增 `ui/src/lib/cuteui/bridge.ts`、`diagnostics.ts`；后端 Autofix 相关模块扩展（以最新 `master` 实际路径为准）、新增 JS 修复提示词资源。

**验收**

- 语法错、未知组件、props 类型错、禁用 API、运行时异常各 5 例，修复成功率与耗时有实数。
- 自动提交攻击样本被拒绝；降级形态可达。

**回滚**：前端新增文件可删；后端新旧入口隔离，旧 DSL 修复逻辑本阶段不动。

---

### 阶段 4：全组件移植与目录自动生成（约 2–3 周）

**任务**

1. 约 116 个组件签名分批注册：纯视觉批、表单批、图表批、宿主能力批（地图/找图/视频/公式/Timer 等逐个验）；每批注册 + props 适配 + 提示词契约 + 测试。
2. 新建 `ui/scripts/cuteui-generate.mjs`（`npm run cuteui:build`）：从注册表生成核心常驻段、目录索引、扩展定义三份产物，同步后端 JS 链路资源（不动旧 `openui/` 资源）。
3. `GetUiComponentsTool` 适配：新增/切换 JS 链路目录读取口径；旧 DSL 口径本阶段保留不动，等阶段 6 统一删。
4. 文档：组件注册指南、提示词维护说明、诊断码表。

**验收**

- 116 签名清单逐项勾选（豁免须王逐项确认，默认全量）。
- 懒加载往返次数与 token 占用有实数。
- 全量回归测试过；未全量不进入阶段 5。

**回滚**：分批提交，单批可回滚。

---

### 阶段 5：上线前验收评测（约 1 周）

**任务**

1. 题目集 30 题起步：表单回灌、数据看板、滑杆模拟、计算器、卡片列表、图表、地图/找图宿主能力、跨块联动；每题写明验收点。
2. 同题测 JS 链路：同一模型同一温度，各跑 3 次；可附现有 DSL 链路历史指标作参照，判定只看 JS 链路绝对门槛。
3. 指标：首次编译通过率、Autofix 修复后通过率、端到端可用率、输入/输出 token、首个可交互时间、修复轮次与耗时。
4. 门槛判定（默认值见第 4 节）：不过门槛不进入阶段 6，复盘修完重跑。
5. 评测报告落盘，含失败样本原文。

**动哪些文件**：新增 `evals/` 下题目与脚本（以仓库现有 evals 结构为准），不改产品代码。

**验收**

- 报告数字可复现，失败分类清楚，结论明确。

---

### 阶段 6（后续，待王确认后再执行）：切换与旧 OpenUI 删除

> 本期只做到阶段 5。阶段 6 的触发条件：王确认 JS 链路验收通过、愿意切换。

**任务**

1. 切换前打 tag（前后端），准备旧版构建回滚开关并演练一次。
2. 切换窗口：提示词只发 JS 链路，`GetUiComponentsTool` 只返回 JS 目录，Autofix 只接 JS 诊断。
3. 观察期建议 1–2 周；无 P0 后执行退役删除：
   - 前端 `OpenUiMarkdown.tsx` DSL 分支、`segments.ts` DSL 围栏口径、`normalize.ts`、`repairIntent.ts` DSL 逻辑；
   - `library.ts` / `library-official.ts` DSL 注册口径（组件实现本身保留，已由 JS 注册层复用）；
   - `ui/src/generated/openui/`、`openui:build`、`ui/scripts/openui-generate.mjs`；
   - 后端 `openui/prompt-resident.txt`、`components-index.txt`、`components-extended.txt` DSL 版；
   - `GetUiComponentsTool` 旧 DSL 口径；
   - Autofix 旧的 OpenUI Lang 诊断与修复提示词；
   - DSL 专属动作定义；
   - **历史消息不做兼容处理**（见第 0 节）。
4. 删除后全量回归：新消息 JS 链路、懒加载、修复回路。

**验收**

- 切换后成功率不低于阶段 5 门槛；回滚演练成功。
- 退役清单逐项勾选，仓库无 DSL 残留入口。

---

## 6. 关键设计约定

### 视图树协议（阶段 1 定版，之后只增不改）

```ts
type ViewNode = {
  tag: string;                          // 注册表组件名或白名单原生标签
  props: Record<string, JsonValue>;     // 只允许 JSON 可序列化
  children: (ViewNode | string)[];
  handlers?: Record<string, string>;    // 事件名 -> handler id
  key?: string;
};

type SandboxMessage =
  | { type: 'view'; blockId: string; version: number; tree: ViewNode; stateSnapshot: Record<string, JsonValue> }
  | { type: 'action'; blockId: string; action: 'toAssistant' | 'openUrl' | 'copy'; payload: JsonValue; gestureId: string }
  | { type: 'diagnostic'; blockId: string; phase: 'compile' | 'validate' | 'runtime'; errorType: string; line?: number; column?: number; snippet?: string; sourceHash: string };

type HostMessage =
  | { type: 'event'; blockId: string; handlerId: string; event: SanitizedEvent }
  | { type: 'source'; blockId: string; code: string; final: boolean }
  | { type: 'restore'; blockId: string; stateSnapshot: Record<string, JsonValue> };
```

### 注册表 API

```ts
defineComponent({
  name: 'MetricCard',
  description: '数据指标卡，标题加数值加涨跌',
  props: z.object({
    title: z.string(),
    value: z.string(),
    delta: z.number().optional(),
  }),
  events: { onClick: event() },
  component: MetricCard,
});
```

注册表是提示词目录的唯一数据源：`name` / `description` / `props` schema 生成契约文本，避免手写目录与实现漂移。

### 模型输出示例

粗组件填参数：

```cute-ui
function Block() {
  const [picked, setPicked] = useState(null);
  return (
    <Stack gap={12}>
      <MetricCard title="总浏览" value="48,200" delta={12} onClick={() => setPicked('views')} />
      <MetricCard title="点赞" value="3,140" delta={7} onClick={() => setPicked('likes')} />
      {picked && <Button onClick={() => toAssistant('展开讲讲' + picked)}>展开讲讲</Button>}
    </Stack>
  );
}
```

细粒度计算：

```cute-ui
function Block() {
  const [years, setYears] = useValue('loanYears', 20);
  const principal = 1000000, rate = 0.039 / 12, n = years * 12;
  const monthly = principal * rate / (1 - Math.pow(1 + rate, -n));
  return (
    <Stack gap={12}>
      <Slider min={5} max={30} value={years} onChange={setYears} />
      <Text>{years} 年，月供约 {Math.round(monthly)} 元</Text>
    </Stack>
  );
}
```

### 禁用能力清单

编译/沙箱层拦截并产出 `banned-api` 诊断：

- `useEffect`
- `fetch` / `XMLHttpRequest`
- `setTimeout` / `setInterval`
- DOM / `window` / `document`
- `import` / `require`
- `localStorage`
- `eval` / `Function`
- Tailwind `className` 堆样式（样式走组件 props 与白名单 `style` 子集）

### 状态真相源

- 交互状态真相源在沙箱（`useState` / `useValue`），主线程只存快照用于虚拟化恢复。
- 表单提交以 `toAssistant` payload 为准，不回读 DOM。
- 同消息多块共享只走 `useValue` key；跨消息不共享。
- 修复重编译后按 key 与组件身份对齐迁移状态；迁移失败控件重置并记诊断，不静默串状态。

### 输入焦点与中文输入法

- 受控输入在视图树更新时不得重建正在组字的输入节点。
- 策略：key 稳定保节点身份；组字期间（`compositionstart`–`compositionend`）本地值优先、沙箱回写排队到组字结束。
- 阶段 2 专项测试覆盖拼音组字、删除、粘贴。

### 安全红线

- 模型代码只在 QuickJS 沙箱执行，永不进主线程 `eval`；后端永不执行模型代码，只收诊断与源码做修复生成。
- 标签 / props / style / 事件四重白名单，Zod 校验不过不渲染该节点并产诊断。
- 宿主动作须用户手势触发（`gestureId` 校验）；渲染后自动提交拒绝。
- UI 欺骗防护：禁止仿冒登录/支付类文案与组件组合（关键词与组件组合规则进校验）；沙箱界面加视觉来源标识。
- 资源预算全部有上限，超限降级不崩页面。

---

## 7. 性能预算

实测依据（2026-12-24，Node/V8 侧）：Sucrase 单次转译 5319 字符中位约 0.55ms；整条流式 13 次编译+执行约 4.1ms；17051 字符单次约 1.5ms；只转新增子树省约 4.3 倍；Lezer 增量解析复用只省 1.1–1.4 倍（故管线以只转新增为主，Lezer 只做残缺解析）。

| 项 | 预算线 | 超线处置 |
|---|---|---|
| 单次编译（5K 字符级） | 中位 ≤2ms | 查节流与缓存命中，必要时降编译频率 |
| 整条流式编译总 CPU | ≤15ms/条 | 只转新增缓存必开，闭合节点节流 |
| 单次交互更新（沙箱+渲染） | 中位 ≤16ms | 全量推送改 diff、rAF 节流、重计算移宿主组件 |
| 活跃 Worker 数 | ≤6 | 虚拟化销毁、状态快照恢复 |
| 单 Worker 内存 | QuickJS 堆 ≤32MiB | 超限杀 Worker 降级 |
| 前端包体积增量 | 阶段 0/1 实测后定线，建议 gzip ≤600KB 且懒加载 | 首次 UI 块才加载，拆 chunk |
| 修复总耗时 | 复用 45 秒预算 | 超时降级最后有效版 |
| 首个可交互时间 | 阶段 5 定绝对门槛 | 不过门槛不切换 |

---

## 8. 工期总览

| 阶段 | 内容 | 约工期 |
|---|---|---|
| 0 | 前端编译管线地基 | 1 周 |
| 1 | 沙箱运行时与视图树协议 | 1–1.5 周 |
| 2 | 注册表 + 15 核心组件 + 提示词 v1 | 1 周 |
| 3 | 宿主桥 + 诊断协议 + Autofix JS 改造 | 1 周 |
| 4 | 全组件移植 + 目录生成 | 2–3 周 |
| 5 | 验收评测 | 1 周 |
| **小计（本期交付）** | JS 链路可用 + 全组件 + 验收 | **约 7–8.5 周** |
| 6（后续） | 切换 + 旧 OpenUI 删除 | 0.5–1 周 |

---

## 9. 风险

| 风险 | 应对 |
|---|---|
| Lezer/Sucrase 包体积超预算 | 换 acorn 或懒加载编译 Worker；阶段 0 实测数字为准 |
| QuickJS WASM 冷启动超预期 | 懒加载 + 首次出 UI 块时预热时机优化 |
| props 适配比预期难（长尾 116 组件） | 分批提交、单批可回滚；延长阶段 4，不带缺口进阶段 5 |
| 模型写真 React 习惯（useEffect/fetch/Tailwind） | 提示词禁用清单 + 编译/沙箱拦截 + Autofix 纠正；阶段 5 修复成功率纳入门槛 |
| Autofix 对 JS 修复成功率低 | 先只开“生成结束触发”保守模式；不达标不进入阶段 6 |
| 单链路切换无回退轨 | 靠 tag + 旧版构建一键回滚；成功率未达门槛禁止切换 |
| 主仓库脏改动干扰 | 全程在 Orca 独立 worktree，不碰 `collapsible*`、`motion.ts` 及未跟踪文件 |

---

## 10. 开工前置条件

1. 王确认本计划书（第 4 节默认值有异议提出）。
2. 以王电脑最新 `master` 复核第 2 节路径、组件清单与 Autofix 实际模块。
3. Orca 开独立 worktree。
4. 确认电脑 / Tailscale / SSH 状态，浏览器验收用拓展（localhost 验收拓展打不开时先启动 ego 再接管）。

---

## 11. 实施进度（滚动更新）

> 当前 worktree：`cuteui-js-runtime-v2`，分支 `feat/cuteui-js-runtime-v2`，基线本地 `master` `00e58a0df`。

### 阶段 0：已完成

新增文件（`ui/src/lib/cuteui/`）：

- `hash.ts`：FNV-1a 短 hash（缓存键、块 id 前缀）
- `types.ts`：编译诊断与结果类型
- `fence.ts`：`cute-ui` 围栏分段、块顺序编号、稳定块 id
- `completion.ts`：JSX 结构扫描 + 残缺补全（丢正在写的元素、补父级闭合标签、按位置合并括号/标签闭合顺序）
- `banned.ts`：禁用 API 诊断（复用扫描阶段收集的标识符，字符串/注释不误报；含 `className`）
- `transform.ts`：Sucrase 转译 + 按「补全后源码」hash 的转译缓存
- `compile.ts`：`compileSource` 状态机（complete / partial / incomplete / error）+ `CompileCache`
- `compile-client.ts`：编译节流调度（新闭合节点、30ms、final 才编译）+ Worker 传输
- `compile.worker.ts`：编译 Worker 入口
- 测试：`fence.test.ts`、`compile.test.ts`、`compile-client.test.ts`、`_bench.test.ts`

实测（Node 24，本机，2026-12-24）：

- 5343 字符看板样例单次编译中位 **1.6ms**（预算 ≤2ms）
- 同一样例 13 步流式编译总耗时中位 **8.3ms**（预算 ≤10ms）
- 包体积（esbuild min+gzip）：`sucrase` 47.8KB；`@lezer/javascript` 47.9KB；QuickJS wasm 234KB + glue 约 14KB → 合计约 **300KB gzip**（预算 ≤600KB，且首次出 UI 块才加载）
- QuickJS 冷启动（Node）：`getQuickJS()` 23ms，新建上下文 2.3ms
- 以上为 Node 侧数字，浏览器实测待阶段 2 接入 UI 后补

与计划的偏差（需知晓）：

- **Lezer 未用于残缺解析热路径**：实测 5K 字符单次 parse 约 2–3ms（本身超 2ms 预算），且其错误恢复会把 `</Cardy>` 这种错配闭合标签判为合法。改为自研 JSX 结构扫描器负责“找最后闭合子树/补闭合”，Sucrase 负责最终语法裁决。`@lezer/javascript` 依赖已安装但当前未引用（后续需要语法树诊断时可用；不用可移除）。
- 节流判断里的“新闭合节点”用 `</` 与 `/>` 计数增长近似。
- 编译期禁用 API 用扫描收集的标识符判断，属性访问 `foo.fetch` 会被保守命中；模板字符串 `${...}` 内的标识符暂不检测（阶段 1 沙箱运行时兜底）。

### 阶段 1：进行中

已完成：

- `protocol.ts`：`ViewNode` / `SandboxAction` / `SandboxDiagnostic` 视图树协议
- `runtime/prelude.ts`：QuickJS 内迷你 React（`h`、`Fragment`、`useState`、`useReducer`、`useRef`、`useMemo`、`useCallback`、`useId`、`useValue`），动作记录（`toAssistant`/`openUrl`/`copy`），视图树序列化（函数 props → 稳定 handler id），`snapshot`/`restore`，显式禁用 `eval`/`Function`
- `runtime/sandbox.ts`：`SandboxSession`（QuickJS 上下文；32MiB 堆 / 512KiB 栈 / 500ms 期限看门狗；异常→结构化诊断；banned-api 识别；节点数上限 2000；`useValue` 撞名告警只在初始值不一致时产生）
- `runtime/block-runtime.ts`：`BlockTransport` 抽象、`createInProcessTransport`、`BlockRuntimePool`（≤6 活跃 LRU + 快照销毁/恢复）、`BlockController`（试跑发布，失败保留最后有效版）
- `runtime/runtime.worker.ts`、`runtime/worker-transport.ts`：每块独立 Worker 的执行传输
- `components/cuteui/ViewTree.tsx`：占位组件渲染（Stack/Row/Text/Heading/Button/Slider/Input，其余显示占位）
- `components/cuteui/CuteUiBlock.tsx`：块渲染入口（编译产物 → 沙箱试跑发布 → 视图树渲染 → 事件回沙箱）
- 测试：`runtime/sandbox.test.ts`（8 例）、`runtime/block-runtime.test.ts`（4 例）、`ViewTree.test.tsx`（2 例）

阶段 1 收尾项（已完成）：

- 同消息多块 `useValue` 跨 Worker 同步：`MessageRuntime` 在主线程把变化 key 广播给同消息其它块（`sharedUpdates` + `applyShared`），已用两块联动的进程内测试验证
- 高频拖动事件 rAF 节流：`createFrameCoalescer`（同帧只保留最后一次事件），已接入 `CuteUiBlock`
- 视口虚拟化仍待接入真实聊天列表（池已具备快照恢复能力）
- 浏览器内实测冷启动/交互延迟、真实 Worker 打包验证仍待补

### 阶段 2：进行中

已完成：

- `registry.ts`：`defineComponent` 注册表 API（名称 / 描述 / Zod props / 事件清单 / 组件实现），`ComponentRegistry` 查找与校验，`formatComponentSignature` 用 Zod 的 JSON Schema 生成提示词契约（注册表即提示词目录唯一数据源）
- `components/core.tsx`：15 核心组件（Stack、Row、Grid、Card、Text、Heading、Button、Input、Textarea、Select、Slider、Switch、Checkbox、MetricCard、Table）+ `coreRegistry`
- `prompt.ts`：提示词 v1（围栏格式、JSX 子集、hooks / useValue、禁用清单、由注册表生成的组件契约、粗/细两个示例、扩展组件走 GetUiComponentsTool）
- `ViewTree.tsx` 改为注册表驱动：查注册表 → Zod 校验 → 渲染；未知组件 / props 校验失败不渲染该节点并报诊断

与计划的偏差：

- 15 核心里交互控件（Button/Input/Textarea/Select/Slider/Switch/Checkbox）没有直接调用 OpenUI 原组件实现：那些组件绑定在 `@openuidev/react-lang` 的 reactive store / `useOpenUI` 上下文上，脱离 OpenUI Renderer 无法工作。改为按 JS 链路的受控 props + 事件模型写薄封装，复用同一套 `iui-*` 样式类与设计 token；布局与纯展示组件（Stack/Row/Grid/Card/Text/Heading/Table 等）同样沿用现有类名结构，视觉不另起一套。

测试：53 个用例全部通过（含阶段 0/1 与阶段 2 已完成部分），`tsc` 对 cuteui 无报错。

阶段 2 待办：

- 接入真实 OpenUI 组件做逐项视觉核对；宿主能力组件占位（先接 SearchImage 或 MathBlock 之一）
- 用真实模型手测 10 类典型界面；中文输入法组字不丢（CuteUiBlock 受控输入专项）
- 把 `CuteUiBlock` / `MessageRuntime` 接入聊天消息渲染链路（替换/并行于现有 OpenUI 块入口）

### 2026-12-24 续开发进度（v2 worktree）

已完成：

- 聊天入口已接入：`ConclusionSection` 与 `ConversationRowView` 改走 `CuteUiMarkdown`；普通 Markdown/历史 OpenUI 仍由原渲染器处理，旧链路没有删除。
- `CuteUiMarkdown` 完成围栏分段 → 编译 Worker → QuickJS Worker → 注册表渲染 → 事件回沙箱 → 同消息 `useValue` 广播的完整接线。
- 块身份改为“消息作用域 + 块顺序号”：流式从第一个字符开始稳定，不再用会随内容变化的 hash 前缀。
- 沙箱改为事务式试跑：新版本失败会恢复上一版 hook 状态、重新绑定 handler 后再保留最后有效界面；LRU 恢复时同时恢复状态快照和上次有效代码。
- 输入法保护：`Input` / `Textarea` 在 composition 期间只更新本地草稿，结束后才回沙箱；真实 DOM 测试覆盖组字重渲染不丢字、不丢焦点。
- 宿主桥：`toAssistant` / `openUrl` / `copy` 仅在用户事件携带 gestureId 时执行；8KB 上限、http/https 白名单、来源标记均有测试。
- 组件注册表由 15 个扩到 **110 个**：新增表单交互、集合卡片、图表、地图/HTML 宿主、定时器与庆祝等；旧库 111 个顶层名称由注册组件、`TextArea → Textarea` 改名和 17 个子组件形状清单覆盖。
- 新增 `ui/scripts/cuteui-generate.mjs` 与 `pnpm cuteui:build` / `cuteui:check`，从注册表生成核心常驻提示词、扩展索引和扩展契约，并同步到后端 `resources/cuteui/`。
- 后端新增 `autobots.autoagent.ui-protocol` 开关（`openui` 默认，`cuteui` 切换），提示词与 `get_ui_components` 目录按会话协议标记选择；两套协议互斥，不长期并行。
- 切换时已有会话的旧协议快照会在下一次提交时按新配置重建并更新绑定；历史消息本身不迁移。
- 单块源码不设字符上限（2026-12-25 取消原先的 32768 字符限制）；单消息保留 8 块上限；Autofix 前端总预算 45 秒，后端增加 128 条成功修复 LRU 缓存。
- 新增 `ai_agent_cuteui_repair_intent`、仓储/DAO/Mapper 与 `/api/agent/cuteui/repair/intents`；前端成功修复后落库，消息重开先重放。
- 新增 30 题题目集 `evals/cuteui/cases.json` 与 `pnpm cuteui:eval`；固定夹具当前 30/30 编译、渲染、交互验收通过。
- 新增真实浏览器基准 `pnpm cuteui:bench`：本机无头 Chrome 复测编译 Worker 冷启动约 121ms、运行 Worker 冷启动约 155ms、交互中位 0.5ms、P95 1.2ms。
- 修复验收中发现的根因：组件标签改为字符串传入，`Math`/`Map` 不再覆盖 JS 内置对象。
- JS Autofix 新链路：编译/运行时诊断 → `POST /api/agent/cuteui/repair` → 最多 2 轮 SEARCH/REPLACE → 重新编译；修不好保留最后有效版或诊断降级。旧 `/api/agent/openui/repair` 未改。
- 后端新增 `runtime/cuteui` 服务、解析器、独立 Controller 与 `cuteui/repair-system.txt`；默认配置开关关闭，避免未经灰度直接产生模型调用。
- 图表适配修复：5 个旧图表组件仍读取 OpenUI element 形状，适配层现在把 JS 链路普通 `series` JSON 转成该形状，避免柱子/折线为空。
- 暗色浏览器截图发现旧官方组件读 `--openui-*`，手动切暗色只写 `data-theme` 不够；`applyTheme` 现在同步 `data-openui-theme`，主题测试通过，旧组件文字/图表随暗色切换。
- 新增 `pnpm cuteui:accept`：Chrome 实测 110 个组件亮/暗渲染、CDP 中文组字、7 类核心控件交互和 20 个扩展交互组件矩阵全部通过；截图与报告在 `.eval-runs/cuteui/`。
- 真实模型评测器封住回退漏洞：传 `--outputs` 后缺题直接失败，不再悄悄使用固定夹具。
- `db/migrations/20261224_cuteui_repair_intent.sql` 已在本机 MySQL 执行；幂等建表、真实写入、按 key 查询和测试数据清理均通过。
- 30 题验收器改为题面语义断言（`tagsAny`/`propsAny`/`propValues`/`minCounts`/`textPatterns` + 多步 `steps` 交互），修掉了把夹具默认值、数字格式、等价组件写死的假阴性。
- 真实模型 `group/hy` 30 题评测：旧严格夹具口径 14/30（14 个假阴性 + 2 个跨块题被评测输出 Schema 限制为单块）；修正验收口径并允许 `{ blocks: [...] }` 后，仅两题跨块用同一模型重生成、其余 28 题复用首轮输出，结果编译 30/30、渲染 30/30、交互验收 30/30。
- 新增真实浏览器人工验收页 `pnpm cuteui:gallery`（`accept-cuteui-model.html` + `model-gallery.tsx` + `cuteui-model-gallery.mjs`）：30 题走生产同款 `CuteUiMarkdown` 链路，亮/暗切换、分类筛选、查看源码；`--auto` 无头 Chrome 冒烟输出 `model-gallery-report.json` 与 30 张逐题截图。
- 接入真实组件校验后同一批模型输出暴露 3 个真问题：`chart-scatter` 的 `ScatterChart.datasets` 形状不对且校验失败被静默吞掉（只剩空白），`game-guess`/`timer-host` 的 `Text size='small'` 不在 JS 枚举里 → 27/30。
- 根因修复：`formatComponentSignature` 递归输出 Zod 枚举与嵌套对象形状（如 `size?: "xs" | "sm" | "md" | "lg"`、`datasets: array<{ name, points: array<{ x, y }> }>`）；`ViewTree` 的 `checkViewNode`/`collectViewDiagnostics` 产出 `props`/`unknown-component` 诊断，`CuteUiBlock` 展示并上报 `phase: 'validate'` 供 Autofix 消费；评测器接入真实组件校验。
- 用新目录重生成受影响的 6 题（4 个图表 + 猜数字 + 倒计时），其余 24 题复用：评测 30/30、无头 Chrome 真实渲染 30/30、无无效节点/诊断/横向溢出。

验证：

- 前端定向回归：组件目录、注册表、编译、渲染和端到端用例通过；新增 `catalog.test.ts` 与块数上限测试。
- 后端：`CuteUiIntentRepairTest`、`CuteUiProtocolPromptTest`、`CuteUiComponentToolTest` 通过；`Cute-agent-domain -am compile` 通过。
- `tsc --noEmit` 与 `pnpm build` 通过。
- 生产 Worker 实测（Vite 构建产物，gzip level 9）：`compile.worker` 48,876B、`runtime.worker` 13,820B、QuickJS wasm 233,588B，合计约 **296KB gzip**。

仍未完成：

- 110 个组件已完成亮/暗浏览器渲染与截图抽查；27/28 个事件组件的浏览器交互已覆盖，`Map` 标记点击依赖底图加载，仍需宿主人工验收。
- `Map` 之外的交互面已自动化；`pnpm cuteui:accept` 的 CDP 中文组字通过，但 Windows 实际输入法人工最终确认仍未做。
- 真实模型 30 题已完成 `group/hy` 单轮沙箱级评测（30/30），但 3 轮重复评测、模型生成界面在真实浏览器里的人工视觉/交互验收仍待补做。
- 真实浏览器人工验收页已就绪（`pnpm cuteui:gallery`），等待王在浏览器里逐题点击体验确认；`SearchImage` 本地无后端时显示占位。
- Autofix 意图表迁移与本机库直接读写已通过；启动完整后端后的接口端到端验收仍未做。
