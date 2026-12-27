---
title: Cute UI 流式首帧与沙箱作用域修复计划
type: plan
status: done
owner: wwz
created: 2026-12-26
last_reviewed: 2026-12-26
verified_commit: working-tree
scope: ui/src/lib/cuteui + ui/src/components/cuteui + cuteui 常驻提示词 + docs
source_zread:
supersedes:
superseded_by:
---

# Cute UI 流式首帧与沙箱作用域修复计划

> 日期：2026-12-26
> 状态：已完成（`done`）
> 关系：`docs/plans/archive/2026-12/2026-12-26-cuteui-streaming-render-fix-plan.md` 的后续修复计划。
> 范围：只改 Cute UI JS 链路（`ui/src/lib/cuteui`、`ui/src/components/cuteui`、常驻提示词与相关测试/文档），不动旧 OpenUI 链路和后端协议。

---

## 0. 结论摘要

用户反馈：模型开始输出 `cute-ui` 代码后，界面长时间停在“正在准备界面…”占位框，过 4–5 秒甚至更久才出现第一帧；一旦出现第一帧，后面就能持续流式渲染。另外偶尔会在流式结束后报错、自动修复两次后仍失败。

2026-12-26 真实浏览器 E2E + 同轮输出回放确认：**这是两个问题叠加，不是帧率或性能问题。**

1. **P0 沙箱 bug：同一个 QuickJS 全局作用域被反复执行**。模型在 `function Block()` 之后写顶层 `const PARTS = {...}` / `const LINKS = [...]`。当前 `SandboxSession.load()` 每次都在同一个 QuickJS 顶层作用域 `evalCode`；顶层 `const/let` 会残留在全局词法环境里，下一次编译结果再次声明同名变量时直接抛 `SyntaxError: redeclaration of 'PARTS'` / `'LINKS'`。这会让合法完整代码也加载失败，并让自动修复在同一个脏沙箱里反复失败。
2. **P0 首帧门控：`Block()` 开头就依赖还没流到的数据**。模型把 `return` 提前了（本轮 `return (` 只占代码 4%），但 `Block()` 开头就执行 `const p = PARTS[selected]`、`LINKS.filter(...)`，而 `PARTS` 在 55%、`LINKS` 在 87% 才开始出现。数据声明没流到之前，每一次 partial 都是 `ReferenceError`，不可能产出视图；等数据出现后，补全器把未写完的数组/对象收口，才突然有第一帧——之后就能随数据增量持续刷新。
3. **不是性能问题**：编译 Worker 冷启动 0.18s、运行时 Worker 冷启动 0.20s；围栏出现后 21s 内编译 225 次（约 10.6 次/秒）；流式期间没有长任务，最大帧间隔 228ms 仅出现在页面初始加载。不要把 `CompileScheduler.throttleMs` 或 Worker 当作修复对象。

目标：**首帧提前出现 + 之后持续流式更新 + 任何时刻都不出现重复声明/修复死循环 + 定版仍保持严格校验**。

### 0.1 参考项目借鉴（只借鉴机制，不复制协议）

2026-12-26 只读核对 `D:\Intelligent UI` 下两个参考仓库后，确定本次只吸收它们解决“首帧晚、整块闪现、半截代码冲掉旧界面”的核心机制，不引入新的 UI 协议、不重写 Cute UI DSL，也不做分类栏自动切换。

| 参考机制 | 源码事实 | Cute UI 对应落地 |
|---|---|---|
| 先输出可渲染骨架，再补数据 | `intelligent-ui` 要求 UI 标记先于 `<script>`，未到达的 signal 用字面量 fallback，用户输入在声明到达后保留 | 阶段 B：流式 partial 中缺失的数据标识符使用只用于预览的安全占位；真实数据到达后只清理未交互的预览状态；阶段 C：提示词要求先返回不依赖大数据的骨架 |
| 只提交“已经完整”的视觉单元 | `intelligent-ui` 的 Compiler 逐节点提交，未完成的标签/表达式留在 pending；`openblocks-ui` 的 `prefix()` 只取最后一个完整 JSX 子树，不补写表达式或 handler 内部 | 复用并验证现有 `completionCandidates`：只补父级闭合标签，不伪造 hook 实参、不执行半截表达式；首帧在首个完整 JSX 子树出现，不等整份数据 |
| 候选渲染是事务 | `openblocks-ui` 的 `prepare()` 在候选处理器/状态副本上试画，校验通过才 `complete(true)` 发布，失败则保留上一版可用界面 | 阶段 A：每次 load 独立函数作用域，失败完整回滚；保留现有 `BlockController` 的 last-valid-view 语义和预览/真实状态的隔离 |
| 后台计算，主线程只做小批量更新 | 两者都在 Worker 中解析/运行，并合并过时更新；`openblocks-ui` 的渲染队列 latest-wins | 沿用已落地的 runtime prewarm、`CuteUiBlock` latest-only 发布与编译节流，不把优化重点错误地放到 FPS 或动画上 |
| 节点身份稳定、只让新节点入场 | `intelligent-ui` 使用稳定节点 ID 和节点级缓存；两个项目都避免整棵树重建 | 保持 `ViewTree` 的稳定 key 与 `cute-node-enter` 入场动画；测试新增列表时旧节点不整体重建、单次视图跳变受控 |

不采纳的部分：

- 不把 Cute UI 改成 HTML 标记协议，也不引入 Lezer/Acorn 等新解析依赖；“已完成子树”继续由现有 `completion.ts` 负责。
- 不做分类栏自动切换。参考项目本身也没有该功能，本次不新增这条产品行为。
- 不提供“看起来有内容”的假数据。预览占位只用于让静态骨架和空列表先出现，任何占位值都不会进入最终视图、props、文本或共享状态。

---

## 1. 复现证据（2026-12-26 实测，已核对）

### 1.1 环境与操作

- 启动：通过 Orca 终端执行 `pwsh -NoProfile -File scripts/start-all.ps1`，Python `1601/1602`、后端 `8100`、评测 `8765`、前端 `3000` 全部就绪。
- 浏览器：Ego Lite 打开 `http://localhost:3000/`（登录态 `root`），新建任务，发送“用智能界面展示一下整个电脑的组成”。
- 采集：页面内注入 MutationObserver + Worker/fetch 探针，记录“围栏出现（出现 `[data-cute-ui-pending]`）→ 首个 `.cute-ui-block` → 节点数变化 → 结束”时间线；同步把本轮模型原文存下来做离屏回放。
- 本轮：session `session-1798261676696-2450`，run `4832`，主回答 `ai_agent_llm_invocation.id = 29560`（15561 字符，1528 chunk，流式 13:08:19.913 → 13:08:59.635，约 39.7 秒）。

### 1.2 浏览器时间线（真实页面）

