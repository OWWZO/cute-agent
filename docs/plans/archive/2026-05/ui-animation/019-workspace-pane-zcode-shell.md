# 019 — 工作区面板外壳按 ZCode 复刻

> 承接 017（token 地基）/ 018（气泡 + frames + composer + header + resizer）。
> 本轮范围：**拖拽条右侧的工作区面板**，把它的「外壳三件套」按 ZCode 源码改造。

## 背景

用户给出 ZCode 自身运行时的截图（ZCode 的 PPTX 预览面板：顶栏面包屑 + 左侧幻灯片缩略图轨 + 底部翻页/缩放条），
要求把 Reactor-agent 工作区面板的对应部位按 ZCode 源码改造。

**关键前提**：本项目 `ActionPanel` 只有 HTML / Word / Markdown / Table / PDF 渲染器，**没有 PPTX**，
因此截图里的「缩略图轨 + 缩放」没有天然落点，也不移植 ZCode 的 `pptx-preview-viewer.tsx`（956 行 + 渲染引擎 + 文件监听）。
经用户确认，范围锁定为 **外壳三件套**，且**保留现有 tab 制、只换视觉**。

## ZCode 真实规格（逐条来源）

### 1. 面板壳 — `packages/ui/src/PreviewPane.tsx:1524-1529`

```jsx
<aside className="flex h-full flex-col overflow-hidden bg-background">
```

### 2. 顶栏 — `PreviewPane.tsx:1529-1566`

```jsx
<div className={cn("flex h-10 items-center gap-8 bg-surface/30", showDocumentHeaderDivider && "border-b border-border")}>
  {/* 面包屑：min-w-0 flex-1 overflow-x-auto + 边缘 mask */}
  <div className="flex min-w-max items-center px-3 gap-0.5 text-ui-base text-foreground-subtle">
    <span>{rootLabel}</span>
    <ChevronRightIcon className="size-3.5 shrink-0 text-foreground-subtlest" />
    {/* …父级段… */}
    <span className="inline-flex min-w-0 items-center gap-1 text-foreground">
      <FileDisplayIcon size={14} className="shrink-0" />
      <span className="truncate">{fileLabel}</span>
    </span>
  </div>
  {/* 右侧操作区 */}
  <div className="flex shrink-0 pr-1.5 items-center gap-2">
    <Button size="icon-md" variant="ghost" className="shrink-0 text-foreground-subtle hover:text-foreground">
      <Ellipsis className="size-3.5" />
    </Button>
    <Button size="icon-md" variant="ghost" className="shrink-0 text-foreground-subtle hover:text-foreground">
      <ExternalLinkIcon className="size-3.5" />
    </Button>
  </div>
</div>
```

要点：`h-10`、`bg-surface/30`、`border-b border-border`、面包屑 `text-ui-base`、末段 `text-foreground`、
分隔 `ChevronRight size-3.5 text-foreground-subtlest`、右侧一律 **ghost 图标按钮**（`size-3.5` 图标、无底色）。

### 3. 内容区 — `PreviewPane.tsx:1729`

```jsx
<div className="min-h-0 flex-1">{content}</div>
```

不套内缩卡片、不加 margin。

### 4. 底部工具条 — `packages/ui/src/components/ui/pptx-preview-viewer.tsx:843-935`

```jsx
<div className="flex min-h-10 shrink-0 flex-wrap items-center justify-center gap-1 border-t border-border bg-surface/30 px-2 py-1.5 text-ui-base">
  <Button size="icon-md" variant="ghost"><ChevronLeftIcon /></Button>
  <Input className="w-12 text-center tabular-nums md:text-ui-base" />
  <span className="min-w-10 text-center tabular-nums text-foreground-subtle">/ {pageCount}</span>
  <Button size="icon-md" variant="ghost"><ChevronRightIcon /></Button>
  <div className="mx-1 h-5 w-px bg-border" aria-hidden="true" />
  <Button size="icon-md" variant="ghost"><ZoomOutIcon /></Button>
  <span className="w-12 text-center tabular-nums text-foreground-subtle">{zoom}%</span>
  <Button size="icon-md" variant="ghost"><ZoomInIcon /></Button>
</div>
```

要点：`min-h-10`、`border-t border-border`、`bg-surface/30`、内容 `justify-center`、
翻页 = ghost 图标按钮 + `tabular-nums` 数字，分组用 `h-5 w-px bg-border`。

### 5. 文件栏行 — `packages/ui/src/workspace-file-tree/WorkspaceFileTreeRowView.tsx:218-224`

```jsx
"group/file-tree-row relative flex h-7 w-full min-w-0 items-center gap-1.5 rounded-lg border pr-2 py-1 text-left text-ui-base text-foreground outline-none transition-[background-color,border-color,box-shadow]"
selected ? "border-input-border-focused bg-transparent hover:bg-surface-hover"
         : "border-transparent hover:bg-surface-hover"
"focus-visible:border-border-hover"
```

要点：`h-7` 单行、`rounded-lg`、`border` 常驻（未选中 `border-transparent`）、
**选中态只换描边色**（`border-input-border-focused`）、hover 才 `bg-surface-hover`。
图标槽 `size-4 text-foreground-subtle`，chevron `size-3 text-foreground-subtlest`。

## 本项目改造前 → 改造后

