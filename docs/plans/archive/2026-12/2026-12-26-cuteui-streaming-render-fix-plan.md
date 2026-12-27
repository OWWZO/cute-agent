---
title: Cute UI 流式渲染粒度与沙箱状态污染修复计划
type: plan
status: implemented
owner: wwz
created: 2026-12-26
last_reviewed: 2026-12-26
verified_commit:
scope: ui/src/lib/cuteui + ui/src/components/cuteui + cuteui prompt
source_zread:
supersedes:
superseded_by:
---

# Cute UI 流式渲染粒度与沙箱状态污染修复计划

> 日期：2026-12-26
> 状态：已实施（2026-12-26，阶段 A–E 落地；阶段 F 经回放测量后无需调整）
> 关系：`2026-12-24-cuteui-js-runtime-plan.md`、`2026-12-25-cuteui-hardening-plan.md` 的后续修复计划。
> 只改 `cuteui` JS 链路（`ui/src/lib/cuteui`、`ui/src/components/cuteui`、提示词与相关测试），不动旧 OpenUI 链路。

---

## 0.1 实施结果（2026-12-26）

- 阶段 A：`completion.ts` 不再为未写完的 hook 调用、空参或尾部悬空实参的调用补括号（`useState(` 不会变成 `useState()`）；`SandboxSession.load` 每次加载前先快照（含首次加载），空视图或异常一律回滚。
- 阶段 B：`completion.ts` 增加三元栈（跳过 `?.`、`??`、字符串/模板/注释/正则），缺 `: null` 的三元分支按括号深度补 `: null`，已闭合 JSX 子树可在分支收尾前提前渲染。
- 阶段 C/E：常驻提示词增加“先写 `return` 骨架 / 大块数据用提升的函数声明或内联 / JSX 属性表达式必须 `{}` / 浏览器全局名禁用”；`compile.ts` 与 `banned.ts` 诊断给出可照做的修改建议；已运行 `pnpm cuteui:build` 同步生成产物。
- 阶段 D：`ViewTree` 克隆组件根元素追加 `cute-node-enter` 与 `--cute-enter-index`（不插 DOM 包裹层），`cuteui.css` 增加逐节点入场动画并尊重 `prefers-reduced-motion`。
- 阶段 F：回放测得单次 `load` 约 1ms，且新闭合节点会绕过 100ms 节流立即编译，节流不是当前瓶颈，未调整参数。
- 验证：`pnpm test -- src/lib/cuteui src/components/cuteui` 24 文件 / 153 用例全过；`pnpm cuteui:check` 一致；`pnpm cuteui:eval` 30/30；`pnpm cuteui:bench`（交互 P95 0.8ms）与 `pnpm cuteui:accept`（110 组件亮/暗、20/20 扩展交互、IME）通过。
- run 4826 真实输出回放（30.5s / 1014 chunk）：可见更新 10 → 57，最大可见间隔 7.2s → 0.66s，单次最大新增节点 102 → 12，0.30s 的 `useState()` 污染消失，修复后同会话顶层 `["Card","Grid","Grid"]` 与新会话一致。

---

## 0. 结论摘要

用户反馈“智能界面没有流式渲染、卡片一次性跳出来、像帧率很低，有时还会失败后自动修复”。

分析结论：**这不是帧率/性能问题，而是流式发布粒度、沙箱状态污染、缺少逐节点入场动画、以及模型输出小错误叠加的结果**。

1. 模型输出本身是流畅的：最新一轮（run 4826）30.5 秒收到 1014 个增量，约 33 次/秒；正文文字不卡。
2. 界面在 30.5 秒流式过程中只有 **10 次可见变化**；0–10 秒只有占位，11.55–18.74 秒连续 7 秒不动，18.74 秒一次性挂上 102 个节点。
3. **P0 bug**：流式中间态把没写完的 `useState(` 补成 `useState()` 执行，沙箱的 `useState` 只在第一次创建槽位，导致 `view` 初始值被永久写成 `undefined`；条件区块（拆解视图/数据流/软硬件分层）之后不再显示，直到刷新页面重建 Worker。
4. 失败来自模型输出的真实错误（JSX 属性字符串拼接、`history` 禁用标识符、`useEffect` 等），最终编译后进入 Autofix；最新一轮修复耗时约 13 秒。

