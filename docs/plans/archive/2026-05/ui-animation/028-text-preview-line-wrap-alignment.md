# 028 — 文本类文件预览对齐 ZCode 的「自动换行」

> 参照实现：`D:\zcode\zcode\ZCode-main\packages\ui\src`
> 前置：`plans/027`（换行能力总盘点）、`plans/025`（CodeViewer 移植，已落地）
> 验证素材：`reactor-tool/skilloutput/session-1791622237179-7097/file-preview-test-fixtures/`

---

## 一、ZCode 的规则只有一条（排除法，不是白名单）

`PreviewPane.tsx:372-398` 的 `isPlainCodeSource()`：

```ts
function isPlainCodeSource(source) {
  if (source.type === "text") return !isMarkdownSource(source) && !isSvgSource(source);
  if (source.type === "file") {
    return (
      !isMarkdownFilePath(source.path) &&
      !isSvgFilePath(source.path) &&
      !getFileImageMediaType(source.path) &&
      // PDF、Office 和 PPTX 走专用只读预览，没有源码视图，也不该出现自动换行开关。
      !isPdfPreviewPath(source.path) &&
      !getOfficeFilePreviewKind(source.path) &&
      !isPptxPreviewPath(source.path)
    );
  }
  if (source.type === "media") return false;
  if (source.type === "code-review") return true;
  return false;
}
```

**关键结论：ZCode 判「是不是纯代码源」不靠扩展名白名单，而是靠「有没有专用渲染器」。**

- 只要**没有**专用渲染器（图片 / 媒体 / PDF / Office / PPTX 才有），就当**代码文本**渲染
- 只要是代码文本，`previewPaneContent.tsx:429-458` 的兜底分支就渲染 `<CodeContent>`，
  并把 `wrapLongLines` 透传给 `code-viewer.tsx:684` 的 `overflow: "wrap" | "scroll"`
- 唯一例外：markdown / svg 处于**预览模式**时（`previewPaneContent.tsx:411 / 428` 两个提前 return）
  不出现换行开关；切到**源码模式**又回到 `CodeContent`，开关回来

→ **所以 `.csv`、`.json`、`.html`、`.txt`、`.log`、`.yaml` 在 ZCode 里全都是有换行开关的代码文本。**
（ZCode 的 `lib/officeFilePreview.ts:9-11` 只认 `.xlsx/.xlsm/.xls/.docx/.doc`，
**没有 csv**；HTML 的渲染走另一个 `browser` tab，与 file 预览无关。）

---

## 二、你列的 30 个扩展名逐项对照

| 扩展名 | 本仓库 kind | 本仓库渲染器 | ZCode 走哪 | 换行结论 |
|---|---|---|---|---|
| `.bash` `.sh` | code | `SourceCodeView`→`CodeViewer` | file → `CodeContent` | **直接对齐** |
| `.c` `.cpp` `.h` | code | 同上 | file → `CodeContent` | **直接对齐** |
| `.css` | code | 同上 | file → `CodeContent` | **直接对齐** |
| `.go` `.java` `.js` `.jsx` | code | 同上 | file → `CodeContent` | **直接对齐** |
| `.json` `.toml` `.yaml` `.yml` | code | 同上 | file → `CodeContent` | **直接对齐** |
| `.py` `.rb` `.rs` `.sql` | code | 同上 | file → `CodeContent` | **直接对齐** |
| `.ts` `.tsx` | code | 同上 | file → `CodeContent` | **直接对齐** |
| `.log` `.txt` | text | `FileRenderer`→`SourceCodeView` | text → `CodeContent` | **直接对齐** |
| `.xml` | code | `SourceCodeView` | file → `CodeContent` | **直接对齐** |
| `.diff` | diff | `FileRenderer`→`SourceCodeView` | `patch` → `PatchFallbackContent` | **对齐**（见 §2.2） |
| `.md` `.markdown` | markdown | `MarkdownFileRenderer`（双模式） | text+markdown，**预览无开关 / 源码有** | **按模式区分** |
| `.svg` | svg | `SvgFileRenderer`（双模式） | text+svg，**预览无开关 / 源码有** | **按模式区分** |
| `.mermaid` `.mmd` | code | `SourceCodeView`→**`MermaidBlock`（图）** | file → `CodeContent`（代码文本） | **⚠️ 特例，见 §2.3** |
| `.csv` | **csv** | **`TableRenderer`（表格）** | file → `CodeContent`（纯文本） | **⚠️ 架构差异，见 §2.4** |
| `.htm` `.html` | **html** | **`HTMLRenderer`（iframe）** | `browser` tab（渲染页面） | **⚠️ 两边都不换行，见 §2.5** |

### 2.1 主结论：24 个扩展名「一处改动全覆盖」

`FileRenderer.tsx:131-205 / 225-255` 是本仓库文本预览的**唯一漏斗**：

```
forceSource / code / text / diff / unknown  →  SourceCodeView  →  CodeViewer
```

