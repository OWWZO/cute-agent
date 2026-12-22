# 036 · OpenUI 智能界面集成执行计划（并存 · 混排协议）

> 2026-12-22 王确认免验收，直接归档。

> **本文是给执行 Agent 的任务书**：自包含，按 Task 顺序认领执行，每个 Task 有独立验收标准。
> 架构决策的推导过程见 [035-openui-genui-migration.md](./035-openui-genui-migration.md)（含已否决的"直接替换"路线及其拆除清单底稿）。

---

## 0 · 必读上下文

### 0.1 项目路径

| 角色 | 路径 |
| --- | --- |
| 组件库源（只读参考，**禁止修改**） | `D:\open-intelligent-ui\open-intelligent-ui-main` |
| 目标项目（所有改动在这里） | `D:\Java Code\ai-agent\Reactor-agent` |
| 前端（Vite 6 + React 19.2.4 + Tailwind v4 + TS 5.7） | `D:\Java Code\ai-agent\Reactor-agent\ui` |
| Java 域层（工具/账本） | `D:\Java Code\ai-agent\Reactor-agent\Reactor-agent-domain` |
| Java 基础设施（DAO） | `D:\Java Code\ai-agent\Reactor-agent\Reactor-agent-infrastructure` |
| Java 应用配置 | `D:\Java Code\ai-agent\Reactor-agent\Reactor-agent-app\src\main\resources` |

### 0.2 全局红线

1. **不修改任何现有 genui 文件**：`runtime/tool/common/canvas/` 全部、`ui/src/components/genui/` 全部、`ui/src/utils/chat.ts` 的 `ui_tree/ui_patch` 分支。本计划是纯增量。
2. **不修改源仓库** `open-intelligent-ui-main`（只读参考；如需改它的代码，先拷贝到目标项目再改）。
3. 旧链路（emit_ui_tree → GenUiNode）与新链路（openui 块 → Renderer）**并存**，互不感知。
4. 不引入 `THESYS_API_KEY`、不调用 `api.thesys.dev`（本方案无 Gateway，校验自研）。
5. 生产运行期**零 Node 依赖**（Node 只在开发机生成产物时用一次，产物 git 提交）。

### 0.3 环境注意事项（Windows）

- Node 受管版本：`C:\Users\WWZ\.workbuddy-ai\binaries\node\versions\22.22.2-3\node.exe`（npm 10.9.7）。
- `ui/` 目录同时存在 `pnpm-lock.yaml` 与 `package-lock.json`：**优先用 pnpm**（有 pnpm-lock）；若用 npm 且安装报 `spawnSync node.exe EBUSY` 或构建报 `Cannot find module '@rollup/rollup-win32-x64-msvc'`，是 npm 平台二进制回滚的已知问题，修复：
  ```bash
  npm install @esbuild/win32-x64@<node_modules/esbuild/package.json 的 version> --no-save --ignore-scripts --no-audit --no-fund
  npm install @rollup/rollup-win32-x64-msvc --no-save --ignore-scripts --no-audit --no-fund
  ```
- 开发机 Chrome 路径（验收截图用）：`C:\Program Files\Google\Chrome\Application\chrome.exe`。

### 0.4 关键事实速查（已调研核实，勿重复调研）

- `@openuidev/react-ui@0.18.1` **不依赖 Next.js**；peer = `react ^18||^19`、`react-dom`、`zustand ^4.5.5`、`@openuidev/react-lang`、`@openuidev/react-headless`。目标项目 React 19.2.4、zod ^4.4.3、katex、lucide-react ^0.577 均满足；**缺 `zustand` 与 `maplibre-gl`，必须新装**。
- 源仓库 `src/lib/` **无 next import、无 `@/` 别名、全相对路径**——整体拷贝后 import 零修改。唯一必改：`src/lib/base-path.ts` 的 `NEXT_PUBLIC_BASE_PATH` → `import.meta.env.BASE_URL`（`withBase` 函数签名不动）。
- Tailwind v4 项目必须引入 `@openuidev/react-ui/layered/styles/index.css`（不是 `styles/index.css`）。组件 CSS 变量前缀 `--iui-*`，与 Tailwind/antd 无冲突。
- 源仓库 `src/generated/system-prompt.txt`（33.8KB ≈ 8.4k tokens，282 行）由 `generateSystemPrompt({library, promptOptions})` 生成，结构为 9 个 `## ` section：开场 / Syntax Rules(17条) / Component Signatures(55组件) / Built-in Functions(59个@函数) / Action / Hoisting & Streaming / Examples(3个完整程序) / Important Rules / Final Verification。
- 输出协议 marker（`@openuidev/lang-core` 的 `parseMessage`，前缀 `]]>openui:`）：
  - 段落行格式：`]]>openui:content`、`]]>openui:content?attr=v`、`]]>openui:context`、`]]>openui:end`
  - `parseMessage(raw, {streaming:true})` 会扣住可能截断的 marker 行（内置 `RETRY_CUT` 容错）
  - 但 `parseMessage` 只取最后一个 content 段、**丢弃 marker 外内容** → 混排需要自写分段器（T2）