目标：让界面在模型流式输出过程中**尽早出现、持续变化、修复后无需刷新即可完整显示**，并让新增节点有平滑入场动画。

---

## 1. 可复现证据（已核对）

### 1.1 最新一轮（run 4826，截图对应会话）

- 会话：`session-1798214838356-3121`，问题：“你用智能界面给我展示一下整个电脑的组成。”
- 主回答：`ai_agent_llm_invocation.id = 29545`，12145 字符，1014 个 chunk，first token `00:07:59.540`，last chunk `00:08:30.005`。
- 修复意图：`ai_agent_cuteui_repair_intent` id 62/63，创建于 `2026-12-26 00:08:43`（主回答结束后约 13 秒）。
- 用真实输出按 1014 个 chunk / 30.5 秒 + 100ms 编译节流回放（Node 24 + vitest + 真实 `compileSource` / `SandboxSession`）：
  - `0.18s` 围栏出现，开始显示 `CuteUiPending` 占位
  - `0.30s` 出现状态污染：源码尾部 `const [view, setView] = useState(` 被补成 `useState()` 执行
  - `9.99s` 才出现第一个视图（Stack，1 个节点）
  - `9.99–11.55s` 第一张卡片逐步出现到 11 个节点
  - `11.55–18.74s` 连续 7 秒无可见变化
  - `18.74s` 一次性出现 102 个节点（整块“拆解视图”网格）
  - 30.5s 流式结束，最终编译报 `syntax: Unexpected token`
  - 修复后同一沙箱会话顶层为 `["Card","Grid"]`（缺“拆解视图”网格）；新会话为 `["Card","Grid","Grid"]`（完整）

### 1.2 次新轮（run 4827，00:09）

- 主回答：`ai_agent_llm_invocation.id = 29552`，15113 字符，1504 个 chunk / 73.64 秒。
- 回放结果：`47.69s` 才出现第一个视图（模型先写了 1 万多字符的数据/常量才写 `return`）；之后 26 秒内 38 次可见更新，最长间隔 1.8 秒；未发生状态污染，编译/校验通过。

### 1.3 最近几轮失败原因（`ai_agent_cuteui_repair_intent` + 输出复算）

| 时间 / 轮次 | 失败原因 | 处理 |
|---|---|---|
| 00:07 run 4826（最新） | `<CardHeader title="..." + step + "..." />`、`title="当前选中：" + cur.name}`：JSX 属性里直接字符串拼接（应写 `title={...}`），Sucrase 报 `Unexpected token` | Autofix 修复 2 处，意图 62/63 |
| 00:09 run 4827 | 编译、组件校验均通过 | 未触发修复 |
| 22:54 run 4823 | 状态变量命名为 `history`，命中 `ui/src/lib/cuteui/banned.ts:23` 禁用名单；常驻提示词“禁用能力”未列出 `history` | `banned-api`，Autofix 改名 `recent`（意图 58/59/60） |
| 23:47 / 22:04 修复意图 | 旧消息重新打开回放，按新组件契约重新校验：`CodeBlock` 的 `code` → `codeString`；`IconText` 的 `icon` 必须是对象；`TextCallout` 的 `title` 拼接需要 `{}` | 回放修复（意图 61、55/56/57 等） |
| 更早几轮 | `useEffect`（禁用 API）、`useState(0;` 漏括号、`Tabs` children 数量不匹配 | 均为模型写错后 Autofix |

---

## 2. 问题清单

### P0-1 流式 partial 补全执行未完成 hook 调用，污染持久 hook 状态