而 `MarkdownFileRenderer` / `SvgFileRenderer` 的**源码模式**也走 `SourceCodeView`
（`MarkdownFileRenderer.tsx` / `SvgFileRenderer.tsx` 里的 `<SourceCodeView>` 分支）。

→ **只要在 `CodeViewer` 里把换行开关接上，A 组 24 个扩展名 + B 组的源码模式全部自动覆盖。**
这正是 025 建立「代码渲染只有 `CodeViewer` 一个入口」的架构红利，不需要逐个渲染器改。

### 2.2 `.diff`

本仓库：`kind === "diff"` → `FileRenderer` → `SourceCodeView`（语言 `diff`）。
ZCode：`source.type === "patch"` → `isPlainCodeSource` 返回 **false**（`patch` 不在白名单）→ 走
`PatchFallbackContent` / `DiffViewer`，**没有换行开关**，只跟随全局 `codePreviewSettings.wrapLongLines`
（`lightweight-diff-preview.tsx:131 / 172`）。

→ **我们的做法反而更宽松**（`.diff` 走 CodeViewer，能拿到开关）。**建议保持**，不为对齐而退化。

### 2.3 ⚠️ `.mermaid` / `.mmd`：这是我们的增强，ZCode 没有

`SourceCodeView.tsx:98-111` 有特判：

```ts
if (language === "mermaid") {
  return <MermaidBlock ...>{code}</MermaidBlock>;   // 渲染成图
}
```

ZCode **没有**这个特判 → `.mermaid` 在 ZCode 里当普通代码文本高亮 + 有换行开关。

→ **需要你决策**（§4 问题 1）。三个选项：
- **A（推荐）**：保持图渲染，但补一个「图形 / 源码」切换（复用现成的 `PreviewModeToggle`），
  源码模式下自然拿到换行开关。这样既保留增强，又对齐 ZCode 的「源码可换行」。
- **B**：只在 `SourceCodeView` 的 mermaid 分支下加一个「查看源码」折叠，不做完整双模式。
- **C**：完全对齐 ZCode —— 去掉 mermaid 特判，当代码文本渲染。**不推荐**（会丢掉图预览能力）。

### 2.4 ⚠️ `.csv`：架构差异，不是换行差异

- 本仓库：`FilePreviewSwitch.tsx:180-189` → `TableRenderer`（`@extend-ai/react-xlsx` WASM 表格）
- ZCode：`.csv` **不在** `officeFilePreview.ts` 的扩展名表里 → 落 `file` 类型 → `CodeContent` **纯文本**

→ 表格里的「自动换行」是**单元格内折行**，和代码行的 `overflow: wrap` 是两回事。
**建议保持表格渲染不动**，`TableRenderer` 的换行能力单独评估（§4 问题 2）。

### 2.5 ⚠️ `.htm` / `.html`：两边都不该有「换行」

- 本仓库：`HTMLRenderer` → `<iframe src>` 渲染页面
- ZCode：`assistantFileReferences.ts:58` 把 `.html/.htm` 归到浏览器入口 → `browser` tab 渲染页面

→ **两边都是「渲染页面」，都没有「源码换行」概念**。除非你要的是「HTML 源码视图」
（本仓库有 `forceSource` 机制可以拿到，但那走的是 `FileRenderer` → `SourceCodeView`，
`forceSource` 时**已经**会走 CodeViewer）。
**建议：`.html` 不纳入本次范围**（§4 问题 3）。

---

## 三、真正的缺口（回到 027 的结论）

| 位置 | 现状 | 问题 |
|---|---|---|
| `codeViewer/CodeViewer.tsx:282` | `overflow: resolvedWrapLongLines ? "wrap" : "scroll"` | **能力已通**，但 `wrapLongLines` 永远 `false` |
| `lib/codePreviewSettings.ts` | 有 `wrapLongLines: false` | 没有 UI 能改，没有持久化 |
| `SourceCodeView.tsx` | 不传 `wrapLongLines` | 落到默认 false |
| `SourceCodeView.tsx:91` | 超限降级 `<pre>` 硬编码 `whitespace-pre-wrap` | **永远换行**，与主路径相反 |
| `MarkdownFileRenderer` / `SvgFileRenderer` 顶栏 | 只有 预览/源码 + 下载 | 缺换行按钮 |
| `ActionPanel` | **完全没有顶栏** | 无处挂按钮（而它是最常见的代码产物出口） |
| `global.css:1041` `.kimi-code-fence-body > code` | 硬编码 `white-space: pre` | 聊天围栏**永远不换行** |
| `global.css:1058` `.kimi-diff-pre code` | 硬编码 `width: max-content` | 聊天 diff **永远不换行** |

→ **「同一个应用里有的永远折、有的永远不折，且一处都不可切换」**，这就是你看到的「没有自动换行」。

---

## 四、方案

### Phase 0 — 偏好层（新增）

新建 `lib/codePreviewWrap.ts`：