| 时间点（相对点击发送） | 事实 |
|---|---|
| +35.7s | `cute-ui` 围栏出现，页面出现“正在准备界面…”占位 |
| +35.69s / +35.87s | 编译 Worker 创建 → 首次 `compile` 返回：**0.18s**（不是慢的原因） |
| +35.70s / +35.90s | 运行时 Worker 创建 → `warm` 完成：**0.20s**（不是慢的原因） |
| +35.7s ~ +56.9s | 编译请求 227 次（225 partial / 2 incomplete），运行时 load 223 次；**视图产出 0 次**，占位框一直存在 |
| +50.6s | 模型主回答已结束流式（13:08:59.635）；+56.9s 时仍无视图，至少 21 秒停在占位 |
| 完成后页面 | 出现 1 个 `.cute-ui-block`（`data-cute-version="1"`，130 个后代节点），同时显示诊断 `SyntaxError: redeclaration of 'LINKS'` 与“自动修复已尝试 2 次仍未成功，修复预算已耗尽” |

补充：本轮流式阶段的长任务只有页面加载时的 218ms / 67ms 两条；`requestAnimationFrame` 最大间隔 228ms 也发生在页面刚加载时，流式阶段无掉帧。**用户体感的“帧率低/卡”主要来自“长时间没有任何界面变化”，而不是渲染帧率低。**

### 1.3 同轮真实输出回放（Node + 真实 `compileSource` / `SandboxSession`）

把 15561 字符的回答提取 `cute-ui` 代码（15460 字符），按 972 个回放块（每块约 16 字符）流式喂给真实 `compileSource` / `SandboxSession`，得到：

- 本轮代码结构：
  - `function Block()` 内 `return (` 位于整段代码 **4%** 处（提示词“先写 return”已生效）；
  - `const PARTS = { ... }` 位于 **55%** 处；
  - `const LINKS = [...]` 位于 **87%** 处；
  - `Block()` 开头即执行 `const p = PARTS[selected]`、`const related = LINKS.filter(...)`。
- 当前实现（同一个 `SandboxSession` 连续 `load`）：
  - **首帧 0 次**（`firstViewAt = null`）；
  - 诊断统计：`ReferenceError` 505 次（`PARTS/LINKS/monitor` 等未定义），`SyntaxError: redeclaration of 'PARTS'` 428 次；
  - 完整代码放进全新 `SandboxSession` 可以渲染（视图 JSON 10174 字节）；同一个已有沙箱放同一份完整代码仍然报 `SyntaxError: redeclaration of 'PARTS'`。
- 对照实验：只把每次 `load` 的代码包进一个新函数作用域（模拟“每次加载独立词法作用域”）：
  - 首帧在代码 **87%**（13408/15460 字符）出现；之后到流末产生 **102 次视图更新**；
  - 说明“一旦有首帧，后续本来就能流式渲染”，首帧前的等待完全由“Block 依赖的数据还没出现”造成。

### 1.4 最近几轮结构对比（数据库核对）

| run / invocation | 代码长度 | `return (` 位置 | `const PARTS` 位置 | 观察 |
|---|---:|---:|---:|---|
| 4827 / 29552 | 14893 | 70% | — | 数据/常量先写，首帧被拖到很晚 |
| 4829 / 29555 | 25487 | 71% | 1%（Block 内） | 返回前大段数据导致占位长 |
| 4831 / 29557 | 16506 | 37% | 2%（Block 内） | 仍有相当长时间无视图 |
| 4832 / 29560（本轮） | 15460 | 4% | 55%（Block 后顶层 `const`） | `return` 提前了，但数据在 Block 后且为顶层 `const`，触发首帧门控 + 重复声明 |

结论：新提示词已经让模型更早写 `return`，但模型没有按要求使用“函数声明提升”，而是写了 Block 之后的顶层 `const`。这类写法在完整脚本的语义上完全合法（先执行顶层声明、再调用 `Block()`），**是当前流式/沙箱实现无法正确处理它**。

---

## 2. 根因清单

### P0-1 沙箱全局词法环境跨 load 污染

| 项 | 内容 |
|---|---|
| 现象 | 流式结束后仍报 `SyntaxError: redeclaration of 'LINKS'`；自动修复 2 次后预算耗尽；同一份完整代码在新沙箱能渲染、在已有沙箱失败 |
| 证据 | `ui/src/lib/cuteui/runtime/sandbox.ts:117` `load()` → `:122` 直接 `this.evaluate(this.prepareCode(code))`；`ui/src/lib/cuteui/runtime/prelude.ts:290` 通过全局 `Block` 渲染；回放里 428 次 `redeclaration`；完整代码 fresh 会话可渲染、同会话失败 |
| 根因 | 每次 partial 编译结果都在**同一个 QuickJS 顶层作用域**执行；模型代码顶层 `const/let` 会成为全局词法绑定，下一次重跑同一脚本（或包含同名声明的脚本）必然重复声明。 |
| 影响 | 合法代码在 partial 之后再也加载不进去；页面停留在旧视图/占位并展示诊断；Autofix 在同一个被污染会话里反复失败，表现为“莫名其妙会失败、修复一下也修不好” |

### P0-2 首帧门控：Block 引用的顶层数据在流式早期不存在

| 项 | 内容 |
|---|---|
| 现象 | 围栏出现后 21 秒内 227 次编译响应（225 partial）、223 次 load 全部无视图；等 `LINKS` 出现后才第一次有画面 |
| 证据 | 本轮 `Block()` 开头 `const p = PARTS[selected]`、`LINKS.filter(...)`；`PARTS` 55%、`LINKS` 87% 才出现；回放当前实现 0 次视图；独立作用域模拟首帧也在 87% 才出现、随后 102 次更新 |
| 根因 | 流式 partial 需要“执行”未完成的 JS 程序；但 `Block` 依赖的 `PARTS/LINKS` 在 partial 前缀中尚未声明/初始化，`ReferenceError` 让每一次候选都失败。当前没有“数据未到时的首帧预览”能力 |
| 影响 | 用户看到的不是“流式渲染很粗”，而是“**根本没有第一帧**”；一旦数据声明出现，补全器收口数组/对象，才突然出现界面，之后才恢复流式 |

### P1-1 提示词与运行时契约没有对齐

| 项 | 内容 |
|---|---|
| 现象 | 提示词说“大块静态数据放进提升的函数声明，或内联/写在 return 前”，模型仍写 Block 后的顶层 `const PARTS = {...}` / `const LINKS = [...]` |
| 证据 | `ui/src/lib/cuteui/prompt.ts` → 生成物 `ui/src/generated/cuteui/prompt-resident.txt`；本轮 4832 输出结构为 `function Block(){...}` 后紧跟 `const PARTS = ...` |
| 影响 | 加剧 P0-2；即使 P0-1 修好，首帧仍会被推到数据声明开始之后（本轮是 87%） |

### 非根因（明确排除）

- `CompileScheduler.throttleMs = 100`（`ui/src/lib/cuteui/compile-client.ts:62`）：本轮回放/真实浏览器中 10.6 次/秒的编译节奏已足够；降到 50ms 不会让一个永远 `ReferenceError` 的候选产出视图。
- Worker 冷启动：编译 0.18s、运行时 0.20s，均远小于用户等待。
- React 渲染性能/帧率：流式期间无长任务，无 FPS 下降证据。
- 后端 SSE/协议：浏览器在 35.7s 已收到围栏并持续触发编译，链路本身通。