| 项 | 内容 |
|---|---|
| 现象 | 流式过程中某次编译源码正好停在 `useState(`；之后即使完整代码/修复代码到达，条件区块也不显示，直到刷新页面 |
| 证据 | `ui/src/lib/cuteui/completion.ts:435` `tryClose` 会为未闭合括号补 `)`；`ui/src/lib/cuteui/completion.ts:479` `completionCandidates` 产出 `function Block(){ const [view, setView] = useState() }`；`ui/src/lib/cuteui/compile.ts:126` 接受该候选并返回 `partial`；`ui/src/lib/cuteui/runtime/prelude.ts:81` `useState` 只在 `if (!slot)` 时初始化；`ui/src/lib/cuteui/runtime/sandbox.ts:117` `load` 在 `lastGoodCode` 为空时没有快照可回滚 |
| 根因 | partial 试跑与正式状态共用同一个沙箱会话，且补全器把“未完成的调用表达式”当成可执行代码补全；`useState()` 的空初始值被永久写入 hook 槽位 |
| 影响 | 条件渲染永久失效（`view === "拆解视图"` 永远为 false）；修复后同会话仍不完整；表现为“偶发失败/修复了也不对” |
| 复现 | 用 run 4826 的真实输出按 100ms 编译节奏回放，`0.30s`（codeLen=55，尾部 `useState(`）即污染；同会话修复后顶层只有 `["Card","Grid"]`，新会话为 `["Card","Grid","Grid"]` |

### P0-2 三元/条件表达式里的完整子树无法提前渲染

| 项 | 内容 |
|---|---|
| 现象 | 大卡片/大网格要等整段（包括 `) : null}`）写完才一次性出现，中间长时间空白 |
| 证据 | `ui/src/lib/cuteui/completion.ts:435` `tryClose` 在 `insideJsxExpr` 时不会补三元缺失的 `: null`；回放 4826：`11.55s–18.74s` 7 秒无变化，`18.74s` 一次挂上 102 个节点 |
| 根因 | `{cond ? (<Grid>…</Grid>) : null}` 在 `: null}` 尚未输出时，补全结果 `{cond ? (<Grid>…</Grid>)}` 缺 `: null`，Sucrase 报 `Unexpected token, expected ":"`，整段被砍掉 |
| 影响 | “粗粒度流式”的直接原因；即使没有状态污染也会出现 |

### P1-1 模型把大量数据/常量写在 `return` 之前，占位时间长

| 项 | 内容 |
|---|---|
| 现象 | 0–10 秒（4826）甚至 0–47.7 秒（4827）只显示“正在准备界面…”占位 |
| 证据 | `ui/src/components/cuteui/CuteUiMarkdown.tsx:330`、`ui/src/components/cuteui/CuteUiBlock.tsx:203` 在 `view` 为空时渲染 `CuteUiPending`；4827 的 `return (` 位于输出第 135 行、约 1.05 万字符之后 |
| 根因 | 没有 `return` 之前 `Block()` 返回 `undefined`，没有任何可渲染视图；提示词没有引导“尽早写返回骨架/避免把大数据堆在 return 前” |
| 影响 | 用户长时间只看到占位，感觉“根本没在流式渲染” |

### P1-2 缺少逐节点入场动画

| 项 | 内容 |
|---|---|
| 现象 | 新增卡片/网格直接“啪”地跳出；体感帧率低、不丝滑 |
| 证据 | `ui/src/components/cuteui/ViewTree.tsx:84` 按 `child.key ?? n{index}` 直接渲染，无动画；`ui/src/lib/cuteui/cuteui.css:476` 只有 `.cute-ui-block` 在整块第一次挂载时淡入一次 |
| 根因 | 更新时新节点挂载没有过渡；大块一次性出现时只有一帧硬切换 |
| 影响 | 即使更新粒度改善，仍然缺少“生长感” |

### P1-3 提示词与禁用名单/诊断口径不一致，触发不必要的修复

| 项 | 内容 |
|---|---|
| 现象 | 模型写出 `history` 变量名、JSX 属性字符串拼接等，触发 `banned-api` / `syntax` 错误 → 进入 Autofix |
| 证据 | `ui/src/lib/cuteui/banned.ts:23` 禁用 `history`，但 `ui/src/generated/cuteui/prompt-resident.txt` 的“禁用能力”没有 `history`；提示词未明确“JSX 属性里的表达式必须用 `{}`”；`Unexpected token` 诊断不指出具体改法 |
| 影响 | “莫名其妙失败、然后修复一下”的用户体感；修复耗时 10–13 秒 |

