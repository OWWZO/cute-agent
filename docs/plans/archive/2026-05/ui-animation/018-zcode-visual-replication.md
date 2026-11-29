# 018 — 对话区 UI 视觉复刻 ZCode（第二轮：从 token 合规 → 长相一致）

## 与 017 的区别

017 做的是**语义层**：hex → token、`text-[Npx]` → `text-ui-*`、越界圆角 → 层级圆角。产物是"合规"，但**长得还不像 ZCode**。

本轮做的是**视觉层**：照 ZCode 真实实现（`D:\zcode\zcode\ZCode-main\packages\ui\src\`）逐件复刻形状、配色、间距、容器关系。

## 已拿到的 ZCode 真实规格（附源码位置）

| 部件 | ZCode 实现 | 源码位置 | 我当前实现 | 差异判定 |
|---|---|---|---|---|
| **用户气泡** | `rounded-xl rounded-tr-xs border border-border bg-surface px-4 py-3 text-ui-base text-foreground` + `@min-[624px]/conversation:max-w-xl` | `v4/ConversationRowView.tsx:1249-1253` | `bg-accent-surface`（浅蓝）+ `bg-border` + `rounded-xl` 带**右下**缺口 + `padding: 8px 14px` | 🔴 **三处错**：配色应为中性灰非蓝；缺口角是**右上**不是右下；padding 应为 `px-4 py-3` |
| **对话 frame** | `rounded-[var(--workspace-panel-radius)] border border-border` | `app-shell/WorkspaceShellLayout.tsx:1674` | 左 panel 仅 `bg-background`，**无 border 无 radius** | 🔴 缺 frame 边框 + 圆角 |
| **侧边工作区 frame** | 同上 `rounded-[...] border border-border` | `WorkspaceShellLayout.tsx:1906` | 已有 `border border-border bg-background`，无 radius | 🟡 补 radius |
| **底部 frame** | `rounded-b-[var(--workspace-panel-radius)] border-b` | `WorkspaceShellLayout.tsx:1684,1916` | 项目无底部 terminal | ➖ 不适用 |
| **Composer shell** | `rounded-2xl bg-surface shadow-xl/5` | `v4/ConversationComposer.tsx:2232` | `reactor-input-flat` + **全透明**（`bg-transparent shadow-none`） | 🔴 缺 surface 底色与 `shadow-xl/5` |
| **Composer 内附件** | `rounded-lg border border-border bg-surface p-1.5`，媒体态 `size-12 rounded-lg bg-surface` + `after:border-border` | `ConversationComposer.tsx:1758-1759` | `rounded-xl border-card-border bg-surface` | 🟡 需按"composer 是 rounded-2xl → 内部容器降 rounded-lg"重定层级 |
| **状态栏行** | `h-8 rounded-lg px-2 text-ui-base hover:bg-hover`；分隔 `border-t border-border pt-2` | `v4/ConversationStatusPanel.tsx:328,413` | 部分已对齐 | 🟢 小修 |
| **状态 popover** | `w-80 max-w-[min(20rem,calc(100vw-2rem))] rounded-xl border border-popover-border bg-menu p-3 shadow-md` | `ConversationStatusPanel.tsx:750` | 自定义 | 🟡 对齐尺寸/容器 |
| **Resizer 指示线** | `after:bg-foreground-subtlest/50 after:w-0.5 after:inset-y-[var(--workspace-panel-radius)]` | `WorkspaceShellLayout.tsx:1628` | 已是 `bg-foreground-subtlest/50 w-0.5` | 🟢 已一致 |
| **Header** | **无状态横条**：仅 `sr-only` title + 右上角悬浮 badge `h-7 rounded-md border border-border bg-popover px-2 font-mono text-ui-base text-foreground-subtle shadow-md` | `v4/ConversationHeader.tsx:45-62` | 有可见 header bar（title + 运行状态 + 深度研究 badge） | 🟡 **结构差异，需决策**（见下） |
| **长用户消息** | `max-height:120px` + `[mask-image:linear-gradient(to_bottom,black_0%,black_70%,transparent_100%)]` + 圆形 chevron 按钮 `rounded-full bg-background shadow-sm backdrop-blur-sm` | `v4/ConversationUserInputBody.tsx:108-141` | 无折叠 | 🟡 可增强项 |
| **主按钮（发送态）** | `rounded-lg bg-brand text-ui-base text-foreground-inverse hover:bg-brand/80` | `ConversationComposer.tsx:2092` | `bg-primary text-primary-foreground` | 🟡 ZCode 此处用 brand；可切 |

## 需要你决策的一点：Header

ZCode 的 pane header **不占布局高度**，会话标题是 `sr-only`，只有悬浮徽标。但我的 ChatView header 承载了**运行状态 + 深度研究标记 + 文件入口**，这些是你产品的实际功能。

- **方案 1（推荐）**：保留 header 功能，但**改造成 ZCode 徽标语言** —— 降高度、状态点用语义色、badge 改成 `h-7 rounded-md border border-border bg-popover px-2 text-ui-base text-foreground-subtle`，去掉重分隔线。功能不丢，观感对齐。
- **方案 2**：完全照 ZCode 去掉 header，状态改到 composer 上方悬浮（对应 `ConversationStatusPanel`）。改动大，且移动端无 header 会丢失操作入口。

我默认走**方案 1**。

## 执行计划

### Phase A — 用户气泡复刻（最高视觉辨识度，先做）

`chat-shell.css` 的 `.chat-user-bubble` 改为精确对齐 ZCode：

```css
.chat-user-bubble {
  border-radius: var(--radius-xl);        /* 12px 首层容器 */
  border-top-right-radius: var(--radius-xs); /* 右上小角，ZCode 的 rounded-tr-xs */
  border: 1px solid var(--zc-border);     /* 中性边，不是蓝边 */
  background: var(--zc-surface);          /* 中性面，不是蓝面 */
  padding: 12px 16px;                     /* py-3 px-4 */
  font-size: var(--ui-font-size);
  color: var(--zc-foreground);
  max-width: min(36rem, 100%);            /* max-w-xl，需宿主 ≥624px 才封顶 */
}
```
- 需在 `global.css` 补 `--radius-xs`（ZCode 有此档，本项目暂无）。
- `--chat-user-bubble` / `--chat-user-bubble-border` 两个兼容变量改指向 `--zc-surface` / `--zc-border`。

### Phase B — Workspace frames

给对话 panel 与工作区 panel 加 ZCode frame：
- 新增 `--workspace-panel-radius: 12px`（ZCode 用变量控制，便于 Linux 外壳 16px 场景）。
- 对话 frame：`rounded-[var(--workspace-panel-radius)] border border-border`（`WorkspaceShellLayout.tsx:1674` 同款）。
- 侧边 frame：同上（1906 同款）。
- 容器 padding 已经是 `p-1`/`gap-1`（017 改的 4px），与 ZCode 一致，不动。

### Phase C — Composer shell

`GeneralInput` 的 `PromptInput` shell：
- `bg-transparent shadow-none` → `bg-surface` + `shadow-xl/5`（ZCode 2232）。
- 保留 `rounded-2xl`（DESIGN.md 已批准的 main composer 例外，ZCode 也是 2xl ✓）。
- 内部附件容器按层级从 `rounded-xl` 降到 `rounded-lg`。

### Phase D — Header 与状态徽标

按方案 1 改造 `ChatView/index.tsx` 的 `renderHeaderStatus`：
- badge：`rounded-[6px] bg-surface` → `h-7 rounded-md border border-border bg-popover px-2 text-ui-base text-foreground-subtle`（ZCode `ConversationHeader.tsx:56` 同款）。
- 状态点沿用语义色（running=warning、done=success、error=destructive）。
- 等待类徽标统一走 `--color-interaction-confirmation-*`（DESIGN.md 明确要求"所有 waiting badge 用同一套绿色确认态"）。

### Phase E — 长消息折叠（增强项）

照 `ConversationUserInputBody.tsx` 加：超过 120px 折叠 + 渐变 mask + 圆形 chevron 按钮。对长 prompt 场景明显减噪。

### Phase F — 流程时间线（大功能，独立评估）

ZCode 的 `components/workflow-timeline/` 共 **7165 行**，含自有数据模型（`timeline-model.ts` / `timeline-bands.ts` / `timeline-geometry.ts` / `use-timeline-viewport.ts`）与站点灯、弧线轨道、agent 九色头像。

**不建议整体移植**（数据模型与我的 `CHAT.Task` 不通，成本极高）。推荐**中间路线**：保留我现有的 `AgentStepTimeline` 数据结构与几何，只把**视觉语言**换成 ZCode：
- 站点行 `h-6 gap-2 rounded-md hover:text-foreground`（`WorkflowTimelineStation.tsx:61`）
- 轨道 `h-0 min-w-3 flex-1 rounded-full border-t border-foreground-subtlest`（:171）
- 站点灯 / agent 药丸用语义状态色 + 九色头像盘（DESIGN.md 有明文）

## 验收

- [ ] `tsc -b` exit 0、`vite build` 成功
- [ ] `vitest run` 无新增失败（基线：537 passed / 2 failed，均为既有）
- [ ] 用户气泡：中性灰 + 右上小角 + `px-4 py-3`（截图比对 ZCode 参考）
- [ ] 对话 / 工作区 panel 有 frame 边框与圆角
- [ ] Composer 有 `bg-surface` 底色，不再是全透明
- [ ] Header badge 与 ZCode `ConversationHeader` 同款
- [ ] light / dark / zai-light / zai-dark 四套主题下对比度安全

## 风险

| 风险 | 缓解 |
|---|---|
| 用户气泡从蓝改中性灰，可能削弱"Reactor 蓝"品牌识别 | 品牌色仍保留在 logo / 主按钮 / 状态点；ZCode 本身也是中性气泡。若要蓝，把 `background` 换回 `var(--zc-accent-surface)` 一行即可 |
| 给 frame 加边框会改变整体留白观感 | 配合 4px gap（017 已改），与 ZCode 一致；先只加对话 frame 看效果再推广 |
| Composer 加 `bg-surface` 后与页面底色区分度不足 | ZCode 原样如此（surface 比 background 略深一档）；若不够，检查 `--zc-surface` 与 `--zc-background` 的差值是否够 |
| Phase F 时间线若强移植会失控 | 只做视觉语言层，不动数据模型 |

---

## 执行结果（2026-10-10）

用户确认「Header 默认保留（改外观）+ 用户气泡改中性灰」后，已落地 **Phase A / B / C / D**（E、F 未做）。

### 实际改动

累计 `44 files changed, 680 insertions(+), 354 deletions(-)`（本轮在 017 基础上追加 ~24 行净变更，集中在 4 个文件）

| Phase | 状态 | 落地内容 |
| --- | --- | --- |
| **A 用户气泡** | ✅ | `chat-shell.css`：`background` 由 `--zc-accent-surface`（浅蓝）改为 `--zc-surface`（中性）；`border-radius` 由「右下 4px 缺口」改为 `var(--radius-xl) var(--radius-xs) var(--radius-xl) var(--radius-xl)`（**右上 2px**，对齐 ZCode `rounded-tr-xs`）；`padding` 由 `8px 14px` 改为 `12px 16px`；`max-width` 由 `78%` 改为 `min(36rem, 100%)`（对齐 `max-w-xl`） |
| **B Workspace frames** | ✅ | 新增 `--workspace-panel-radius: 12px`；`ChatView` 左对话 panel 在 `hasWorkspaceLayout` 时加 `rounded-[var(--workspace-panel-radius)] border border-border`（单栏时不留框，与 ZCode `isSidePaneVisible` 条件一致）；工作区 panel 补 radius |
| **C Composer shell** | ✅ | `global.css` `.reactor-input-flat`：`background` 由 `--color-bg`（纯白）改为 `--zc-surface`；`border` 改 `--zc-border`；焦点态边框由品牌蓝 `--color-accent` 改为 `--zc-input-border-focused`。`rounded-2xl` 保留（ZCode 同为 2xl） |
| **D Header 徽标** | ✅ | 内联 badge 由 `rounded-md bg-surface px-2.5 py-1 font-medium text-foreground-subtle` 改为 ZCode 内联 tag 语言 `rounded-xs border border-border px-2 py-1 text-ui-xs leading-none text-foreground-subtlest`；状态灯 `.reactor-status-dot` 由品牌蓝改为语义状态色（idle = `--zc-border-hover`，running = `--zc-warning`，脉冲同步），符合 DESIGN.md「running 用 warning」 |
| **G 工作区分隔条** | ✅ | 见下方专节 |
| E 长消息折叠 | ⬜ 未做 | 待定 |
| F 时间线视觉语言 | ⬜ 未做 | 待定 |

### Phase G — 工作区分隔条（resizer）

用户单独提出：「工作区中间的边界框（拖动/手动调整布局那条）改造成 ZCode 的样子」。

**ZCode 真实实现**（`packages/ui/src/app-shell/WorkspaceShellLayout.tsx:1611-1632`）：

```jsx
<div
  role="separator" tabIndex={0} aria-orientation="vertical"
  onPointerDown/Move/Up/Cancel ...
  className={cn(
    "group/handle relative z-10 flex h-full w-1 shrink-0 touch-none cursor-ew-resize items-center justify-center bg-transparent outline-none [app-region:no-drag] focus:outline-none focus-visible:ring-0",
    "after:pointer-events-none after:absolute after:rounded-full after:bg-foreground-subtlest/50 after:opacity-0 after:transition-opacity after:content-[''] after:inset-y-[var(--workspace-panel-radius)] after:w-0.5",
    "hover:after:opacity-100 data-[separator=hover]:after:opacity-100 data-[separator=active]:after:opacity-100 focus-visible:after:opacity-100 [[data-workspace-sidebar-resizing=true]_&]:after:opacity-100",
    hasDesktopPanelInset && "after:inset-y-[var(--workspace-resize-handle-inset)]",
  )}