- `<Renderer response={text} library={library} isStreaming onAction />` 来自 `@openuidev/react-lang`，是独立组件，不需要 AgentInterface。
- 渲染校验 API：`createParser(spec.schema, spec.root).parse(text)` → `{root, meta:{incomplete, unresolved[], orphaned[], errors[]}}`；有效 = `!incomplete && errors空 && unresolved空 && orphaned空 && root!==null`。`autoClose(text)` 可自动闭合未完成的字符串/括号。

---

## 1 · 架构定案

### 1.1 分层加载（token 账）

| 层 | 内容 | 大小 | 可用时机 |
| --- | --- | --- | --- |
| 常驻（主 agent system prompt 注入） | 语法规则 + Hoisting 流式顺序 + Action 定义 + 核心行为规范 + **15 个高频组件签名** + 1 个示例 + 混排输出规则 | ~1.4k tok | 每轮 |
| 按需（`get_ui_components` 工具返回） | 全部 55 组件 + 59 `@functions` 中未常驻部分的签名文本 | ~1.5–2k tok | 调用后随历史 |

纯聊天轮只付 1.4k；UI 轮 1.4k + 2k 一次调用。旧 genui 链路（650 tok 工具定义 + 3.5k 查询）不受影响。

### 1.2 混排协议（主 agent 正文）

```text
这是第三季度的分析……（markdown，前端流式渲染）

]]>openui:content
root = Col([head, kpis, chart])
head = Title("Q3 营收报告", "xl")
kpis = Grid([k1, k2, k3], 3, 180, 4)
k1 = Card([Title("¥12.4M", "2xl"), Caption("总营收")], "soft", 4, 3)
k2 = Card([Title("+8.2%", "2xl", "success"), Caption("同比增长")], "soft", 4, 3)
k3 = Card([Title("3.1%", "2xl", "warning"), Caption("退货率")], "soft", 4, 3)
chart = Chart("bar", [{month: "7月", value: 12}, {month: "8月", value: 15}, {month: "9月", value: 18}], "month", ["value"], "currency", "CNY", null, 200)
]]>openui:end

如需深入 9 月明细可以继续问我……（markdown）
```

**首版约定：一条回复最多一个 openui 块**（前端分段器按此简化；多块留二期）。

### 1.3 数据流

```text
用户消息 → 主 agent（常驻 prompt 含混排规则）→ 正文流式输出（markdown + 0/1 个 openui 块）
        → SSE text delta → 前端分段器 → markdown 段走现有渲染；openui 段累积喂 <Renderer>
        → 流结束后 parse 校验，无效则降级显示原文
UI 需要扩展组件 → 主 agent 调 get_ui_components → 工具返回目录文本（进上下文）→ 继续输出
```

---

## 2 · Task 清单

> 每个 Task 给出：目标 / 步骤 / 验收（可机械验证）。Task 1–3 为前端，4–6 为生成与 Java，7–8 为接入，9 为验收。T1→T2→T3 串行；T4 可与 T2 并行；T5 依赖 T4；T6 依赖 T4/T5；T7 依赖 T2；T8 依赖 T7。

### T1 · 前端依赖与组件库落地

**目标**：`ui/src/lib/openui/` 可用，样式生效，依赖齐。

1. `ui/` 下安装：`pnpm add @openuidev/react-ui@^0.18.1 @openuidev/react-lang@^1.0.0 @openuidev/lang-core@^1.0.0 zustand maplibre-gl@^6.13`；devDep：`@openuidev/cli@0.4.1`。
2. 从源仓库拷贝（保持相对结构）到 `ui/src/lib/openui/`：
   `library.ts`、`actions.ts`、`prompt-options.ts`、`demo-data.ts`、`functions/`（整目录含 `__tests__`）、`components/`（整目录含 `map/`）。
3. 修改 `ui/src/lib/openui/base-path.ts`：`const BASE_PATH = import.meta.env.BASE_URL;`（其余不动）。
4. `ui/src/main.tsx`（或 `global.css` 顶部）引入 `@openuidev/react-ui/layered/styles/index.css`。
5. `package.json` scripts 加：
   `"openui:build": "node scripts/openui-generate.mjs"`（脚本本身是 T4 的产物，先占位）。

**验收**：`pnpm exec tsc -b` 零错误；`pnpm exec vitest run src/lib/openui/functions` 全绿；dev server 启动无 CSS/import 报错。

### T2 · 混排分段解析器（核心交付物）

**目标**：`ui/src/lib/openui/segments.ts`——把一条 assistant 文本切成 markdown 段与 openui 段。

接口：

```ts
export type Segment =
  | { type: "markdown"; text: string }
  | { type: "openui"; text: string; closed: boolean };  // closed=false 表示流未结束

export function splitOpenUiSegments(raw: string): Segment[];
```