---

## 3. 目标与非目标

### 目标

1. **消除 `redeclaration`**：同一块在流式期间反复 `load`，以及从 partial 切到 final，都不能因顶层 `const/let/function` 而报重复声明；完整代码在“流式会话”和“全新会话”得到一致的视图树。
2. **首帧提前**：模型一开始流式输出 JS（并且 `return` 的 JSX 结构已有可渲染部分）后，尽快出现第一帧静态骨架/卡片，而不是等数据全部写完；目标：围栏出现后 **≤ 2–3 秒**（同轮 4832 回放：首帧从“无”提前到 ≤ 30% 代码位置，理想为 `return` 内第一个闭合子树处）。
3. **首帧之后持续流式**：数据对象/数组逐条到达时持续刷新，且新增节点沿用已有的逐节点入场动画（`cute-node-enter`），不整块跳变。
4. **定版仍严格**：完成流式后必须用真实代码（不带占位）校验；真实语法/运行时错误仍进入现有诊断与 Autofix，不吞错。
5. **性能不回退**：交互 P95、Worker 冷启动、组件浏览器验收不回归。

### 非目标

- 不改后端协议、SSE、数据库表、会话投影或 OpenUI 旧链路。
- 不做服务端编译，不引入 Node sidecar。
- 不把 `CompileScheduler` 节流直接去掉，不做推测性的 Worker/性能优化。
- 不改变 `Block()` / hooks / 组件注册表的对外契约。
- 不重构与本次问题无关的 `completion.ts` 字符串/模板扫描逻辑。

---

## 4. 修复设计（根因方案）

按依赖顺序实施：先修 P0-1（作用域），再做 P0-2（首帧预览），最后补提示词和验收。每个阶段都可独立验证与回滚。

### 阶段 A：每次 load 使用独立词法作用域（P0-1，最高优先）

**改动位置**：

- `ui/src/lib/cuteui/runtime/sandbox.ts`
- `ui/src/lib/cuteui/runtime/prelude.ts`
- 相关测试 `sandbox.test.ts` / `block-runtime.test.ts`

**设计**：

1. 在 `SandboxSession` 内，每次 `load`（以及 `rollback` 重放 `lastGoodCode`）都先把编译产物包进**新的函数作用域**再求值：

   ```js
   (function () {
     /* 这里放本次编译产物（函数 Block、顶层 const PARTS、LINKS 等） */
     globalThis.__cuteBlock = Block;
   })();
   ```

   - 顶层 `const/let/var/function` 全部只属于本次函数作用域，不再写入 QuickJS 全局词法环境 → 从根上消除 `redeclaration`。
   - `globalThis.__cuteBlock` 作为唯一出口；函数作用域内的 `Block`、`PARTS`、`LINKS` 和事件处理函数闭包都完整保留。
   - `prelude.ts` 的 `render()` 改为调用 `globalThis.__cuteBlock`（若不存在则抛出可读错误“Block 未定义”），不再依赖自由变量 `Block` 的全局提升。
   - 复用 hooks / shared 状态：`__cute`（`instances`、`shared`、`handlers` 等）继续常驻在 prelude 闭包里，跨 load 保留；只是模型脚本的顶层词法作用域每次重建。
2. 每次 load 前清空 `globalThis.__cuteBlock`（或记录旧值），失败时不会沿用上一次的 Block；`rollback` 重放 `lastGoodCode` 时同样走这段包装逻辑。
3. 保持现有 `load` 的快照/回滚语义：失败时恢复 hooks/shared 快照，不污染上一次有效状态；首次加载失败也回滚。
4. 不保留“未包装直接 eval”的旧分支（避免新旧混用）；`SandboxSession` 成为唯一包装点，`worker` 仍只传原始编译产物。

**测试（`ui/src/lib/cuteui/runtime/sandbox.test.ts`）**：

- 同一沙箱连续 `load` 两次同一份含顶层 `const DATA = [...]` 的代码：两次都成功、无 `redeclaration`，视图一致。
- 第二次把顶层 `const DATA` 改成不同值：第二次视图反映新值，且 `useState` 状态保留。
- 含 `function Block()` + `const PARTS` + `const LINKS` 的 stream 片段多次 load：不报重复声明。
- 某次 load 抛错后回滚：`lastGoodCode` 的视图与 handlers 仍可用，下一次合法加载正常。

**验收**：用本轮 4832 真实输出回放，令当前实现的“0 次视图 / 428 次 redeclaration”变为“无 redeclaration，且在 87% 前不因重复声明失败”；把同轮完整代码在流式会话与全新会话中渲染出的顶层结构/节点数比对一致。

---

### 阶段 B：流式“占位预览”，让 Block 在数据未到时也能出首帧（P0-2）

问题：只做阶段 A 后，4832 的首帧仍要等到 87%（`LINKS` 开始出现），因为 `Block()` 顶部 `PARTS[selected]` / `LINKS.filter(...)` 会抛 `ReferenceError`。要做到“一开始输出 JS 就长出界面”，必须在**未定版的 partial 阶段**容忍“尚未流到的数据绑定”。

**改动位置**：

- `ui/src/lib/cuteui/runtime/sandbox.ts`（`load` 增加 `preview?: boolean` 选项）
- `ui/src/lib/cuteui/runtime/prelude.ts`（占位值语义 + 状态清理）
- `ui/src/lib/cuteui/runtime/block-runtime.ts` / `worker-transport.ts` / `runtime.worker.ts`（透传 `preview`）
- `ui/src/lib/cuteui/runtime/message-runtime.ts`
- `ui/src/components/cuteui/CuteUiBlock.tsx`（`final` 与 `preview` 的切换）
- 测试：`sandbox.test.ts`、`stream-replay.test.ts`、`block-runtime.test.ts`、`CuteUiBlock.test.tsx`

**触发条件（严格限定）**：

- 仅当 `!final`（围栏未闭合/仍在流式）且本次编译需要 partial 发布时允许 `preview`；**定版（`final === true`）绝不使用占位**，真实诊断/Autofix 语义不变。
- 当一次 preview `render()` 抛 `ReferenceError: X is not defined`，且候选代码里没有声明 `X`、`X` 不属于 runtime 内置名（`h` / `Fragment` / `use*` / `__cute` 等）时，认定 `X` 是“尚未流到的外部数据”。

**占位策略**：