| 部位 | 文件 | 改造前 | 改造后 |
|---|---|---|---|
| 面板根 | `ActionView.tsx` | `bg-[var(--color-bg)]` | `bg-background` |
| **顶栏** | `ActionView.tsx` `reactor-workspace-toolbar` | `flex flex-col gap-1 border-b border-[var(--color-line)] bg-[var(--chat-nav)] px-3 pt-2.5 pb-1.5`（**两行**） | `flex h-10 shrink-0 items-center border-b border-border bg-surface/30 px-3`（**单行**，ZCode 头部） |
| tab pill | 同上 | `h-8 rounded-[6px] px-2.5`；active `bg-[var(--color-surface-raised)] + shadow-[var(--shadow-xs)]`；idle `text-[var(--color-text-muted)]` | `h-7 rounded-lg px-2`；active `bg-selected text-foreground`；idle `text-foreground-subtle hover:bg-surface-hover hover:text-foreground` |
| 文件 pill 角标 | 同上 | `h-[18px] w-[18px] rounded-md` | `size-4 rounded-sm` |
| 图标按钮基类 | 同上 `iconBtnClass` | `rounded-full text-[var(--color-text-muted)] hover:bg-[var(--color-hover)]` | `rounded-lg text-foreground-subtle hover:bg-surface-hover hover:text-foreground` |
| 文件元信息条 | 同上 | `border-b border-[var(--color-line)] px-3 py-2.5` | `min-h-10 border-b border-border bg-background px-3 py-1.5` |
| 预览/源码切换 | 同上 | `rounded-full bg-[var(--color-surface-sunken)] p-0.5`，按钮 `h-7 rounded-full` | `rounded-lg border border-border bg-surface-hover p-0.5`，按钮 `h-6 rounded-md`，active `bg-card text-foreground` |
| 内容区 | 同上 | `mx-2 mb-2 … bg-[var(--color-surface-raised)]`（内缩卡片） | `flex min-h-0 flex-1 flex-col overflow-hidden bg-background`（铺满，ZCode） |
| **文件栏行** | `WorkspaceFileTree.tsx` | `rounded-[14px] px-3 py-2.5` + `bg-black/[0.035]` + `h-9 w-9` 图标底板 + **两行**文字 | `h-7 rounded-lg border border-transparent pr-2 py-1 text-ui-base` + `size-4` 图标槽 + 单行 + 尾部 `tabular-nums` 尺寸 |
| 文件栏选中态 | 同上 | `bg-black/[0.08]` | `border-input-border-focused`（只换描边） |
| 文件类型色 | 同上 | `text-emerald-500` / `text-blue-500` / `text-red-500` / `text-gray-500`（Tailwind 调色板） | `text-success` / `text-brand` / `text-destructive` / `text-foreground-subtle`（语义 token） |
| **底部工具条** | `FilePreview.tsx` | `flex items-center justify-between px-4 py-2`，文字按钮「上一个/下一个」 | `flex min-h-10 justify-center gap-1 border-t border-border bg-surface/30 px-2 py-1.5 text-ui-base`，ghost 图标按钮 + `w-12` 居中数字 + `/ N` |
| Frame 头部 | `ActionViewFrame.tsx` | `border-b border-card-border/80 px-3 py-2` + `rounded-full` 返回键 | `h-10 border-b border-border bg-surface/30 px-2` + `rounded-lg` 返回键 |

## 与 ZCode 的有意偏离（3 处，均为信息保全）

1. **顶栏保留 tab 制**（用户明确选择）：ZCode 是面包屑，本项目保留「动态 + 文件 pill」，
   只把视觉换成 ZCode 头部语言。硬改面包屑会丢掉「动态」入口。
2. **底部保留时间戳**：ZCode 的底部条没有时间信息。本项目保留，放在左端
   `text-ui-xs text-foreground-subtlest`，并用 `mr-auto` + 尾部 `ml-auto` 空 span 让翻页组**保持居中**。
3. **翻页数字为只读**：ZCode 是 `Input`（可输入页码跳转）。本轮按「只换视觉」处理，
   渲染为居中 `tabular-nums` 数字，不做成假输入框（避免 affordance 说谎）。如需可跳转，是独立小改动。

另：文件栏行保留了**尾部文件大小**（ZCode 行内不显示），这是信息保全；同时把大小写进 `title` 兜底。

## 验证

- `tsc -b` → **exit 0**；`vite build` → **成功**
- `vitest run` → **537 passed / 2 failed**，与 017/018 基线完全一致，**无新增回归**
  （两个失败仍是 `GeneralInput` 深度思考断言与 `WorkspaceMRag/utils`，均经 `git stash` 实测为既有失败）
- 产物 CSS 逐条核对，全部生成：
  `bg-surface/30`（`var(--zc-surface)` + `color-mix` fallback）、`bg-selected`（`var(--zc-selected)`）、
  `border-input-border-focused`（`var(--zc-input-border-focused)`）、`bg-surface-hover`、`bg-card`、
  `text-brand`（`var(--zc-brand)`）、`text-success`（`var(--zc-success)`）、`text-destructive`、`text-foreground-subtlest`
- 无头 Chrome 渲染校验：用编译产物 CSS 搭最小 harness，渲染完整面板（顶栏 + 元信息条 + 文件栏 + 底部条）
  及文件栏/底部条 1.9× 放大图，四段外壳均符合 ZCode 规格

### 踩坑记录

- `{cond && ( {/* 注释 */} <div/> )}` 是**非法 JSX**（`&&` 右侧不能有注释兄弟节点），
  tsc 报 `TS1005 ')' expected` / `TS1382 Unexpected token`。注释要提到 `&&` 外面。
- `text-destructive` 在本项目解析成**旧的** `var(--destructive)`（Kimi 存量），不是 `--zc-destructive`——
  因为 `--color-destructive` 早已注册。语义上仍然正确（都是 destructive），无需修。

## 未做 / 后续

- **PPTX 预览**：不移植（工程量属另一个量级）。
- **底部翻页可输入**：可选增强。
- **左侧缩略图轨 / 缩放控件**：本项目无对应内容类型，跳过。