### P2-1 编译节流与全量重编译（非主因，后续评估）

| 项 | 内容 |
|---|---|
| 现象 | 每次发布都全量编译 + QuickJS 全量求值 + 视图树序列化；`CompileScheduler` 最小间隔 100ms |
| 证据 | `ui/src/lib/cuteui/compile-client.ts:62` `throttleMs = 100`；`ui/src/lib/cuteui/runtime/sandbox.ts:117` 每次 `load` 都重新求值整个代码 |
| 影响 | 在 P0 修复后可能成为“丝滑度”的上限；需要先用基准测量再决定是否降低节流/做增量缓存 |

---

## 3. 修复设计（分阶段，按顺序实施）

### 阶段 A：消除沙箱状态污染（P0-1，最高优先）

目标：partial 候选的试跑永远不能改变已发布视图的 hook/shared 状态；任何 `useState(` 截断都不能让 `view` 变成 `undefined`。

#### A-1 补全器禁止“空参数 hook 调用”候选

改动位置：`ui/src/lib/cuteui/completion.ts`（`completionCandidates` / `tryClose`）。

规则：

1. 若候选源码由补全新引入了 `useState()`、`useReducer()`、`useRef()`、`useMemo()`、`useCallback()`、`useId()`、`useValue()` 这类“零参数/缺参数”调用，且原 source 中不存在对应完整调用，则该候选无效，跳过（继续向前砍到上一个完整语句）。
2. 更通用的守卫：候选不能把“尚未写出任何实参的调用括号”补成 `()`；如果 `tryClose` 只能通过给未完成调用补 `)` 才能成立，则不产出该候选。
3. 不改变现有“必须包含闭合 JSX 才能产出 partial”的规则。

测试（`ui/src/lib/cuteui/compile.test.ts`）：

- `function Block() { const [view, setView] = useState(` 的任意前缀不得返回包含 `useState()` 的 `code`。
- 完整 `useState("拆解视图")` 仍正常 `complete`。
- 已存在合法 `useState()` 的源码（模型自己写的）不受该守卫影响。

#### A-2 沙箱试跑状态隔离

改动位置：`ui/src/lib/cuteui/runtime/sandbox.ts`（`load` / `snapshot` / `restore` / `rollback`）。

规则：

1. 每次 `load` 前都记录状态快照：即使 `lastGoodCode` 为空，也记录空状态快照（`{}`），不能只在已有好版本时快照。
2. `render.view` 为空 → 恢复快照（现有行为扩展到“首次加载也回滚”）。
3. 为 partial 试跑增加“trial”语义（由 `CompileOutcome.status === 'partial'` 驱动）：
   - 候选在 trial 中求值并渲染；
   - 如果 `view` 为空：恢复快照；
   - 如果 `view` 非空且通过宿主校验：保留状态并发布（支持流式期间交互）；
   - 如果候选被拒绝/校验失败：恢复快照。
4. `BlockController.apply` 收到 `view: null` 时不更新视图、不提交状态（已有逻辑，补充测试）。

测试（`ui/src/lib/cuteui/runtime/sandbox.test.ts`、`block-runtime.test.ts`）：

- 先 `load` 截断的 `useState(` 候选，再 `load` 完整代码，断言 `useState("拆解视图")` 返回 `"拆解视图"`。
- 先 `load` 一个返回 `null` 的候选（`Block()` 无 return），再 `load` 完整代码，断言 hook 状态未被污染。
- 用 run 4826 的完整输出做回放回归（见第 4 节）。

#### A-3 回放回归脚本化

把本次分析用的回放逻辑固化为可重复运行的脚本/测试（不依赖数据库）：