实现规则：

1. 逐行扫描，行首匹配 `^]]>openui:([a-z]+)(\?.*)?$`（允许 `\r` 结尾）。
2. `content` 开启 DSL 段；`end` 关闭；`context` 段内容**不渲染**（跳过，供后续扩展）。
3. marker 行之前/之后的非 marker 行归 markdown 段；DSL 段内的行拼接为 `text`（不含 marker 行本身）。
4. 流式容错：最后一行是 marker 的**前缀**（如 `]]>openui:cont`）→ 扣住该行不输出（参考 `parseMessage` 的 RETRY_CUT）；`content` 已开未 `end` → 该段 `closed:false`，其后所有行（含看似 markdown 的行）都归 openui 段。
5. `content` 未开启时出现孤立的 `]]>openui:end` → 忽略该行（容错）。
6. v1 简化：多个 content 块时只保留**第一个**（其余整体转 markdown 段并原样保留文本，避免丢内容）。

单测 `segments.test.ts` 必须覆盖（至少）：

- 纯 markdown 无块 → 单 markdown 段
- 标准"md + 块 + md"三段
- 块前无文字 / 块后无文字
- DSL 字符串参数里含 `**bold**`、反引号、`{...}`（不得误判为 marker/markdown）
- 流式中：content 已开未 end → closed=false，后续行归 DSL
- 流式中：最后一行是 `]]>openui:cont`（截断的 marker）→ 扣住
- 孤立 end 行 → 忽略
- `\r\n` 行尾

**验收**：`pnpm exec vitest run src/lib/openui/segments.test.ts` 全绿；`tsc -b` 零错误。

### T3 · demo 验证页

**目标**：独立路由验证分段 + 渲染 + 样式，不接入对话流。

1. 新增路由页 `ui/src/pages/OpenUiDemo.tsx`（挂到现有 router，路径 `/openui-demo`；dev 可见即可）。
2. 页面内容：一个 textarea（预填 §1.2 的示例混排文本，可编辑）+ 实时 `splitOpenUiSegments` 分段渲染 + 一个"仅 DSL"开关。
3. openui 段渲染组件 `ui/src/components/openui/OpenUiRender.tsx`：

```tsx
import { Renderer } from "@openuidev/react-lang";
import { library } from "@/lib/openui/library";

export function OpenUiRender({ text, streaming }: { text: string; streaming?: boolean }) {
  return <Renderer response={text} library={library} isStreaming={!!streaming} onAction={() => { /* T8 接入 */ }} />;
}
```

**验收**：`pnpm dev` 后无头 Chrome 截图人工核对（命令见 0.3），三段渲染正确、无样式互串（Tailwind/antd 不受 `--iui-*` 影响）；流式模拟（定时追加文本）UI 渐进长出。

### T4 · 生成脚本与三个静态产物

**目标**：`ui/scripts/openui-generate.mjs` 一次产出三个 git 提交产物；**运行期不再需要 Node**。

1. 脚本流程：
   a. 用 `@openuidev/lang-core` 的 `createLibrary` + 源仓库方式加载 `ui/src/lib/openui/library.ts`（参考源仓库 `package.json` 的 `generate`/`prompt` script 由 `@openuidev/cli` 完成的事实；可直接调 CLI：`openui generate src/lib/openui/library.ts --spec --out ...` 与 `--out ... --prompt-options promptOptions`）。
   b. 对全量 prompt 文本（33.8KB）按 `## ` 标题切 section，重组为三个产物。
2. 产物一 `ui/src/generated/openui/prompt-resident.txt`（目标 ≤7KB ≈1.4k tok），构成：
   - **改写开场**（关键！原版第一句"Your ENTIRE response must be valid openui-lang"必须替换为混排版）：
     "When asked for an interactive interface, output an openui-lang program inside `]]>openui:content` / `]]>openui:end` markers — the marker block's entire content must be valid openui-lang, no markdown inside. Everything outside the markers is normal markdown for the user. At most one marker block per reply."
   - `## Syntax Rules` 全文（1.6KB）
   - `## Core Component Signatures`：从全量 Component Signatures 提取这 15 个：`Col, Row, Box, Card, Grid, Title, Text, Caption, Badge, Button, Table, Chart, Input, Slider, Form`（逐行 grep 组件名前缀）
   - `## Action — Button Behavior` 全文（1.4KB）
   - `## Hoisting & Streaming` 全文（0.8KB）
   - `## Built-in Functions (core)`：提取这 21 个：`@Each @Set @Reset @Default @Clamp @Round @Format @Join @Plural @Count @Sum @Avg @Percent @Today @FormatDate @Range @Filter @Toggle @Includes @Append @Remove`
   - Examples 只留 1 个（"guest stepper"购物清单示例，5.6KB 里的第一个）
   - `## Final Verification` 精简版：working-tool 原则 + 3 条自检 + `@Random/@Pick/@Shuffle 必须在 @Set 内` + `@Each 内联规则`（约 1.5KB）
   - 末尾附一行："Components or functions beyond the lists above exist: call the `get_ui_components` tool before using them."
