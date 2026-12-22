# 029 — 文本预览：自动换行对齐 ZCode + 非换行模式横向滚动条

> 2026-12-22 王确认免验收，直接归档。

> **状态：已执行完毕（2026-10-10）**。T1–T7 全部落地。
> 用户拍板：**默认开启自动换行**（与 ZCode 的 `false` 相反），其余按本文建议项执行。
> 验证：`tsc -b` exit 0；受影响模块单测 217/217；全量 594 passed / 3 failed（全是既有基线）；
> production build 成功。**未跑 CDP 真实渲染矩阵**（R1 滚动条可见性、R2/R3 折行行定位仍是静态结论）。

> **文档性质**：可照单执行的**任务计划书**。
> `plans/027`（换行能力总盘点）与 `plans/028`（30 个扩展名逐项对照）是调研底稿，
> 本文件把它们收敛为可执行任务，并新增「横向滚动条」专项。
> 参照实现：`D:\zcode\zcode\ZCode-main\packages\ui\src`
> 验证素材：`reactor-tool/skilloutput/session-1791622237179-7097/file-preview-test-fixtures/`

---

## 1. 目标

| 编号 | 目标 | 判定方式 |
|---|---|---|
| **G1** | 文本类文件预览的**自动换行**对齐 ZCode：有开关、可持久化、覆盖全部走 `CodeViewer` 的类型 | 切开关后长行折行/恢复，刷新后保持 |
| **G2** | **非自动换行模式**下，横向溢出必须有**可见**的横向滚动条 | 长行溢出时能看到可拖拽的滚动条 |
| **G3** | 两者联动：换行开 → 折行无滚动条；换行关 → 横向滚动条出现 | 同一份文件切两次即可确认 |

---

## 2. 现状诊断

### 2.1 自动换行：能力已通，零入口

`components/ActionPanel/codeViewer/CodeViewer.tsx:282`（025 移植时已写入，正确）：

```ts
overflow: resolvedWrapLongLines ? "wrap" : "scroll",
```

`resolvedWrapLongLines = wrapLongLines ?? settings.wrapLongLines`（`:109`），
而 `settings.wrapLongLines` 硬编码 `false`（`lib/codePreviewSettings.ts:22`），
`SourceCodeView` 也不传这个 prop → **永远 `scroll`，且没有任何 UI 能改**。

同时存在**五套硬编码、三种策略**（详见 `plans/027` §2.2）：同一应用里有的永远折行、有的永远不折。

### 2.2 横向滚动条：滚动条存在，但被库设成了透明

**这是本次新增的诊断，根因很精确。**

#### 事实一：横向溢出发生在 Shadow DOM 内部，纵向在我们外层

`@pierre/diffs` 的结构（`dist/utils/createPreElement.js:8-21`、`setWrapperNodeProps.js:27`）：

```
<pre data-file data-overflow="scroll|wrap">      ← 库创建的外壳
  <code data-code>                                ← 横向滚动容器
    <div data-line>…</div>
```

关键 CSS（`dist/style.js`）：

```css
[data-code]{ overflow: var(--diffs-overflow-override, scroll) clip; scrollbar-gutter: stable; }
/*            ↑ overflow-x: scroll        ↑ overflow-y: clip */
```

→ **横向由库内部的 `[data-code]` 滚，纵向由我们外层 `CodeViewer.tsx:340` 的 `overflow-auto` 滚。**

这解释了一个不对称现象：**纵向滚动条看得见（我们全局样式画的），横向看不见（库在 shadow root 里画的）。**

#### 事实二：全局滚动条样式进不去 Shadow DOM

`global.css:745-767` 那套（`8px`、`rgba(134,134,139,0.3)`、圆角、hover 加深）
是**无作用域的 `::-webkit-scrollbar`**，对 shadow root **完全无效**。

#### 事实三：库把横向 thumb 设成全透明，hover 时的颜色也几乎等于背景

```css
[data-code]::-webkit-scrollbar{ width: 0; height: var(--diffs-scrollbar-gutter); }  /* 默认 6px */
[data-code]::-webkit-scrollbar-thumb{ background-color: #0000; }                    /* 全透明 */
[data-file]:hover [data-code]::-webkit-scrollbar-thumb{
  background-color: var(--diffs-bg-context);
}
```

而 `--diffs-bg-context` 的定义是：

```css
--diffs-bg-context: var(--diffs-bg-context-override, light-dark(
  color-mix(in lab, var(--diffs-bg) 98.5%, var(--diffs-mixer)),   /* 亮色：98.5% 背景 + 1.5% 白 */
  color-mix(in lab, var(--diffs-bg) 92.5%, var(--diffs-mixer))    /* 暗色：92.5% 背景 + 7.5% 白 */
))
```