- 输入：`.eval-runs/cuteui/model-outputs-group-hy.json` 或 fixture 中一份含 `useState(` / 三元分支的真实输出。
- 输出指标：首次可见视图时间、可见更新次数、最大可见间隔、是否发生 hook 污染、最终同会话/新会话顶层结构是否一致。
- 建议落在 `ui/scripts/cuteui-stream-replay.mjs`（或 vitest 用例），纳入 `docs/reference/test-suite-map.md`。

### 阶段 B：让三元/条件表达式内的完整子树提前发布（P0-2）

目标：`{cond ? (<Grid>…</Grid>) : null}` 在 `</Grid>` 闭合时就应能渲染，不等 `: null}`。

改动位置：`ui/src/lib/cuteui/completion.ts`（`tryClose` / `completionCandidates`）。

设计：

1. 在 `tryClose` 构造补全候选时，识别“未闭合的三元 `?`”：
   - 扫描器记录每个 `?` 的三元状态（排除 `?.`、`??`、`??=`、字符串/模板/注释、TS 类型可选标记）；
   - 当补全需要闭合一个处于 `? (` 分支内的表达式时，在 `)` 前插入 `: null`（例如 `{cond ? (<Grid>…</Grid>) : null}`）；
   - 若已有 `:` 分支但未完成，则按现有逻辑砍到上一个完整子树，不补 `: null`。
2. 对 `cond && (...)` 逻辑与表达式：已闭合子树可直接保留（无需补 else）。
3. 若无法可靠判断三元状态（扫描器报 mismatch），退回现有行为（不产出候选），宁可晚一点也不产出错误候选。
4. 补全结果必须通过 Sucrase 转译才产出 `partial`（现有路径已保证）。

测试（`ui/src/lib/cuteui/compile.test.ts` / `completion` 相关测试）：

- `{view === "x" ? (<Grid><Card><CardHeader /></Card></Grid>)` 前缀应产出包含 `: null` 的合法候选，且渲染结果包含 Grid/Card。
- 嵌套三元、`a ? b : c ? d : e`、可选链 `a?.b`、空值合并 `a ?? b` 不误判。
- 字符串/模板/注释中的 `?` 不误判。

验收（回放 run 4826）：

- `11.55s–18.74s` 的 7 秒空白消失：拆解视图网格应在内部 `Card`/`CardBox` 闭合时逐步出现；
- `18.74s` 不再出现“102 节点一次性挂载”（单次新增节点数明显下降，最大可见间隔 ≤ 1.5s）。

### 阶段 C：缩短初始占位时间（P1-1）

目标：模型输出前 10–48 秒不再只有占位，尽快出现第一个可渲染视图。

改动位置：

1. `ui/src/lib/cuteui/components/core.tsx` / `prompt-resident` 生成源（提示词）：
   - 明确“先写 `return (<...>)` 骨架，数据尽量内联在 JSX 中；大块常量/函数放在 `return` 之后（函数声明会提升）或拆成多个界面块”；
   - 给出正反例（短示例）。
2. 可选的体验补强（非必须，视阶段 A/B 效果再定）：
   - 在 `CuteUiPending` 中显示已接收字符数/编译状态（仅文案，不增加协议字段）。

验证：

- 用同一题做 3 轮真实模型输出，记录“围栏出现 → 首个可见视图”的时间；目标中位数 ≤ 3 秒（取决于模型是否遵守骨架先行）。
- 不改变 `Block()` 的契约与组件 API。

### 阶段 D：逐节点入场动画（P1-2）

目标：新增节点有平滑的入场感，避免大块一次性硬跳。

改动位置：

- `ui/src/components/cuteui/ViewTree.tsx`：给每个节点容器加 `data-cute-node`（或复用现有 wrapper），保留现有 `key` 规则（`child.key ?? n{index}`），保证已存在节点不重挂载。
- `ui/src/lib/cuteui/cuteui.css`：
  - 新增 `@keyframes cute-node-in { from { opacity: 0; transform: translateY(6px) } to { opacity: 1; transform: translateY(0) } }`；
  - 只对“新挂载”的节点生效（React key 不变则 DOM 复用，不会重放动画）；
  - 兄弟节点用 `animation-delay: calc(var(--cute-enter-index, 0) * 24ms)`，延迟上限 6 个（避免长列表拖沓）；
  - `@media (prefers-reduced-motion: reduce)` 下禁用动画。