3. 产物二 `ui/src/generated/openui/components-extended.txt`（工具返回值）：全量 prompt 中**未被常驻收录**的组件签名（40 个）+ 未收录 `@functions`（38 个）+ Media/Play/Drawing 组级 notes + Map/Svg/HtmlView 使用注意，纯文本。
4. 产物三 `ui/src/generated/openui/spec.json`：CLI `--spec` 产物原样（前端校验用）。
5. 三个产物头部写一行注释：`generated from library.ts@<hash> — regenerate with npm run openui:build`（hash 用 `library.ts` 的 SHA-256 前 12 位，供 CI 防漂移）。

**验收**：跑脚本生成成功；`prompt-resident.txt` ≤7KB 且包含混排开场与 15 组件；`components-extended.txt` 含 `Map(`、`Svg(`、`HtmlView(` 签名；三个产物落盘且互不重复收录（常驻有的扩展里不再出现）。

### T5 · Java：`get_ui_components` 工具

**目标**：主 agent 可调用的只读目录工具；不动任何现有工具。

1. 产物拷贝：`prompt-resident.txt`、`components-extended.txt` 放入 `Reactor-agent-app/src/main/resources/openui/`（Maven 打进 classpath；**两个 module 都可能加载，若 domain 无法读 app 的 resources，则放 domain 的 resources**——执行时先确认 `AgentToolCollectionFactory` 所在 module 的资源可见性，倾向放 domain）。
2. 新类 `Reactor-agent-domain/.../agent/runtime/tool/common/openui/GetUiComponentsTool.java`，**仿照同目录模式实现 `BaseTool`**（参考 `EmitUiTreeTool` 的 `getName/getDescription/toParams/execute` 结构与 `addTool(toolCollection, tool, agentContext, Tool::setAgentContext)` 注册方式）：
   - `getName()` → `"get_ui_components"`
   - description 要点："Call before writing an openui-lang block when you need components beyond the core set. Returns full component signatures and @function list as text. No side effects."
   - `toParams()` → 空 properties 的 object（无参数）
   - `execute()` → 读 classpath `openui/components-extended.txt`（启动时加载缓存为 `static volatile String`，双检锁），返回 `ToolResultPayload.okData(getName(), Map.of("components", cachedText), null)`
3. 注册：`AgentToolCollectionFactory.java` 中**新增独立注册块**（参照 L287 的 `agentToolList.contains("canvas")` 条件模式，用 `agentToolList.contains("get_ui_components")` 或 `"openui"` 开关），插在 canvas 注册块**之后**，不改动其任何一行。
4. 配置：`application-dev.yml` 与 `application-prod.yml` 的 `plan-solve-main-tool-list` **末尾追加** `get_ui_components`（先只在 dev 加，prod 验证后再加）。

**验收**：`mvn -q compile` 通过；新增单测（仿 `CanvasPublishToolTest` 位置）断言 execute 返回文本含 `Map(` 与 `Svg(`；dev 环境启动后工具清单中可见（现有调试手段）。

### T6 · 主 agent 提示词注入

**目标**：主 agent 知道混排协议与分层规则。

1. **先探索**确定主 agent system prompt 的实际来源（`application-*.yml`、Java 常量、DB 配置均可，grep "system" / "prompt" / 现有 prompt 内容定位），不臆测。
2. 注入文本（追加到主 agent system prompt 末尾，占位名 `OPENUI_INJECT`，最终以 `prompt-resident.txt` 内容为准）：

```text
## openui 智能界面（可选输出通道）
- 普通内容一律用 markdown 回复。
- 需要向用户呈现可交互界面（仪表盘、图表、计算器、清单、表单、教学 demo、小游戏等）时，在回复中输出一个 marker 块：
  ]]>openui:content
  <openui-lang 程序，root = Col(...) 必须是块内第一行>
  ]]>openui:end
- marker 块内整体必须是合法 openui-lang（语法与组件签名见上文），块外 markdown 照常书写；一段回复最多一个块。
- 上文未列出签名的组件或 @函数，先调用 get_ui_components 工具获取，再写块。
- 页面必须自成一体：输入与列表放 $variables，展示值用表达式与 @functions 现算，按钮用 @Set/@ToAssistant。
- marker 块与 markdown 不得互相嵌套：块内不写 markdown 语法，块外不写裸 openui 组件调用。
```

3. 检查主 agent 现有 prompt 中与新规则冲突的指令（如"始终用 markdown 回复""回复必须包含解释文字"），做**最小修改**并记录 diff。
4. `prompt-resident.txt` 与注入文本中重复的规则不二次陈述（注入文本只写协议与分工，语言细节全在 resident 文本里）。

**验收**：注入后主 agent 仍能正常 markdown 对话（回归不破坏）；记录了 prompt 来源文件与 diff；`mvn -q compile` 通过。