1. 在包装后的函数作用域顶部注入 `var X = __cute.previewValue();`（只对缺失的少数标识符，逐个追加，最多 8 个；每次重试前回滚 hooks/shared 快照，避免失败渲染污染状态）。
2. `__cute.previewValue()` 返回一个惰性占位代理：
   - 属性访问返回自身；作为函数调用返回自身；作为取值参与 JSX props/文本时由 prelude 识别并丢弃（`pushChild` / `serialize` / `toJson` 对占位值返回空，不生成节点和 JSON 字段）。
   - 常用数组操作：`map` / `filter` / `slice` / `concat` / `forEach` 返回空数组或空操作；`length` 为 `0`；`Object.keys(占位)` 为 `[]`；`String(占位)` 为 `''`。这样 `Object.keys(PARTS).map(...)`、`related.map(...)` 等数据驱动的列表先渲染空列表，周围静态标题/卡片照常显示。
   - `view === 'anatomy'` 这类比较为 `false`；`??` / `||` 不做特殊处理（它们对对象占位不生效，因此**不能**让占位值进入持久状态，见下一条）。
3. **状态卫生（关键）**：preview 渲染期间创建的 hook/shared 槽位带上 `preview` 标记。若用户通过 setter 主动修改该槽位，就清掉 `preview` 标记，视作用户真实状态保留；真实数据到达、以非 preview 方式重渲染时，只让仍带 `preview` 标记的槽位按真实初始值重建。这样 `useState(PARTS[0]?.id ?? 'cpu')` 和 `useState(Object.keys(PARTS)[0])` 在预览期写入的对象/`undefined` 都不会污染最终状态，而用户已经操作的控件不会被覆盖。该规则同时覆盖 `useState`、`useReducer`、`useRef`、`useMemo` 与 `useValue`，并在快照/回滚里保留标记。
4. `SandboxSession.load` 在 preview 重试期间不返回“被占位吃掉的 ReferenceError 诊断”；其他真实错误仍记录（但流式 UI 不展示诊断，只有 final 展示）。预览成功后返回视图，视为一个普通新版本发布；若所有重试都失败，沿用上一版视图/占位，不影响原有行为。

**preview 标志的传递与发布**：

1. `CuteUiBlock` 的 `final` 已经能区分“围栏已闭合/非流式”与“仍在流式”，直接传 `preview: !final`。
2. 传递链：`CuteUiBlock.pumpPublish` → `MessageRuntime.publish` → `BlockController.publish` → `BlockRuntimePool.load` → `BlockTransport.load` → `runtime.worker` 的 `load` 消息 → `SandboxSession.load`。
3. **必须把 `preview` 纳入发布去重键**：`latestPublishRef` / `publishedRef` 当前只比较 `code + sourceHash`；当同一份代码从 `preview: true` 变成 `preview: false`（流式结束定版）时必须重新发布一次，否则定版校验会被去重跳过、占位错误被带进最终状态。`useEffect` 依赖也加入 `final`/`preview`。
4. `BlockRuntimePool` 的 `park` / `restore`（LIFO 快照恢复代码并 reload）继续可用；快照保存 code/sourceHash/preview 三个值，避免“流式中途卸载一个已经用预览占位渲染成功的块，恢复时却按严格模式加载”而失败；恢复后仍由 `CuteUiBlock` 用当前 `final` 决定下一次发布是否 preview。

**测试**：

- 构造与 4832 同结构的 fixture（`return` 在前、`const PARTS/LINKS` 在后，Block 顶部依赖它们）：
  - preview 模式下在数据尚未出现时即可产出首帧（静态骨架有 `Stack/Card/Heading` 等节点）；
  - 数据逐步到达时视图持续更新，节点数单调增长；
  - 定版用真实代码加载：结果与全新沙箱一致，无占位残留、无 redeclaration。
- `useState(PARTS[0]?.id ?? 'cpu')` 的预览→真实切换：首次真实渲染后 state 是真实 id，不是占位对象；若用户在预览期主动改过该 state，则保留用户值。
- `preview: true` 下的未定义标识符不产生诊断；`final: true` 下同样代码必须返回真实的 `ReferenceError` 诊断，绝不能 stub。
- `CuteUiBlock`：同 code/sourceHash 从 `final=false` 切到 `final=true` 时必须触发一次非 preview 发布。
- 占位代理在 `serialize` / `toJson` / `Object.keys` / `.map` / `String()` 下行为符合上面的契约（单独单测）。

**验收指标（回放 4832 真实输出）**：

| 场景 | 当前 | 阶段 A 后 | 阶段 A+B 后目标 |
|---|---:|---:|---:|
| 首帧出现位置 | 无 | 87% | ≤ 30%（最好在 `return` 内首个闭合子树处） |
| 流式期间可见视图更新次数 | 0 | 102 | ≥ 40 |
| `redeclaration` 次数 | 428 | 0 | 0 |
| 定版视图与 fresh 会话一致 | 否 | 是 | 是 |

---

### 阶段 C：提示词与输出契约对齐（P1-1）

**改动位置**：

- `ui/src/lib/cuteui/prompt.ts`（常驻提示词源）
- 生成物（必须执行 `pnpm cuteui:build` 同步）：
  - `ui/src/generated/cuteui/prompt-resident.txt`
  - `Cute-agent-domain/src/main/resources/cuteui/prompt-resident.txt`

**具体约定**：

1. 明确禁止在 `Block` 之后写顶层 `const/let` 数据：
   - 反例：`function Block(){...} const PARTS = [...]`（流式阶段 `PARTS` 不存在，会拖慢首帧，也可能触发历史版本的重复声明 bug）；
   - 正例：`function PARTS() { return [...] }`（函数声明提升，可放在 `Block` 之后），或数据写在 `Block` 内 `return` 前，或直接内联在 JSX 中。
2. 要求“先写不依赖大数据的骨架”：先输出标题/主卡片/分区骨架并立即 `return`，再补数据密集的列表/详情；数据特别大时拆成多个 `cute-ui` 块（第一块骨架，后续块补详情）。
3. 给一个短的正例（`function Block()` 先返回骨架 + `function DATA()` 提升声明）和一个反例，避免模型继续误用顶层 `const`。
4. 不新增“遇到顶层 const 就报错”的编译诊断：阶段 A 后它在语义上是合法 JS；以提示词引导 + 阶段 B 预览兜底为主。

**注意**：改了 `prompt.ts` 后要 `pnpm cuteui:build` 并重启后端（`start-all.ps1`）才能让真实模型 E2E 使用新提示词；不要在旧后端进程上验证提示词效果。

---

## 4.4 本轮代码级实现与修改思路

这一节是本轮真正要落到代码里的设计。原则是：**复用现有编译补全、Worker 池和 React 视图树，不新增解析库、不替换 Cute UI 的 JSX 契约；只补四个缺口：每次加载的隔离、流式缺数据的预览、失败保留上一版、定版严格重验。**

### 4.4.1 沙箱：一次 load 一个独立函数作用域

**要解决的问题**：同一个 `SandboxSession` 重复把模型代码 `evalCode` 到 QuickJS 全局作用域，模型在 `function Block()` 后写的顶层 `const PARTS/LINKS` 会残留在全局词法环境，下一次同名声明显然报 `SyntaxError: redeclaration`。这不是动画或性能问题，而是候选代码之间共享了本不该共享的作用域。

**实现方式**：