- 不引入 Motion 依赖（当前 cuteui 使用 CSS 动画与设计 token，保持一致）。

验证：

- `pnpm cuteui:gallery` / `pnpm cuteui:accept` 截图检查；
- `pnpm cuteui:bench` 交互 P95 与冷启动不回归；
- 手动检查 `prefers-reduced-motion: reduce` 下无动画。

### 阶段 E：失败率与诊断（P1-3）

目标：减少模型写出“低级错误 → 触发修复”的概率；修复时诊断更明确。

改动位置：

1. 提示词（`ui/src/lib/cuteui/components/core.tsx` → `pnpm cuteui:build` 生成 `prompt-resident.txt`）：
   - “禁用能力”补充：`history`、`location`、`navigator`、`globalThis` 等与 `banned.ts` 对齐（或直接说明“不要用浏览器全局变量名作为变量名，例如 history/location/navigator”）；
   - 明确：“JSX 属性中的表达式必须用 `{}` 包起来，例如 `title={"第 " + n + " 步"}`；`title="第 " + n + " 步"` 是语法错误”；
   - 补一条 `CardHeader`/`Callout` 的 `title` 拼接正例。
2. `ui/src/lib/cuteui/compile.ts` 诊断：
   - 对 Sucrase `Unexpected token, expected ":"` 且源码含 JSX 属性字符串拼接的样例，输出更可读的 `message`（例如“JSX 属性里不能直接写字符串拼接，请用 {} 包起来”）；
   - 不改变 `errorType` 与协议字段。
3. `ui/src/lib/cuteui/banned.ts` 诊断：`banned-api` 命中 `history` 时给出“建议改名，如 recent / records”的提示（仅 message 文案）。

验证：

- 同一题 3 轮真实模型：`syntax` / `banned-api` 触发次数下降；
- 单测：`compile.test.ts` 覆盖 JSX 属性拼接诊断文案；`banned.test.ts`（如有）覆盖 `history` 提示。

### 阶段 F：节流与增量评估（P2-1，按数据决定）

前置：阶段 A/B/C 完成后先用回放脚本 + 真实浏览器测量。

候选优化（只有测量证明是瓶颈才做）：

- 将 `CompileScheduler.throttleMs` 从 100ms 降到 50ms（或与 rAF 对齐），确认 CPU 与 Worker 消息量可接受；
- 缓存未变化的子树/转译结果（`TransformCache` 已有），减少重复转译；
- 避免 partial 发布时对未变化部分全量重新序列化（需先有基准数据）。

约束：不删除 100ms 节流保护；不做服务端编译；不引入新协议字段。

---

## 4. 验收标准

### 4.1 回放回归（必须通过）

用 run 4826 的真实输出 + 100ms 编译节奏回放：

| 指标 | 现状 | 目标 |
|---|---|---|
| 首次可见视图 | 9.99s | ≤ 10s（阶段 C 后新输出 ≤ 3s） |
| 可见更新次数（30.5s） | 10 | ≥ 30 |
| 最大可见间隔 | 7.2s | ≤ 1.5s |
| 单次最大新增节点 | 102 | ≤ 30 |
| 是否发生 hook 状态污染 | 是（0.30s） | 否 |
| 修复后同会话顶层结构 | `["Card","Grid"]` | 与 fresh session 一致 `["Card","Grid","Grid"]` |

### 4.2 单元/组件测试

- `ui/src/lib/cuteui/compile.test.ts`：`useState(` 截断不产生空参数 hook 调用；三元补全生成 `: null`；嵌套三元/可选链/`??` 不误判。
- `ui/src/lib/cuteui/runtime/sandbox.test.ts`：partial 试跑不污染 hook 状态；`view: null` 回滚；完整代码仍正确初始化。
- `ui/src/lib/cuteui/runtime/block-runtime.test.ts` / `message-runtime.test.ts`：null 视图不覆盖上一版；并发 publish/dispatch 行为不变。
- `ui/src/components/cuteui/CuteUiMarkdown.test.tsx` / `CuteUiBlock.test.tsx`：修复后同会话直接渲染完整界面（无需刷新）。
- `ui/src/components/cuteui/ViewTree.test.tsx`：节点 key 稳定；新节点带入场动画 class，旧节点更新不重放。