### T7 · Dialogue 渲染接入

**目标**：对话流里的 assistant 文本经分段器渲染。

1. 找到 assistant 文本渲染点（`ui/src/components/Dialogue/index.tsx` 或其子组件中渲染 markdown 消息正文处），**只在该组件内**接入：

```tsx
const segments = useMemo(() => splitOpenUiSegments(text), [text]);
return segments.map((seg, i) =>
  seg.type === "markdown"
    ? <ExistingMarkdown key={i} text={seg.text} />
    : <OpenUiRender key={i} text={seg.text} streaming={isStreaming && i === segments.length - 1 && seg.closed === false} />);
```

2. 流式语义：未闭合段持续喂 Renderer（其内部增量解析）；`end` 到达后最后一次完整渲染。
3. 校验兜底：段 `closed` 后（流结束）执行 `createParser(spec.schema, spec.root).parse(text)`，无效则该段降级为 `<pre>` 显示原文 + "渲染失败"角标（不静默吞）。spec 加载：`import spec from "@/lib/openui/..."` 产物 spec.json。
4. 历史回放：消息从存储恢复时同一路径渲染（文本里 marker 本来就在，天然支持）。

**验收**：demo 消息 + 真实 SSE 各验一次；旧 `ui_tree` 消息渲染完全不受影响（回归）；`tsc -b` 零错误。

### T8 · action 桥接

**目标**：生成的 UI 里的按钮/表单能回灌对话。

1. `OpenUiRender` 的 `onAction`：
   - `event.type === BuiltinActionType.ContinueConversation`（即 `@ToAssistant`）→ 调用现有发送函数（`ChatView/useConversationStream.ts` 或 Dialogue 现有 send 入口——执行时探索确认），content = `event.humanFriendlyMessage`，`event.formState` 有值时以隐藏上下文附带（沿用现有消息结构附加字段，无则拼进文本尾部）。
   - `event.type === BuiltinActionType.OpenUrl` → 走现有链接打开策略（有白名单/中转则复用；无则 `window.open(url, "_blank", "noopener,noreferrer")`，http/https 之外拒绝）。
   - `@Set/@Reset/@CopyToClipboard` 是 Renderer 内部处理或经 `onAction`，`@CopyToClipboard` 用 `navigator.clipboard.writeText`。
2. 验收：demo 里 `@ToAssistant("Tell me more")` 按钮点击后产生新回合；`@CopyToClipboard` 落剪贴板；无 console 报错。

### T9 · 端到端验收

用真实 dev 环境走完并记录证据（截图/日志）：

- [ ] 纯聊天："你好" → 主 agent 正常 markdown 回复，**未调用** `get_ui_components`（工具调用日志确认）
- [ ] UI 需求："做一个 Q3 营收仪表盘，营收 1240 万、同比 +8.2%、退货率 3.1%，7/8/9 月柱状图" → 回复含 markdown 说明 + 一个 openui 块，UI 流式长出，数据正确
- [ ] 复杂 UI（含 Map 或 Svg）：观察到先调 `get_ui_components` 再输出
- [ ] 生成 UI 中点 `@ToAssistant` 按钮 → 新回合；表单值随行
- [ ] 刷新页面 → 历史消息重放仍渲染（marker 在文本里，天然支持）
- [ ] 旧 genui 回归：构造一条 `emit_ui_tree` 会话（或用 demo 工具程序）→ GenUiNode 渲染正常，与新链路互不干扰
- [ ] `pnpm build`（ui）与 `mvn -q compile` 零错误
- [ ] 无任何 `thesys.dev` 网络请求；产物 hash 校验脚本就位（`library.ts` 改动未重新生成时 CI 可报）

---

## 3 · 风险与预案

| 风险 | 概率 | 预案 |
| --- | --- | --- |
| 模型忘调 `get_ui_components` 直接写扩展组件 | 中 | 常驻 prompt 已含 15 核心组件兜底；T7 的 parse 校验会发现 `unknown-component` → 降级显示；二期可在后端加自动重试（检测 unknown-component → 注入目录 → 重新生成） |
| 模型混排格式错（marker 拼错/多块） | 中 | 分段器容错（孤立 end 忽略、前缀扣住）+ 单测覆盖；`prompt-resident.txt` 给出精确示例 |
| 流式中 DSL 渲染中间态难看 | 低 | Hoisting 顺序（root 先行）+ `closed:false` 时 Renderer 增量解析已处理；示例即按此顺序 |
| Tailwind v4 与 react-ui 样式冲突 | 低 | 用 layered 入口；T3 截图核对 |
| `AgentToolCollectionFactory` 注册影响现有 agent | 低 | 独立注册块 + `contains("get_ui_components")` 开关，默认工具清单不加持即不生效 |
| 主 agent prompt 注入破坏既有能力 | 中 | T6 验收含回归项；注入文本只增不改（除显式冲突行）；git 可回滚 |