/>
```

要点：**4px 透明命中条 + 默认完全不可见的 2px 圆角指示线**，仅 hover / 拖拽 / 焦点时浮现；指示线上下按面板圆角内缩（`--workspace-resize-handle-inset` = 面板圆角 + 4px）。注意它**不是** `components/ui/resizable.tsx`（那是 react-resizable-panels 的封装，用于别处）。

**改造前（本项目的旧实现）**：`w-4` 命中条 + `hover:bg-hover` 底色 + **常显** `bg-border` 细线 + **常显** `h-14 w-1` 中心手柄；拖拽中还把整条染成品牌蓝（`global.css` 里两条 `[data-workspace-resizing=true]` 规则）。方向与 ZCode 相反 —— ZCode 是"平时不存在，交互时才出现"。

**改造后**：

| 项 | 新值 |
|---|---|
| 命中条 | `w-1`（4px）+ `bg-transparent`、`cursor-ew-resize`、`z-10` |
| 指示线 | `::after`：`w-0.5`（2px）、`rounded-full`、`bg-foreground-subtlest/50`、默认 `opacity-0` |
| 内缩 | `after:inset-y-[var(--workspace-panel-radius)]` → `inset-block: 12px` |
| 点亮 | `hover:after:opacity-100`、`focus-visible:after:opacity-100`、`[[data-workspace-resizing=true]_&]:after:opacity-100` |
| 可用性 | 额外加透明伪元素 `before:absolute before:-inset-x-1 before:inset-y-0 before:content-['']`，把命中区从 4px 撑到 **12px**（正好填满容器 `gap-1` 的 4px×2，不覆盖面板边框） |
| 旧 CSS | 删除 `global.css` 中两条把分隔条染品牌蓝的 `[data-workspace-resizing=true] .reactor-workspace-resizer…` 规则 |

**未移植**：ZCode 的 `tabIndex={0}` + `onKeyDown` 键盘调整（属功能增强，非视觉）。

**验证**：`tsc -b` exit 0、`vite build` 成功、`vitest run` 537/2（基线一致）。产物 CSS 实测：

```
.after\:inset-y-\[var\(--workspace-panel-radius\)\]:after{inset-block:var(--workspace-panel-radius)!important}
.before\:-inset-x-1:before{inset-inline:calc(var(--spacing)*-1)!important}
[data-workspace-resizing=true] .\[\[…\]\:after\:opacity-100:after{opacity:1!important}
```

另用无头 Chrome + 编译产物 CSS 搭最小 harness 做了真实渲染校验（默认 / hover 观感 / 拖拽三态 + 3× 放大），三态均符合预期。

### 新增 token

```css
--radius-xs: 2px;                 /* ZCode rounded-xs，用于气泡右上小角 */
--workspace-panel-radius: 12px;   /* frame 圆角，便于后续换挡 */
```
两者均已在 `@theme inline` 注册，产物 CSS 实测 `.rounded-xs{border-radius:var(--radius-xs)}`、`.rounded-[var(--workspace-panel-radius)]{border-radius:var(--workspace-panel-radius)}` 正常生成；`:root` 的 `2px` / `12px` 声明位于 theme 块之后，正确覆盖自引用声明。

### 验证

- `tsc -b` → exit 0
- `vite build` → 成功
- `vitest run` → **537 passed / 2 failed**，与 017 基线完全一致，**无新增回归**（两个失败仍是 `GeneralInput` 深度思考断言与 `WorkspaceMRag/utils`，均经 `git stash` 实测为既有失败）
- 产物 CSS 逐项核对：用户气泡 `border-radius: var(--radius-xl) var(--radius-xs) var(--radius-xl) var(--radius-xl)`、`padding: 12px 16px`、`max-width: min(36rem,100%)`、`background: var(--chat-user-bubble)` → `--zc-surface`；composer `background: var(--zc-surface)` ✓

### 后续可选

- **Phase E**：长用户消息折叠（>120px + 渐变 mask + 圆形 chevron），照 `ConversationUserInputBody.tsx`。
- **Phase F**：时间线视觉语言（站点行 / 轨道 / 九色头像），只换外观不移植数据模型。