→ **98.5% 背景色混 1.5% 白 ≈ 背景本身**。即使 hover 也几乎看不见。
这就是「没有横向滚动条」的直接原因。

#### 修复通道已经现成

`components/ActionPanel/codeViewer/utils.ts:24-31` 的 `CODE_VIEWER_UNSAFE_CSS`
就是往 shadow root 注入 CSS 的官方入口（gutter `+` 的 tooltip 已经在用它），
且注入到库的 **`unsafe` 层**（库的层序是 `@layer base,theme,rendered,unsafe`），**优先级最高**。

---

## 3. 范围

### In（本次做）

| # | 项 | 说明 |
|---|---|---|
| 1 | 换行偏好层 | 全局偏好 + 持久化 + 跨实例同步 |
| 2 | `CodeViewer` 换行开关 | 一处覆盖 24 个扩展名 + markdown/svg 源码模式 |
| 3 | **非换行模式横向滚动条** | 注入 shadow root，只在 `data-overflow="scroll"` 时生效 |
| 4 | 超限降级块的滚动条 | `SourceCodeView.tsx:91` 跟随偏好后需补 `overflow-x: auto` |
| 5 | 可见性规则 | 照抄 ZCode `canToggleCodeWrap` |
| 6 | 聊天代码围栏换行 | `KimiCodeFence` / `kimi-diff-pre`（Phase 3，可裁剪） |
| 7 | fixtures 补长行 | **不做这一步就验不出任何差异** |

### Out（明确不做）

| 项 | 原因 |
|---|---|
| `.csv` 表格换行 | 表格的换行是单元格折行，与代码行 `overflow` 语义不同（见 `plans/028` §2.4） |
| `.html` / `.htm` 源码换行 | 两边都渲染页面，无源码换行概念（见 `plans/028` §2.5） |
| 终端输出换行 | `terminal-stream.tsx:103` 保持永远换行，语义正确 |
| 多 tab 侧边栏 | 见 `plans/026` §不建议跟的 |
| 设置页 | 本项目无设置页，偏好只做「面板内切换 + 持久化」 |

---

## 4. 任务分解

### T1 — 换行偏好层（新增）

**产出**

| 文件 | 内容 |
|---|---|
| `ui/src/lib/codePreviewWrap.ts` | `readCodePreviewWrap()` / `setCodePreviewWrap(next)` / `subscribeCodePreviewWrap(fn)` |
| `ui/src/hooks/useCodePreviewWrap.ts` | `const [wrap, setWrap] = useCodePreviewWrap()` |

**要点**

- 存储键 `reactor:code-preview-wrap`，读失败（隐私模式 / 配额）静默回退默认值
- `useSyncExternalStore` 实现，**跨所有 `CodeViewer` 实例同步**（不是各持一份 state）
- 与 ZCode 的差异：ZCode 是「全局持久化 + `PreviewPane` 局部覆盖」两层
  （`PreviewPane.tsx:553 / 631`）；本项目不做设置页，简化为**一层全局偏好**

**验收**：文件 A 里开启 → 切到文件 B 仍是开启；刷新页面后保持

---

### T2 — `CodeViewer` 换行开关（一处覆盖 24 个扩展名）

**改动**

| 文件 | 改动 |
|---|---|
| `codeViewer/CodeViewer.tsx` | `wrapLongLines` 未显式传入时读偏好；新增 `hideWrapToggle` prop |
| `codeViewer/CodeWrapToggle.tsx` | **新增**：图标按钮（`WrapText`），`aria-pressed`，视觉对齐 `PreviewModeToggle` |
| `SourceCodeView.tsx` | 新增 `wrapLongLines?: boolean` prop 并透传 |
| `MarkdownFileRenderer.tsx` / `SvgFileRenderer.tsx` | 预览模式传 `hideWrapToggle` |

**为什么放浮动按钮而不是顶栏**

`ActionPanel`（动态产物）**完全没有顶栏**（纯内容分派器，`ActionPanel.tsx:141-344`），
`FileRenderer` 也没有自己的壳 —— 浮动按钮是唯一「一处覆盖全部」的位置。
位置：`absolute right-3 top-3 z-10`。

**覆盖范围**（见 `plans/028` §2.1）
`FileRenderer.tsx:131-205 / 225-255` 是文本预览的唯一漏斗：
`forceSource / code / text / diff / unknown → SourceCodeView → CodeViewer`，
markdown/svg 源码模式也走 `SourceCodeView` → **改一处，24 个扩展名全生效**。

**验收**：`.ts` `.py` `.json` `.log` `.txt` `.xml` `.yaml` `.diff` 等逐个开合，长行折行且行号不错位

---

### T3 — 非换行模式横向滚动条（本次核心新增）