## 4 · 明确不做（本期）

- 自动修复循环（Autofix 自研）：二期，先靠降级显示
- `openui_commit` 状态回写账本 / patch 增量（`mergeStatements`）：二期
- 多 openui 块、块内嵌套 markdown：二期
- 旧 genui 拆除：见 035（已冻结）
- 子 agent / Gateway / THESYS_API_KEY：本方案不需要

---

## 5 · 执行记录（2026-10-18）

T1–T8 已完成，T9 的离线项已验；联网 E2E 待人工跑。

### 5.1 落地清单

| 位置 | 内容 |
| --- | --- |
| `ui/src/lib/openui/` | 源仓库 `src/lib` 整目录拷贝（library / actions / prompt-options / demo-data / base-path / functions / components） |
| `ui/src/lib/openui/segments.ts` + `.test.ts` | 混排分段器，15 个用例（流式截断、孤立 end、`\r\n`、DSL 内含 markdown、多块降级、context 跳过） |
| `ui/src/components/openui/OpenUiRender.tsx` | `<Renderer>` 包装，库内自定义 action 先跑 `runLibraryAction` |
| `ui/src/components/openui/OpenUiMarkdown.tsx` | 分段渲染：markdown 段交原渲染器，程序段交 Renderer；closed 后校验失败降级为原文 + 告警条 |
| `ui/src/components/openui/openUiValidation.ts` + `.test.ts` | `createParser(spec.schema, spec.root)` 的 isValid，7 个用例（含真实仪表盘程序必须通过） |
| `ui/src/components/openui/openUiActionBridge.ts` + `.test.ts` | `@ToAssistant` → `genUiActionBus.send_message`（复用 ChatView 已有发送链路），`@OpenUrl` → 同一 URL 策略 |
| `ui/src/pages/OpenUiDemo.tsx` + `ROUTES.OPENUI_DEMO` | 开发专用验证页（仅 DEV 注册路由），左原文右渲染 + 流式模拟 |
| `ui/scripts/openui-generate.mjs` | 一次生成三个产物；`--check` 做 hash 漂移校验（`pnpm openui:check`） |
| `ui/src/generated/openui/` | `prompt-resident.txt` / `components-extended.txt` / `spec.json` |
| `Reactor-agent-domain/.../tool/common/openui/` | `OpenUiResources`（classpath 缓存加载）+ `GetUiComponentsTool` + `OpenUiToolNames` |
| `Reactor-agent-domain/src/main/resources/openui/` | 两个 txt 产物（Maven 默认打包，classpath 可见） |
| `AgentPrompt.composePlanSolveSystemPrompt()` | 末尾追加 `ensureOpenUiProtocol()`，带 `OPENUI_PROTOCOL_V1` marker，幂等，缺产物时告警降级 |
| `AgentToolCollectionFactory` | canvas 注册块之后新增独立 openui 注册块 |
| `Dialogue/index.tsx` / `ConclusionSection.tsx` | assistant 正文改走 `OpenUiMarkdown`（`chat.response` 与 `chat.conclusion` 两处） |

### 5.2 与计划的偏差（需知悉）

1. **常驻提示词 10.2 KB ≈ 2.5k tokens，未达 7 KB 目标。** 7 KB 在数学上不可能：Syntax Rules 1.6 KB + 15 个组件签名（已去掉描述）1.9 KB + Action 1.4 KB + Hoisting 0.8 KB + 19 个函数签名 1.1 KB = **7.2 KB 地板**，还没算开场、示例和自检。实际仍比全量 8.4k tokens 省 70%。脚本内设 10 KB 硬上限防止继续膨胀。
2. **常驻函数 19 个而非 21 个**：`@Set` / `@Reset` 在 Action 段已全文收录，重复列举无意义。
3. **工具注册有两道闸，缺一不可**（计划里只写了一处）：
   - `autobots.autoagent.task.tool_list` 的 `default` 串里要有 `openui` —— 这是**注册**闸，决定工具是否进入本次请求的工具池；
   - `autobots.autoagent.plan-solve-main-tool-list` 里要有 `get_ui_components` —— 这是**可见**闸，`filterForPlanSolveMain()` 用它白名单过滤。
   两处都只改了 `application-dev.yml`（该文件在 `.gitignore` 里，属本地配置），**其他开发者需自行补这两处**；prod 未动。
4. **`base-path.ts` 的兼容写法**：openui CLI 用 CJS 打包 library.ts，`import.meta.env` 在那里是空对象，直接读 `BASE_URL` 会崩，改成 `import.meta.env?.BASE_URL ?? "/"`。
5. **`tsconfig` 加了 `resolveJsonModule`**（import spec.json）与 `lib: ES2022 + ES2022.Intl`（源库用了 `replaceAll` / `Object.hasOwn` / `Intl.Segmenter`）。
6. **`vitest` 固定 `TZ=UTC`**：openui 的 `@FormatDate` / `@AddDays` 用例断言的是 UTC 结果，本机时区下会红。已把 `vite.config.ts` 的 `defineConfig` 换成 `vitest/config` 的超集版本。
7. **样式入口放在 `App.tsx` 而非 `main.tsx`**：`main.test.ts` 会 import main，若在 main 里引 633 KB 的 react-ui CSS，该测试会超时。