1. `SandboxSession` 不再保存裸的 `lastGoodCode`，改为保存 `lastGood: { code: string; stubs: string[] }`，其中 `stubs` 只记录这一次成功渲染用到的预览占位名。
2. 每次加载用同一个包装器把本次编译产物放进新的 IIFE：

   ```js
   (function () {
     var MISSING = __cute.previewValue(); // 仅预览时存在
     /* 本次模型编译产物，Block / PARTS / LINKS 都在这个函数作用域内 */
     if (typeof Block === 'function') globalThis.__cuteBlock = Block;
   })();
   ```

   这样：顶层 `const/let/var/function` 每次只活在本候选作用域中；正常发布时旧作用域被新 `__cuteBlock` 替换；失败时旧作用域不会被修改。
3. `prelude.ts` 的 `render()` 不再直接引用全局 `Block`，改为读取 `create/load` 写出的 `globalThis.__cuteBlock`。不存在时抛出可读错误“界面代码尚未定义 Block()”，不猜测、不复用旧候选。
4. 每次尝试候选前先清空 `globalThis.__cuteBlock`（但不清空 `instances/shared`），避免候选语法失败后误用上一版的 Block。
5. 失败回滚分两步：先恢复 `before` 快照的 hooks/shared 状态，再用 `lastGood.code + lastGood.stubs` 重新建立 `__cuteBlock` 并重渲染，重建 handler id → 新函数的映射，保证上一版控件仍可点击。
6. `rollback` 仍由宿主 `BlockController` 的“无 view 不覆盖当前 view”保护兜底；沙箱回滚失败也不能把异常抛到主线程。

**为什么用函数作用域而不是每次新建 QuickJS Worker**：

- Worker/QuickJS 冷启动约百毫秒，而且交互事件需要持续访问同一个 hook/shared 状态；每次重建会丢状态。
- IIFE 只隔离**模型脚本的顶层词法声明**，`__cute` 的 hooks/shared 仍跨 load 保留，正好同时满足“不重复声明”和“状态不丢”。

**修改文件**：`ui/src/lib/cuteui/runtime/sandbox.ts`、`ui/src/lib/cuteui/runtime/prelude.ts`。

---

### 4.4.2 预览占位：让未到数据的静态骨架先出现

**要解决的问题**：即使每次 load 独立作用域，`Block()` 开头仍可能执行 `const p = PARTS[selected]`，而 `PARTS` 要到代码后半段才开始出现；严格模式会一直抛 `ReferenceError`，首帧仍然要等到 87% 代码处。

**实现方式**：

1. `SandboxSession.load(code, sourceHash, { preview?: boolean })` 增加第三个参数；只有 `CuteUiBlock` 的 `final === false` 才传 `preview: true`。定版 `final === true` 永远传 `preview: false`，保持严格诊断和 Autofix 语义。
2. 先按严格模式尝试加载。只有捕获到 `ReferenceError: X is not defined`，且 `preview === true`、`X` 不是 `Block`/`__cute` 内置名、不在 `BANNED_IDENTIFIERS` 中时，才把 `X` 加入本次占位列表，恢复快照后重试；最多 8 个标识符，按首次报错顺序逐个补齐。每轮重试前恢复快照，防止失败尝试污染 hook 状态或残留 action。
3. 在包装 IIFE 顶部注入 `var X = __cute.previewValue();`。只注入当前缺失的名字；不会覆盖已经写出来的真实声明，也不会替 `useState()` 等未写完的调用凭空补参数。
4. `prelude.ts` 的 `__cute.previewValue()` 返回一个惰性占位 Proxy，目标是“让未完成代码不因访问数据而崩溃，同时不要把占位内容画出来”：
   - 属性访问继续返回占位；可以当函数调用；`length === 0`；
   - `Object.keys(占位)` 为 `[]`，空迭代器，`map/filter/slice/concat/flatMap` 返回空数组，`forEach` 空操作，`some=false`、`every=true`、`includes=false`、`join=''`；
   - `toJson(占位)` 返回 `undefined`，`serialize(占位)` 返回 `null`，`pushChild` 直接丢弃占位；
   - `JSON.stringify(占位)` 不会被写入 props、文本、shared 或最终 view。
5. 预览只负责让**真实存在的静态骨架**先显示，例如 `Stack`、`Heading`、`Card`、空数组列表和默认标题；不会为缺失的 `PARTS` 编造可见数据。
6. 预览期间产生的 hook/shared 状态必须可撤：
   - `useState/useReducer/useRef/useMemo/useValue` 在 `previewMode=true` 时创建的槽位带 `preview: true`；
   - 用户通过 setter 改动了该状态时，setter 清掉 `preview`，当成用户真实状态保留；
   - 下一次非 preview 渲染时，只有仍带 `preview: true` 的槽位按真实初始值重建，从而清掉 `PARTS[0]?.id ?? 'cpu'` 或 `Object.keys(PARTS)[0]` 在预览期留下的占位/undefined，但不覆盖用户已经操作的状态；
   - `snapshot()/restore()` 保留 `preview` 标记，使失败回滚不会把预览状态误洗成真实状态；`sharedValues` 跳过预览值，避免跨块广播假数据。
7. `preview` 的结果只在“能产出非空 view”时发布；如果预览仍失败，`SandboxSession` 回滚到上一版 `lastGood`，`BlockController` 继续保留上一版 view，页面不闪白。

**为什么不用“固定占位组件列表”**：

- 参考项目 intelligent-ui 的 fallback 是每个组件自己声明的默认值；Cute UI 未来组件多，不能在运行时硬编码一套“每个组件假装长什么样”的映射。
- 现有模型协议是 JS 函数，缺失值可能出现在任意对象/数组访问里，Proxy 才能不改变模型语义地让代码继续执行到静态骨架；而且所有占位在序列化出口统一丢弃，不会污染真实 UI。

**修改文件**：`ui/src/lib/cuteui/runtime/prelude.ts`、`ui/src/lib/cuteui/runtime/sandbox.ts`、`ui/src/lib/cuteui/runtime/block-runtime.ts`、`ui/src/lib/cuteui/runtime/message-runtime.ts`、`ui/src/lib/cuteui/runtime/worker-transport.ts`、`ui/src/lib/cuteui/runtime/runtime.worker.ts`、`ui/src/components/cuteui/CuteUiBlock.tsx`。

---

### 4.4.3 候选事务：任何半截代码都不能冲掉上一版

**现状**：`BlockController.apply()` 已经只在 `result.view` 非空时覆盖 `view` 并递增 version；`SandboxSession` 也已经先快照再加载。本轮在此基础上补齐两点：