### 4.3 真实模型与浏览器

- 同一题（“用智能界面展示整个电脑的组成”）跑 3 轮，记录：占位时长、可见更新次数、最大间隔、修复触发次数与耗时、最终是否完整。
- `pnpm cuteui:eval`（30 题 fixture）保持 30/30。
- `pnpm cuteui:bench` 交互 P95 / 冷启动不回归（基线见 `docs/architecture/cute-ui-runtime.md`）。
- `pnpm cuteui:accept` 浏览器验收通过；人工检查亮/暗色与 `prefers-reduced-motion`。

### 4.4 文档与命令

```powershell
cd ui
pnpm test -- src/lib/cuteui src/components/cuteui
pnpm cuteui:build
pnpm cuteui:check
pnpm cuteui:eval
pnpm cuteui:bench

cd ..
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

通过标准：测试全绿、`cuteui:check` 无差异、文档检查 `failures: 0`、`broken links: 0`、`broken code anchors: 0`。

---

## 5. 风险与权衡

1. **三元补全误判**：`?` 可能出现在可选链、空值合并、字符串、模板、注释、TS 类型中。必须用扫描状态而不是正则；无法判断时退回不产出候选（宁可晚一点也不产出错误候选）。
2. **状态回滚影响流式交互**：只在 `view` 为空或被拒绝时回滚；已发布视图的状态保留，确保流式期间点击/输入不丢状态。
3. **提示词改动影响评测**：阶段 C/E 改完必须跑 30 题 fixture 与 3 轮真实模型，确认不引入新失败类型。
4. **动画引起 layout shift**：只动 `transform` / `opacity`，不改变布局尺寸；stagger 上限 6；尊重 `prefers-reduced-motion`。
5. **节流调整**：阶段 F 必须用 `cuteui:bench` 与回放脚本证明收益，不凭感觉调参数。
6. **旧链路隔离**：只改 `cuteui` JS 链路，不碰 `openui` 旧渲染器与旧提示词。

---

## 6. 实施顺序与依赖

1. 阶段 A（A-1 补全守卫 → A-2 沙箱隔离 → A-3 回放脚本）— 解决“修复后仍不完整”的根因。
2. 阶段 B（三元补全）— 解决“粗粒度跳动/7 秒空白”。
3. 阶段 C（提示词骨架先行）— 缩短占位时间。
4. 阶段 D（逐节点入场动画）— 提升体感丝滑度。
5. 阶段 E（提示词/诊断对齐）— 降低修复触发率。
6. 阶段 F（测量后决定是否降节流/做增量）。

每个阶段单独提交验证结果；阶段 A/B 是必须项，C/D/E 是体验项，F 是可选优化。

---

## 7. 非目标

- 不改视图树协议字段、不新增消息/事件协议。
- 不做服务端编译、不引入 Node sidecar。
- 不删除旧 OpenUI 链路、不做新旧双轨兼容。
- 不把 `CompileScheduler` 的节流直接去掉。
- 不重构与本次问题无关的组件/代码。

---

## 8. 文档影响面

| 代码变化 | 文档动作 |
|---|---|
| 流式发布规则（partial 试跑不污染状态、三元补全） | 更新 `docs/architecture/cute-ui-runtime.md` 的“当前系统怎么做/流式发布”段落 |
| 逐节点入场动画（用户可见） | 更新 `docs/product/feature-matrix.md` 与 `docs/architecture/frontend-architecture.md`（如涉及） |
| 新增回归测试/回放脚本 | 更新 `docs/reference/test-suite-map.md` |
| 本计划本身 | 新增本文件；完成实施后按约定移到 `docs/plans/archive/` 并更新相关计划状态 |

收尾执行 `scripts/check-docs.ps1` 自查，确保没有失效引用。