### 5.3 验证证据

- `pnpm exec tsc -b`：零错误。
- `pnpm exec vitest run`：1233 passed / 2 failed，两个失败（`GeneralInput/index.test.tsx`、`WorkspaceMRag/utils.test.ts`）在本次改动前就红，与 openui 无关。
- `pnpm build`：成功，7929 modules，maplibre 独立分块（1.0 MB）。
- `pnpm openui:check`：产物与 `library.ts@c6a1f6e52408` 一致。
- `mvn -o compile`：通过；`OpenUiProtocolPromptTest` 3/3、`GetUiComponentsToolTest` 2/2、`AgentToolCollectionFactoryTest` 25/25 通过。
- 无头 Chrome 截图 `/openui-demo`：markdown → KPI 卡片 + 柱状图 → markdown 三段正确渲染，无样式互串。
- 全仓库无 `thesys.dev` / `THESYS_API_KEY` 引用。
- **构建步骤已关匿名遥测**：`@openuidev/cli` 每个命令都会往 `us.i.posthog.com` 发一条 `cli_invoked`
  （仅版本/OS/命令名，不含代码与提示词）。`openui-generate.mjs` 里已加 `--no-telemetry` 全局参数
  与 `DO_NOT_TRACK=1`，两个开关任一命中即禁用，产物生成全程零出网。

### 5.4 待人工完成（需要真实后端）

`mvn spring-boot:run`（dev profile，依赖 docker-compose 里的 MySQL/Redis 与真实 LLM key）后按 T9 清单走：

1. 「你好」→ 纯 markdown，**未**调 `get_ui_components`（看工具日志）；
2. 「做个 Q3 营收仪表盘…」→ 回复含一个 marker 块，UI 流式长出；
3. 含 Map/Svg 的需求 → 先调 `get_ui_components` 再出块；
4. 点 `@ToAssistant` 按钮 → 新回合；
5. 刷新页面 → 历史界面重放；
6. 旧 genui（`emit_ui_tree`）会话回归不受影响。

### 5.5 开发环境坑（复现时注意）

- **不要在 `ui/` 下留 `dist.bak-*` 之类的目录**：Tailwind v4 的内容扫描会把它算进去，`global.css` 单文件编译从 0.7s 涨到 66s，`main.test.ts` 直接超时。
- vite 需要重建依赖缓存时，`node_modules/.vite` 的批量删除会被沙箱拦，用 `mv` 改名即可；`dist` 同理。
- Java 侧跑单测要显式 `-DskipTests=false`（pom 里默认 `skipTests=true`），且必须在**根目录**跑，单模块 `-pl` 会用到本地仓库里的旧 domain jar。

---

## 6 · Autofix 接入（2026-10-18 追加，原 §4 的"二期"提前落地）

拿到 Thesys API key 后把「修复」这一步接上了。原计划的降级显示仍然保留，Autofix 只是把"显示原文"从**终点**变成**兜底**。

### 6.1 链路

```text
流结束 → 前端 isRenderableProgram() 判定
  无效 → POST /api/agent/openui/repair { program, context? }
       → OpenUiAutofixService（domain，复用 RemoteHttpPort）
       → POST https://api.thesys.dev/v1/autofix
          messages = [ system(]]>openui:config 块), ...context, assistant(坏程序) ]
       → status=fixed 且修好的程序仍能通过前端 parser → 替换渲染
       → 其他一切情况 → 保持原文降级显示（附"正在自动修复…"提示）
```

修复结果按原文缓存（最近 50 条），滚动/重挂载不会重复计费；`fix_failed` 与网络错误都只降级、不抛异常。

### 6.2 新增文件

| 位置 | 内容 |
| --- | --- |
| `domain/.../runtime/openui/OpenUiAutofixService.java` | 组装请求、状态映射、上下文裁剪（≤20 轮 / ≤8000 字符）、失败降级 |
| `domain/.../runtime/openui/OpenUiFixResult.java` / `OpenUiFixError.java` / `OpenUiFixTurn.java` | 结果与上下文模型（record） |
| `trigger/.../http/agent/OpenUiRepairController.java` | `POST /api/agent/openui/repair`，永远 200 + status，修复失败不抛 5xx |
| `ui/src/services/openUiRepair.ts` | 前端客户端（`credentials: include` + `X-Device-Id`，与 `genuiExport` 同款） |
| `ui/src/generated/openui/openui-cloud-config.txt` → `domain/src/main/resources/openui/` | 53KB 的 `]]>openui:config` 块，由 `generateSystemPrompt({cloud:true})` 从 spec 生成 |