1. 沙箱回滚必须**用同一份包装器重建上一版 Block**，否则 `globalThis.__cuteBlock` 在失败尝试后可能指向半截代码或为空；`restoreLastGood(before, good)` 专门做这件事。
2. `BlockRuntimePool` 的 `park/restore` 快照记录 `preview`，防止卸载后恢复一个预览成功的块时丢掉占位能力；如果是真实数据到达后的定版加载，`preview` 为 `false`，恢复也严格。
3. 任何 `preview: false` 的发布（流式结束定版）都不能被 `code + sourceHash` 去重跳过：`CuteUiBlock` 的 `latestPublishRef`、`publishedRef`、effect 依赖都要包含 `preview`（等价于 `!final`），确保同一份代码从“占位预览”切换到“严格校验”时一定重发一次。
4. `ViewTree` 已有的稳定 key 与 `cute-node-enter` 保留；不增加新的全局 loading 遮罩、不在每次更新时卸载整块重挂。预览→真实只做节点级 React diff，新出现的节点沿用现有错峰入场动画。

**修改文件**：`ui/src/lib/cuteui/runtime/sandbox.ts`、`ui/src/lib/cuteui/runtime/block-runtime.ts`、`ui/src/components/cuteui/CuteUiBlock.tsx`（其余 `ViewTree`/`cuteui.css` 已有相关能力，不为本次额外重构）。

---

### 4.4.4 编译链路：继续只提交“最后完整 JSX 子树”

**现状**：`completion.ts` 的 `completionCandidates()` 已经按“丢掉正在写且没有完整子元素的元素，只补父级闭合标签/括号”产出候选；`tryClose()` 明确禁止对未写完的 hook 调用补实参，`completionFabricatesCall()` 阻止 `useState()`、`foo(a +` 之类被伪造。这与 openblocks-ui 的 `prefix()` “只切在完整节点，不合成表达式/handler 内部”是同一类思路。

**本轮不重写解析器**：

- 不引入 Lezer/Acorn，不改变 `compileSource` 返回的 `status: partial/complete/incomplete/error` 契约；
- 只补测试证明：4832 结构（`Block` 在前、`const PARTS/LINKS` 在后）在数据未到时能由 preview 出首帧；后续每出现一个完整对象/数组元素，候选会给出新 view，节点数量逐步增长；
- 如果发现补全器会把不完整的表达式或 hook 调用错误收口，修 `completion.ts` 的边界；否则不动它，避免把“首帧问题”误修成解析器重写。

**修改文件**：本轮实际实现只在测试或确认边界 bug 时改 `ui/src/lib/cuteui/completion.ts`；`compile.ts` 保持现有失败/诊断语义。

---

### 4.4.5 提示词与生成物：让模型少写“先调用后声明”

**实现方式**：

1. 在 `ui/src/lib/cuteui/prompt.ts` 增加明确规则：
   - 先写一个不依赖大块数据也能渲染的 `return (<...>)` 骨架；
   - 数据尽量内联在 JSX 中，或写成会提升的函数声明 `function DATA() { return [...] }`；不要写 `function Block() {...} const DATA = [...]` 这种 Block 后的顶层 `const/let`；
   - 长列表的每项提供稳定 `key`，方便逐项更新时不重挂；
   - 静态标题、卡片、按钮先于数据密集的列表；如果数据很大，拆成多个 `cute-ui` 块。
2. 用 `pnpm cuteui:build` 同步生成物：
   - `ui/src/generated/cuteui/prompt-resident.txt`
   - `Cute-agent-domain/src/main/resources/cuteui/prompt-resident.txt`
3. 不在提示词里承诺“会有 60fps 动画”；只要求模型输出对增量渲染友好的代码。

**修改文件**：`ui/src/lib/cuteui/prompt.ts`、两个生成物（由构建命令生成，不手改）。

---

### 4.4.6 发布链路：把预览标志完整传到沙箱

数据流固定为：

```text
CuteUiBlock (final = false → preview = true)
  → MessageRuntime.publish(..., { preview })
  → BlockController.publish(..., { preview })
  → BlockRuntimePool.load(..., { preview })
  → runtime.worker load message { preview }
  → SandboxSession.load(code, sourceHash, { preview })
```

每个中间层都不自行判断“是不是流式”，只透传 `preview`；唯一判断点是最上层 `CuteUiBlock` 的 `final`。这样不会出现“编译层认为是 partial、运行时却按 final 严格跑”的状态错位。

`CuteUiBlock` 的发布去重键从：

```ts
{ code, sourceHash }
```

改为：

```ts
{ code, sourceHash, preview }
```

并让触发发布的 effect 依赖同时观察 `preview`。这是定版严格校验的最后一道保险：即使模型最后闭合出与 partial 完全相同的转译代码，也会以 `preview: false` 再跑一次。

---

### 4.4.7 文件改动清单

| 文件 | 改动 | 不改什么 |
|---|---|---|
| `ui/src/lib/cuteui/runtime/prelude.ts` | 预览 Proxy、预览状态标记、占位出口过滤、`__cuteBlock` 入口、快照标记 | 不改变公开 hooks 名称和组件调用语义 |
| `ui/src/lib/cuteui/runtime/sandbox.ts` | IIFE 包装、`lastGood`、预览重试、事务回滚、定版严格 | 不换 QuickJS、不降低内存/超时限制 |
| `ui/src/lib/cuteui/runtime/block-runtime.ts` | 透传 load options、池快照记录 preview | 不改 LRU 上限、不重构调度器 |
| `ui/src/lib/cuteui/runtime/message-runtime.ts` | 透传 preview | 不改跨块 shared 广播语义 |
| `ui/src/lib/cuteui/runtime/worker-transport.ts` | Worker 请求带 preview | 不增加新 Worker 类型 |
| `ui/src/lib/cuteui/runtime/runtime.worker.ts` | Worker 把 preview 交给 SandboxSession | 不把业务判断塞进 Worker |
| `ui/src/components/cuteui/CuteUiBlock.tsx` | `final → preview`、去重键包含 preview | 不改用户交互事件/动作派发 |
| `ui/src/lib/cuteui/prompt.ts` | 补“骨架先行/数据后置/稳定 key”规则 | 不改组件清单、不改协议字段 |
| `ui/src/lib/cuteui/compile.ts` / `completion.ts` | 默认不改；仅由测试暴露真实边界 bug 时定点修 | 不引入新解析库、不重写补全器 |
| `ui/src/components/cuteui/ViewTree.tsx` / `ui/src/lib/cuteui/cuteui.css` | 默认不改；复用已有 key/入场动画 | 不为了“看起来流畅”叠加新动画层 |
| 测试文件 | 见下节矩阵 | 不删旧回归用例 |

---

### 4.4.8 本轮测试矩阵（先红后绿）

1. `sandbox.test.ts`
   - 同一 session 连续 load 两份含顶层 `const DATA` 的代码：第二次不报 `redeclaration`，两次都能渲染；
   - 顶层 `const PARTS/LINKS` 在 `Block` 后的流式 partial：`preview: true` 能在数据未出现时出静态骨架，`preview: false` 仍报真实 `ReferenceError`；
   - 预览 period 的 `useState(PARTS[0]?.id ?? 'cpu')` 在真实数据到达后变成真实值；用户先 `setState` 的值保留；
   - 失败候选回滚后，旧版的按钮 handler 仍可点击，且新合法候选能继续 load；
   - 预览值不会出现在 view 的 props、文本、children、`sharedValues` 中。