**改动**：只改 `codeViewer/utils.ts` 的 `CODE_VIEWER_UNSAFE_CSS`

**要点**

1. **只在非换行模式生效** —— 库在 `<pre>` 上设了 `data-overflow="scroll" | "wrap"`
   （`setWrapperNodeProps.js:27`），用祖先选择器限定：

   ```css
   [data-overflow="scroll"] [data-code]::-webkit-scrollbar{ … }
   ```

   换行模式下保持库的透明 thumb → 不会出现「空的滚动条槽」

2. **颜色对齐全局样式**，让横向与纵向滚动条观感一致：

   ```css
   [data-overflow="scroll"] [data-code]::-webkit-scrollbar{ height: 8px; }
   [data-overflow="scroll"] [data-code]::-webkit-scrollbar-track{ background: transparent; }
   [data-overflow="scroll"] [data-code]::-webkit-scrollbar-thumb{
     background-color: rgba(134, 134, 139, 0.3);
     background-clip: padding-box;
     border: 2px solid transparent;
     border-radius: 100px;
   }
   [data-overflow="scroll"] [data-code]::-webkit-scrollbar-thumb:hover{
     background-color: rgba(134, 134, 139, 0.5);
   }
   ```

   颜色用**带透明度的灰**，深浅主题通用，不需要按主题分支

3. **必须同时给 Firefox / 新版 Chromium 一条 `scrollbar-color`**
   （库设了 `scrollbar-width: thin; scrollbar-color: var(--diffs-bg-context) transparent`）：

   ```css
   [data-overflow="scroll"] [data-code]{
     scrollbar-width: thin;
     scrollbar-color: rgba(134, 134, 139, 0.45) transparent;
   }
   ```

   > ⚠️ **实施时需实测**：Chrome 121+ 支持 `scrollbar-width` / `scrollbar-color`，
   > 当它们被设为非 `auto` 时会与 `::-webkit-scrollbar` 互相抑制。
   > 两条都写上，无论哪条生效都能看见滚动条；若实测发现 `::-webkit-scrollbar`
   > 被抑制，把 `scrollbar-width` 改回 `auto`。

4. **不要动垂直方向** —— 库把 `[data-code]::-webkit-scrollbar{ width: 0 }` 是有意的
   （垂直由我们外层 `CodeViewer.tsx:340` 的 `overflow-auto` 负责），只设 `height`

**验收**：`.json` / `.sql` 等长行文件在非换行模式下能看到可拖拽的横向滚动条；开启换行后滚动条消失

---

### T4 — 超限降级块的滚动条

`SourceCodeView.tsx:81-96` 的降级 `<pre>` 目前硬编码 `whitespace-pre-wrap break-words`
（**永远换行**，与主路径相反）。T2 让它跟随偏好后，非换行模式需要横向滚动。

**改动**：外层 `overflow-auto` 保留；`<pre>` 的 class 改为按偏好二选一
（换行 → `whitespace-pre-wrap break-words`；不换行 → `whitespace-pre` + 外层 `overflow-x: auto`）。
**普通 DOM，全局滚动条样式直接生效**，无需注入。

**验收**：>256KB 的文件在两种模式下滚动行为都正确

---

### T5 — 可见性规则（照抄 ZCode `canToggleCodeWrap`）

ZCode 的判定在 `PreviewPane.tsx:415-418`：

```ts
const canToggleCodeWrap =
  isPlainCodeSource(source) ||
  (canToggleMarkdownView && viewModes.markdownViewMode === "code") ||
  (canToggleSvgView && viewModes.svgViewMode === "code");
```

| 场景 | 开关 | 滚动条 |
|---|---|---|
| 代码 / text / diff / unknown 文件 | 显示 | 非换行时显示 |
| markdown / svg **源码模式** | 显示 | 非换行时显示 |
| markdown / svg **预览模式** | 隐藏 | 不适用 |
| mermaid 图模式 | 隐藏 | 不适用 |
| 图片 / 媒体 / pdf / office / pptx / 3D | 不适用（无 `CodeViewer`） | 不适用 |

**验收**：markdown 预览模式下按钮不出现，切源码模式出现

---

### T6 — 聊天代码围栏换行（可裁剪）

| 文件 | 改动 |
|---|---|
| `global.css:1024-1045` | `.kimi-code-fence-body` / `-fallback` 增加 `[data-wrap="true"]` 变体 |
| `global.css:1050-1062` | `.kimi-diff-pre` 同上（去掉 `width: max-content`） |
| `KimiCodeFence.tsx` | `.kimi-code-fence-bar` 复制按钮左侧加换行按钮 |

> **注意**：`.kimi-code-fence-body` 与 `.kimi-diff-pre` 已有 `overflow-x: auto`
> （`global.css:1028 / 1053`）且是**普通 DOM**，全局滚动条样式已生效 →
> **这两处的横向滚动条应该本来就是可见的**，实施时先核对，不要重复加。