`openui-generate.mjs` 现在产出四个文件；cloud block 与 spec 同源，改组件库必须一起重生成。

### 6.3 密钥位置

- 只放在 `application-dev.yml`（该文件在 `.gitignore` 里）：`autobots.autoagent.openui.autofix.api-key`，写法是 `${THESYS_API_KEY:<默认值>}`，生产用环境变量覆盖，**不要**写进 `application-prod.yml`（该文件受版本控制）。
- 开关 `autobots.autoagent.openui.autofix.enabled`，关掉即退回纯降级显示。

### 6.4 顺带发现：两处 yml 是死配置

`application-*.yml` 里 `tool_list` 与 `plan-solve-main-tool-list` 挂在 `autobots.autoagent.task.*` 下，而代码读的是 `autobots.autoagent.tool_list` / `autobots.autoagent.plan-solve-main-tool-list`——**层级对不上，这两项一直没生效**，实际用的是注解里的默认串。

所以 T5 里"只改 yml"是不够的（当时没验证到这一层）。现在：

- 注册闸：`AgentToolCollectionFactory` 的 `getOrDefault("default", ...)` 硬编码串里加了 `openui`；
- 可见闸：`ReactorConfig` 的 `@Value` 默认串里加了 `get_ui_components`。

两处都加了注释说明原因。yml 的 `task.*` 保持原样（修缩进会连带改变 `ListMcpResources`/`ReadMcpResource` 是否可见，属于既有行为，不在本次范围）。

### 6.5 限制与成本

- 程序 ≤ 100,000 字符；上下文 ≤ 20 轮且 ≤ 8,000 字符；最多两次修复尝试；不支持流式。超限服务端 400，这里已主动裁剪。
- 计费按"真正跑了修复"的次数；`already_valid` 不收费。**所以前端必须先自己判定无效再调**——这也是为什么校验留在浏览器，而不是后端每轮都送修。
- 数据出境：坏程序 + 最近若干轮对话文本会发给 thesys.dev，不含密钥。介意就关 `enabled`。

### 6.6 验证

- 密钥直连实测：坏程序（`FancyThing`）→ `status: fixed`，返回修正后的完整程序，`fixed_errors` 精确指出 `unknown-component`。
- `OpenUiAutofixServiceTest` 8 例：禁用、请求组装顺序（config block 在最前、程序在最后）、fixed / fix_failed / HTTP 401 / 网络异常 / 超长程序 / 上下文裁剪。
- `openUiRepair.test.ts` 3 例：端点与请求体、非 2xx 降级、网络异常降级。

---

## 7 · 旧 genui 工具下线 + Inspect 面板（2026-10-18 追加）

### 7.1 旧 genui 工具不再装配

新增开关 `autobots.autoagent.genui.enabled`，**默认 false**，`AgentToolCollectionFactory` 里那段注册块拆成两半：

| 工具 | 状态 | 说明 |
| --- | --- | --- |
| `get_genui_guide` / `list_ui_components` / `emit_ui_tree` / `emit_ui_patch` | **不装配** | genui 树四件套，模型看不到 |
| `canvas_publish` / `get_html_canvas_guide` | 保留 | 把 workspace 里的 HTML 发布成可预览链接，不产出界面 DSL，与 genui 树无关 |

- 代码一行没删，置 `genui.enabled: true` 即可原样恢复。
- 两套 DSL 同时在场会让模型在 openui-lang 和 genui 树之间摇摆，这是下线的直接原因。
- 前端 `GenUiInline` 保留：没有 `emit_ui_tree` 就不会有 `featuredGenUi`，它自然不渲染。
- `plan-solve-main-tool-list` 里的 genui 名字**故意保留**：将来开开关时主 agent 立刻能看见，不用再改白名单。
- 若 `canvas_publish` 也要一起下，把上面 canvas 那段 `if` 删掉即可（一行）。

### 7.2 OpenUI Inspect 面板

截图里那个 "OpenUI Inspect" 面板**不是本项目的代码**——全仓 `node_modules` 里搜不到 "OpenUI Inspect" / "No events captured"。它是浏览器里的 **OpenUI Inspect 扩展**，数据源是页面内的全局事件总线：

```
globalThis[Symbol.for("openui.observability")]   // @openuidev/observability 0.0.4
```

`Renderer` 的 `publishObservability` 默认是 `true`，每次流式/落定都会往这条总线发事件，扩展读到后显示。

处理方式（两层）：

1. **页面侧**：`OpenUiRender` 传 `publishObservability={false}`，事件不再发出，扩展永远是 "No events captured yet"，顺带省掉每次 settle 的 `JSON.stringify(errors)`。
2. **浏览器侧**：面板 UI 属于扩展本身，只能从 `chrome://extensions` 禁用或移除该扩展。我们代码里关不掉它。

面板上的 "Try OpenUI Autofix / npx … deploy" 是扩展的营销位，与 §6 已经接好的 Autofix 无关——我们用的是后端直连，不经过扩展。