```ts
const STORAGE_KEY = "reactor:code-preview-wrap";
export function readCodePreviewWrap(): boolean;
export function setCodePreviewWrap(next: boolean): void;
export function subscribeCodePreviewWrap(fn: () => void): () => void;
```

新建 `hooks/useCodePreviewWrap.ts` → `const [wrap, setWrap] = useCodePreviewWrap();`
（`useSyncExternalStore`，跨所有 `CodeViewer` 实例同步，避免各渲染面各持一份 state 漂移）

### Phase 1 — `CodeViewer` 开关（一处覆盖 24 个扩展名）

- `SourceCodeView` 新增 `wrapLongLines?: boolean` prop，透传给 `CodeViewer`
- `CodeViewer` 内部右上角渲染 `CodeWrapToggle`（`absolute right-3 top-3 z-10`，`WrapText` 图标，`aria-pressed`）
  - **理由**：`ActionPanel` 没有顶栏、`FileRenderer` 没有自己的壳，浮动按钮是唯一「一处覆盖全部」的位置
- 新增 `components/ActionPanel/CodeWrapToggle.tsx`，视觉对齐 `PreviewModeToggle`
- `hideWrapToggle` prop 供预览模式关掉

### Phase 2 — 可见性规则（照抄 ZCode `canToggleCodeWrap`）

| 场景 | 换行开关 |
|---|---|
| 代码 / text / diff / unknown 文件 | ✅ 显示 |
| markdown / svg 的**源码模式** | ✅ 显示 |
| markdown / svg 的**预览模式** | ❌ 隐藏 |
| mermaid 图模式 | ❌ 隐藏（§2.3 选项 A 下，源码模式显示） |
| 图片 / 媒体 / pdf / office / pptx / 3D | 不适用（没有 `CodeViewer`） |

### Phase 3 — 三处硬编码收口

| 文件 | 改动 |
|---|---|
| `SourceCodeView.tsx:91` | 超限降级 `<pre>` 的 `whitespace-pre-wrap` 改为跟随偏好 |
| `global.css:1024-1045` | `.kimi-code-fence-body` / `-fallback` 增加 `[data-wrap="true"]` 变体：`white-space: pre-wrap; overflow-wrap: anywhere; overflow-x: hidden` |
| `global.css:1050-1062` | `.kimi-diff-pre` 同上（`[data-wrap="true"] code` 去掉 `width: max-content`） |
| `KimiCodeFence.tsx` | `.kimi-code-fence-bar` 的复制按钮左侧加换行按钮（`DiffCodeFence` 同） |

### Phase 4 — fixtures 补长行（**没有这一步就验不出换行**）

现状：fixtures 30 个文件**最长行只有 68 字符**（`preview-test.jsx`），
其余都在 17-57 之间 —— **在当前面板宽度下根本不会触发横向滚动**，换行开关切了看不出差别。

计划给每个 fixture 追加一段「超长行」样例（≥200 字符），覆盖：
- 长函数签名（`.java` / `.ts` / `.go`）
- 长 JSON 单行数组（`.json`）
- 长 SQL 单行 WHERE（`.sql`）
- 长 CSS 单行 `box-shadow`（`.css`）
- 长 YAML 单行数组（`.yaml`）
- 长 diff 行（`.diff`）
- 长 URL / base64 行（`.txt` / `.log`）
- 长 XML 属性串（`.xml`）

### Phase 5 — 验证

- 单测：`lib/codePreviewWrap.test.ts`（默认值 / 读写 / 订阅 / localStorage 异常兜底）
- `tsc -b`（基线：`GeneralInput`、`WorkspaceMRag utils` 两处既有失败，非回归）
- `vite build`（保留 `worker.format: "es"` 与 `worker.rollupOptions.treeshake: false`）
- 手测：对 §2 表格里的 A 组 24 个扩展名逐个开合开关，确认长行折行且行号不错位

---

## 五、待你拍板

1. **`.mermaid` / `.mmd` 怎么办？**（§2.3）
   - A（推荐）：保持图渲染 + 补「图形 / 源码」切换
   - B：图模式 + 一个「查看源码」折叠
   - C：去掉特判，完全对齐 ZCode（当代码文本）

2. **`.csv` 要不要动？**（§2.4）
   - 推荐：**不动**（表格 ≠ 代码，换行语义不同）
   - 或者：给 `TableRenderer` 单独评估单元格折行

3. **`.htm` / `.html` 要不要纳入？**（§2.5）
   - 推荐：**不纳入**（两边都是渲染页面，无源码换行概念）
   - 或者：给 `HTMLRenderer` 加「源码视图」入口

4. **默认值：换行还是不换行？**（027 遗留）
   - ZCode 默认 `false`；但你原话是「我当前的文件预览没有自动换行」，听起来希望**默认换行**

5. **范围**：只做文件预览（Phase 0-2）？还是连**聊天消息代码围栏**（Phase 3）一起做？