2. `stream-replay.test.ts`
   - 新增 4832 结构 fixture（`function Block()` 在前、`const PARTS/LINKS` 在后，Block 开头访问它们）；
   - 按 16 字符/块回放，记录首帧位置、可见更新次数、最大单次节点跳变、`redeclaration` 次数；
   - 要求 `firstVisibleAt` 出现在首个完整 JSX 子树附近（目标 ≤ 25–30% 代码位置），可见更新 ≥ 40，`redeclaration === 0`，定版 view 与 fresh session 的顶层结构和节点数一致。
3. `block-runtime.test.ts` / `CuteUiBlock.test.tsx`
   - `load` 的 preview options 透传；
   - 同 code/sourceHash 从 `final=false` 切到 `final=true` 必再发布一次；
   - 发布期间的 latest-only/coalescing 行为保持，且首帧出现不等待流结束。
4. 既有门禁
   - `pnpm exec vitest run src/lib/cuteui src/components/cuteui`
   - `pnpm exec tsc -b --pretty false`
   - `pnpm cuteui:check`（生成物一致）
   - 视时间补 `cuteui:bench`、`cuteui:accept`；真实模型 E2E 作为最终体验验收，不能用单测代替。

---

### 4.4.9 明确的执行顺序

1. 先完成 `prelude.ts` 的 `__cuteBlock`、预览 Proxy、状态 preview 标记与序列化过滤（已经开始的代码修改按此对齐）。
2. 再完成 `sandbox.ts` 的 IIFE 包装、`lastGood`、预览重试、回滚，跑 `sandbox.test.ts`。
3. 再打通 `CuteUiBlock → MessageRuntime → BlockController → BlockRuntimePool → worker` 的 `preview` 透传与去重键，跑组件/运行时测试。
4. 加 4832 结构回放 fixture，先确认红灯（首帧晚/节点跳变大），再实现/修正到绿灯；确认 `completion.ts` 只在必要时改。
5. 更新 `prompt.ts`，执行 `pnpm cuteui:build`，同步生成物。
6. 跑完整 Cute UI 测试、类型检查、构建和文档检查；最后重启后端做一轮真实 E2E，记录首帧延迟、更新次数、无 `redeclaration`/Autofix 失败，并把结果写入本计划 `## 9` 后归档。

以上方案不包含分类栏自动切换，也不改变后端事件协议、SSE、数据库或旧 OpenUI 链路。

---

## 5. 实施步骤（按顺序）

1. **A-1**：在 `sandbox.ts` 加“每次 load 新函数作用域 + `globalThis.__cuteBlock`”包装；改 `prelude.ts` 的 `render()` 改为通过 `__cuteBlock` 调用 Block；处理 `rollback` 重放 `lastGoodCode`。
2. **A-2**：补 `sandbox.test.ts` / `block-runtime.test.ts` 用例（顶层 const 重复 load、状态保留、失败回滚、完整代码/新会话一致）。
3. **A-3**：把阶段 A 跑回放脚本，确认 4832 不再有 `redeclaration`，记录首帧从“无”到 87% 的基线变化。
4. **B-1**：在 prelude 增加 `previewValue()` 哨兵及 `serialize` / `toJson` / `pushChild` 识别；增加 `dropPreviewState()`。
5. **B-2**：`SandboxSession.load(code, sourceHash, { preview })` 实现 `ReferenceError` 捕获 → 回滚 → 注入占位 → 重试（上限 8、只对未声明且非内置名）；`preview=false` 时保持严格。
6. **B-3**：沿 `CuteUiBlock → MessageRuntime → BlockController → BlockRuntimePool → BlockTransport → runtime.worker` 透传 `preview`；修改 `CuteUiBlock` 的发布去重键包含 `preview`，确保 final 同代码会重新发布。
7. **B-4**：补预览/定版/hooks 卫生/发布切换/回放指标测试，更新 `stream-replay.test.ts`（含 4832 结构 fixture）；确认阶段 A+B 的回放指标达标。
8. **C-1**：更新 `prompt.ts` 并运行 `pnpm cuteui:build`，检查生成物一致（不改后端 Java 代码）。
9. **D-1**：重启服务，用真实模型跑 E2E（同题），记录围栏→首帧时间、可见更新次数、redeclaration 数、Autofix 次数、最终页面状态。
10. **D-2**：同步更新文档（见第 7 节），跑文档检查；完成并把本计划移入 `docs/plans/archive/2026-12/`，在 `## 结论与遗留项` 补上实测结果。

---

## 6. 验证方式

### 6.1 单测 / 回放（每次提交必跑）

```powershell
cd ui
pnpm exec vitest run src/lib/cuteui src/components/cuteui
pnpm exec tsc -b --pretty false
pnpm cuteui:check
```

通过标准：

- 新增 `sandbox` / `stream-replay` / `block-runtime` / `CuteUiBlock` 用例全部通过；
- 原 153 个 cuteui 用例不回归（当前基线 24 个文件 / 153 用例）；
- `cuteui:check` 无差异（提示词生成物与 registry 哈希一致）。

### 6.2 回放验收（阶段 A / A+B 分别记录）

使用 4832 的真实输出（提取 `cute-ui` 代码 15460 字符 / 972 chunk）或等价的已固化 fixture，复用浏览器同款“16 字符/块 + partial 补全 + 真实 `SandboxSession`”流程，记录：

| 指标 | 当前基线 | A 后 | A+B 目标 |
|---|---:|---:|---:|
| 首帧出现位置（字符占比） | 无 | 87% | ≤ 30% |
| 可见视图更新次数 | 0 | 102 | ≥ 40 |
| `SyntaxError: redeclaration` 次数 | 428 | 0 | 0 |
| 定版与 fresh 会话视图一致 | 否 | 是 | 是 |
| 首帧前 `ReferenceError` 次数 | 505 | 830（无预览） | 仅剩不触发预览的真实错误或 0 |

### 6.3 真实浏览器 E2E（服务启动后）

前置：`scripts/start-all.ps1` 启动全栈（确保后端已重启以加载新提示词），Ego Lite 打开 `http://localhost:3000/`，登录 `root`。

操作：新建任务 → 发送“用智能界面展示一下整个电脑的组成” → 用探针记录时间线。

通过标准（建议连续 3 轮，至少 2/3 达标）：

1. `cute-ui` 围栏出现后 **≤ 2–3 秒**出现首个 `.cute-ui-block`（当前同题实测 ≥ 21 秒无首帧）；
2. 流式过程中可见更新 ≥ 20 次（当前基线 0 次视图；旧实现整段约 10 次）；
3. 全流程不出现 `SyntaxError: redeclaration of ...`；
4. 真实语法错误以外的运行不触发 Autofix；如触发，诊断正确且修复后不需要刷新即可显示完整界面；
5. 最终 `.cute-ui-block` 的节点结构与“全新会话/定版编译”一致，不出现“修复预算已耗尽”；
6. 页面无长时间占位（首帧后持续有节点增长），`prefers-reduced-motion` 下无动画异常。