**验收**：聊天里的代码围栏可切换换行；非换行时横向滚动条可见

---

### T7 — fixtures 补长行（**前置必做**）

**现状**：30 个 fixture **最长行只有 68 字符**（`preview-test.jsx`），其余 17–57。
在当前面板宽度下**根本不会触发横向溢出** → 换行开关切了看不出差别，滚动条也无从验证。

**改动**：给每个 fixture 追加一段超长行（≥200 字符），覆盖：

| 类型 | 长行形态 |
|---|---|
| `.java` `.ts` `.go` | 长函数签名（多参数 + 泛型） |
| `.json` | 单行长数组 |
| `.sql` | 单行 WHERE + 多 JOIN |
| `.css` | 单行 `box-shadow` 多值 |
| `.yaml` | 单行长数组 |
| `.xml` `.html` | 长属性串 |
| `.diff` | 长增删行 |
| `.txt` `.log` | 长 URL / 长堆栈行 |
| `.md` | 长行正文 + 长代码块 |

**验收**：每个 fixture 至少一行能触发横向溢出（可用 `awk` 复核 `maxlen >= 200`）

---

## 5. 验收标准（可执行清单）

| # | 步骤 | 期望 |
|---|---|---|
| A1 | 打开 `preview-test.json`（非换行） | **能看见横向滚动条**，可拖拽 |
| A2 | 点「自动换行」 | 长行折行，横向滚动条消失 |
| A3 | 再点一次 | 恢复横向滚动 |
| A4 | 切到 `preview-test.sql` | 偏好保持（同 A1 状态） |
| A5 | 刷新页面 | 偏好保持 |
| A6 | 切到动态产物面板里的代码 | 偏好同步 |
| A7 | 打开 `.md` 预览模式 | 换行按钮**不出现** |
| A8 | `.md` 切源码模式 | 换行按钮出现，功能正常 |
| A9 | 折行行拖选 / 点 gutter `+` | 评论草稿正常弹出，行号正确 |
| A10 | 行号 gutter 在折行行 | 只占一行，不与折行内容重叠 |

---

## 6. 验证方案

| 层 | 方式 |
|---|---|
| 单测 | `lib/codePreviewWrap.test.ts`：默认值 / 读写 / 订阅通知 / 存储异常兜底 |
| 单测 | `KimiCodeFence.test.tsx` 补 `data-wrap` 断言（若做 T6） |
| 类型 | `tsc -b`（基线：`GeneralInput`、`WorkspaceMRag utils` 两处既有失败，非回归） |
| 构建 | `vite build`（保留 `worker.format: "es"` 与 `worker.rollupOptions.treeshake: false`） |
| 渲染 | fixtures 逐个开合（T7 补长行后才有意义） |
| **CDP 实测** | 按 024 标准：**必须验 dev server + 静态产物两边**（见记忆：dev 与 build 的资源解析路径不同） |

---

## 7. 风险

| # | 风险 | 应对 |
|---|---|---|
| R1 | `scrollbar-width: thin` 与 `::-webkit-scrollbar` 在 Chrome 121+ 的优先级冲突 | 两条都写；实测后若被抑制则把 `scrollbar-width` 改回 `auto` |
| R2 | 折行行的 gutter `+` / 行 hover 高亮定位是否按「行」而非「视觉行」 | CDP 实测；若错位，回退为只开换行不开评论（或按 `data-line` 修正） |
| R3 | 折行行的行内评论卡片位置 | 同上，实测 |
| R4 | `data-overflow` 是库的内部 DOM 契约（同 `data-line` 一类） | 已在 `utils.ts:20-23` 有先例注释；升级库版本时复核 `setWrapperNodeProps.js` |
| R5 | 换行后 `scrollbar-gutter: stable` 仍占位（空槽） | 换行模式用 `data-overflow="wrap"` 限定不注入样式即可；如需回收空间是可选 polish |
| R6 | 全局偏好与 ZCode「局部覆盖」语义不同 | 有意为之，见 T1；行为更可预期 |

---

## 8. 待决策（阻塞开工）

| # | 问题 | 建议 |
|---|---|---|
| D1 | **默认值：换行还是不换行？** | ZCode 是 `false`；但你原话是「我当前的文件预览没有自动换行」→ 倾向**默认换行** |
| D2 | `.mermaid` / `.mmd` 怎么处理？ | **保留图渲染 + 补「图形/源码」切换**（`plans/028` §2.3 选项 A） |
| D3 | T6（聊天代码围栏）本次做不做？ | 建议做，否则聊天与预览行为不一致 |
| D4 | 偏好要不要持久化？ | 建议要（ZCode 全局设置即持久化） |