### 6.4 回归门禁

```powershell
cd ui
pnpm cuteui:eval
pnpm cuteui:bench
pnpm cuteui:accept
cd ..
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

- `cuteui:eval`：编译/渲染/验收 30/30；
- `cuteui:bench`：交互 P95 不高于基线（2026-12-26 基线 `interactionMedianMs 0.5 / P95 0.8`，编译 Worker 冷启动约 61ms、运行时约 136ms）；
- `cuteui:accept`：IME、7 个核心交互、20 个扩展交互矩阵、110 组件亮/暗通过；
- 文档检查：`failures: 0`、`broken links: 0`、`broken code anchors: 0`。

---

## 7. 风险与权衡

1. **占位值进入 hook/shared 状态**：`useState(PARTS[0]?.id ?? 'cpu')` 在 preview 下会拿到占位对象。必须按阶段 B 第 3 条清理占位污染（只清含占位值的槽位），并写测试；不能让占位值带进真实渲染。
2. **预览掩盖真实错误**：只在 `!final` 且仅对“未声明 + 非内置名”的 `ReferenceError` 启用；final 永不 stub，真实诊断/Autofix 不变。若预览期间遇到其他真实错误，仍按现有逻辑回滚并保留上一视图。
3. **视觉跳动**：占位骨架 → 真实数据会带来布局变化；沿用现有 `cute-node-enter` 入场动画和稳定 key，必要时在验收页专门看亮/暗与长列表。
4. **回滚/恢复要求**：`rollback()` 重放 `lastGoodCode` 必须带同样的包装与（如需）占位列表；`BlockRuntimePool` 的 park/restore 会重载代码，阶段 A 后不再可能触发重复声明。
5. **性能**：包装 IIFE 每次 load 只多一次函数调用；占位重试上限 8 次，每次 `SandboxSession` 是同步毫秒级；必须跑 `cuteui:bench` 证明无回退。
6. **兼容性**：模型输出的顶层 `const/let/var/function` 一律只在其本次函数作用域生效；`globalThis.__cuteBlock` 仅作为内部渲染出口，不暴露宿主能力（`globalThis` 仍在禁用名单里）。
7. **最终一致性**：定版必须重新发布一次（含 preview 标志变化），不能因为 `code + sourceHash` 相同而跳过，否则会出现“预览视图 + 未做真实校验”的假绿。

---

## 8. 文档影响

按 `docs/DOCUMENTATION.md` 的“文档影响”要求：

- 新增/更新：
  - `docs/architecture/cute-ui-runtime.md`：补充“每次 load 使用独立词法作用域”“流式 preview 占位/定版严格”的当前系统规则与关键不变量；
  - `docs/reference/test-suite-map.md`：登记新增的沙箱作用域/首帧预览/回放测试保护关系；
  - `docs/architecture/frontend-architecture.md`、`docs/product/feature-matrix.md`：若首帧体验发生用户可见变化，补一行说明；
  - 本计划完成后移入 `docs/plans/archive/2026-12/`，在 `## 结论与遗留项` 填实测指标。
- 是否需要更新能力地图：否（不新增产品能力，只修复现有智能界面首帧/稳定性）。
- 是否需要更新架构文档：是（见上）。
- 是否需要更新参考文档：是（`test-suite-map.md`；若新增测试命令需在 README 登记）。
- 是否需要写决策记录：否（不涉及长期架构决策的取舍，沿用现有 JS 运行时方案）。
- 是否需要更新 known-drift：否（本次以代码/实测为准，无历史文档冲突）。
- 是否需要重跑 zread：否。
- 验证人 / 日期：wwz / 2026-12-26（实施完成后补验证日期）。

---

## 9. 结论与遗留项

阶段 A/B/C 与后续真实浏览器 E2E 已完成。已确认：每次 load 的独立函数作用域消除了跨次顶层声明污染；流式 `preview` 用不可序列化的占位 Proxy 让缺数据的静态骨架先出首帧，并在真实数据到达时重置未交互的预览状态、保留用户修改；`CuteUiBlock` 的发布去重键包含 `preview`，定版仍会严格重跑。阶段 C 已同步更新常驻提示词和生成物。

当前回放结果（`stream-replay.test.ts` 的 4832 结构 fixture：`function Block()` 在前，`const PARTS` 在后，Block 开头访问它；400 个分片）：

- 首帧出现在源码约 **10.2%**（第 38 个分片，早于 `const PARTS`）；
- 流式期间可见视图更新 **107 次**，最大单次节点增加 **4**；
- `redeclaration` 次数 **0**；
- 完整定版视图与 fresh session 节点数/结构一致。

已跑门禁：

- `pnpm exec vitest run src/lib/cuteui src/components/cuteui`：24 个测试文件 / **161 个测试通过**；
- `pnpm exec tsc -b --pretty false`：通过；
- `pnpm cuteui:build` 与 `pnpm cuteui:check`：生成物一致。
- `pnpm cuteui:eval`：编译 30/30、渲染 30/30、验收 30/30；
- `pnpm cuteui:bench`：主线程编译中位 0.3ms、编译 Worker 冷启动 56.7ms、运行时 Worker 冷启动 161.8ms、交互中位 0.4ms / P95 0.7ms；
- `pnpm cuteui:accept`：IME 通过、核心交互通过、扩展交互 20/20、110 组件亮/暗均通过；
- `pnpm build`：通过（仅既有 CSS 解析提示与 chunk 体积提示）；
- `scripts/check-docs.ps1`：`failures: 0`、`broken links: 0`、`broken code anchors: 0`（既有 frontmatter / 旧 verified_commit 警告未清）。

真实浏览器 E2E 已完成：

- 2026-12-26 首轮 20 个独立 session 验收：14 completed / 5 ui-error / 1 timeout；整块闪回 0、块 DOM 替换 0；自动修复成功恢复 3 轮、失败 5 轮，失败根因收敛为前端 30 秒与后端 35 秒预算倒挂、后端模型超过 35 秒、补丁落库上限 16 与重放上限 32 不一致、SVG 数值字符串被严格校验误判；
- 修复后 postfix4 20 个独立 session 验收：20/20 completed，自动修复成功恢复 5 轮、修复失败/超时 0，SVG 数值诊断 0，整块闪回 0，块 DOM 替换 0；
- postfix5 跨标签页专项复验：3 对双页并发、6 个独立 session，全部在不刷新页面时 10～34ms 内让当前行/对方行显示已完成、侧栏运行中徽标归零；
- 证据目录：`C:/Users/WWZ/ego/cuteui-postfix2-20/`、`C:/Users/WWZ/ego/cuteui-postfix4-20/`、`C:/Users/WWZ/ego/cuteui-postfix5-cross-tab/`；报告：`docs/reports/2026-12-26-cuteui-postfix-20-session-egolite-acceptance.md`。

本计划已完成并归档。剩余边界是模型自身生成长尾（验收上限 180 秒仍可能只完成 preview）和少量单帧抖动，不属于本次首帧门控/沙箱作用域/修复预算缺陷。
