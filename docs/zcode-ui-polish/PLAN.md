# ZCode 精致度移植 · 计划书

> 目标：把 Reactor-agent 的「对话区 + 文件预览区」从「到处是线」的粗糙观感，
> 收敛到 ZCode 的克制观感 —— **线只出现在真正分隔不同内容类型的地方**。
>
> 参照实现：`D:/zcode/zcode/ZCode-main/packages/ui/src/`

---

## 0. 判定标准（怎么算做完）

不看主观「好不好看」，只看四条可验证的规则：

| 规则 | 含义 | 检验方式 |
| --- | --- | --- |
| **R1 摘要无卡** | 工具行 / 工具组摘要本身不带 `border` + `background` + `radius` | grep 对应 class，确认无三件套 |
| **R2 分隔线减半** | 相邻同色块之间不画线；必须画时用 `border-border/50` 而非全量 | 目视 + 数像素 |
| **R3 单行头** | 任何面板头部只有一行 h-10 信息带，不做「标签 / 标题 / 路径」三行堆叠 | DOM 高度检查 |
| **R4 状态不跳变** | hover / active 切换不改变元素占位（宽度、边框位） | 前后截图 diff |

---

## 1. 现状对照（带 file:line）

### 1.1 最大的「一块框」：工具组是整张卡片

| | Reactor | ZCode |
| --- | --- | --- |
| 位置 | `ui/src/global.css:2424` `.kimi-tool-group` | `ToolCallBlocks/ToolLayout.tsx:306` |
| 样式 | `border: 1px solid var(--color-line)` + `border-radius` + `background: var(--color-surface)` | `className="w-full flex flex-col"`（**无边框 / 无底色 / 无圆角**） |
| 嵌套 | `.kimi-tool-multi-edit-list` 用 `border-left` | `ToolCallBlocks.tsx:24` `ml-2 space-y-2 border-l pl-3.5` |

**结论**：ZCode 只有「嵌套」才画 `border-l`，组本身永远是裸的。
Reactor 的 `allToolCards` 分支（`AgentStepTimeline.tsx:382-400`）会把整组工具包进这张卡片 ——
这正是截图里那个大方框。

> 上一轮已把 `.kimi-tool-row` 去卡片化，但 `.kimi-tool-group` 漏了。

### 1.2 预览区头部堆了三行

| | Reactor | ZCode |
| --- | --- | --- |
| 位置 | `Dialogue/ToolPreviewPanel.tsx:186-198` + `ActionView/ActionView.tsx:591-655` | `PreviewPane.tsx:1529-1570` |
| 结构 | **两段头**：<br>① `h-10` tab 栏<br>② `min-h-10 border-b` 行（预览/源码分段控件 + 两行文件名 + 6 个图标）<br>③ `ToolPreviewPanel` 自带三行（`预览` / `title` / `path`） | **单行 `h-10`**：<br>breadcrumb `default › tool-demo.txt` + 「查看源码」ghost 按钮 + 「…」下拉 |
| 重复 | source tab 下 `title === path`（如 `generate_fixtures.py` 出现两次） | 无 |

ZCode 的头部还带**条件分隔线**（`PreviewPane.tsx:363-370`）：

```ts
function shouldShowPreviewPaneHeaderDivider(source) {
  return Boolean(pdf || pptx || media || office);   // 纯代码 / md / svg → 不画线
}
```

Reactor 是无条件 `border-b border-border`。

### 1.3 tab 栏的线更粗、更实

| | Reactor | ZCode |
| --- | --- | --- |
| 位置 | `ActionView/ActionView.tsx:422` | `app-shell/AnimatedSidePanePanel.tsx:946` |
| 类 | `border-b border-border bg-surface/30` `h-10` | `border-b border-border/50` `!h-12` `bg-transparent` |
| 差异 | 全量线 + 底色 | **半透明线** + 无底色 |

### 1.4 tab 项缺少精细处理

Reactor `ActionView.tsx:485-525` vs ZCode `app-shell/SidePaneTabTrigger.tsx:147-205`：

| 细节 | Reactor | ZCode |
| --- | --- | --- |
| 关闭按钮定位 | flex 流内 `ml-0.5` → **标题宽度随 hover 变化** | `absolute right-1 top-1/2 -translate-y-1/2` → 标题宽度恒定 |
| 标题溢出 | 硬 `truncate` | `mask-image` 渐变淡出，且 `--tab-fade-offset` 随关闭按钮显隐在 `1.25rem`/`0px` 间切换 |
| tab 宽度 | 内容自适应（`max-w-[200px]`） | `flex-[1_1_9.75rem] min-w-15 max-w-39` → 156px 等宽收缩到 60px |
| 边框位 | 无预留 | `border border-transparent` 预留，active 只换 `bg` 不跳变 |
| 滚动 | 硬裁切 + 可见滚动条 | 边缘 `mask-image` 渐变（按 left/right 溢出分别开关）+ `scrollbar-hide` |
| 交互 | 仅「全部关闭」 | 中键关闭 + 右键菜单（关闭 / 关闭其他 / 全部关闭）+ 拖拽排序 |

### 1.5 其余散点

| 位置 | 现状 | 处理建议 |
| --- | --- | --- |
| `ActionView/FileList.tsx:242` | `rounded-2xl border` 包文件列表 | 改裸列表（R1） |
| `ActionView/ActionViewFrame.tsx:23` | `h-10 border-b border-border bg-surface/30` | 与 1.3 同批降为 `/50` |
| `ChatView/index.tsx:1391` | 聊天头 `border-b border-border py-3.5` | **保留**（ZCode `WorkspaceShellLayout` 同款） |
| `Dialogue/ReplayDisclosure.tsx:227` | `border-b border-[--chat-border]/50 pb-2` | **保留**（与 ZCode `ConversationTurnGroup.tsx:588` 完全一致） |
| `global.css` `.kimi-tool-output` / `.kimi-tool-json` | 带边框卡片 | **保留**（ZCode `ToolCallBody.tsx:109,182` 同样 `rounded-xl border border-border bg-muted/15`） |

> 关键区分：**摘要行不带卡、展开内容带卡**。Reactor 目前是「摘要带卡 + 内容带卡」→ 卡里套卡。

---

## 2. 实施批次

### P0 · 去掉「卡里套卡」（改动小、观感收益最大）

1. `global.css:2424` `.kimi-tool-group` → 去 `border` / `border-radius` / `background`
2. `.kimi-tool-group.is-open` / `is-stacked` 等派生规则同步清理
3. `.kimi-tool-group-head` 从卡片头降为 ZCode `ToolSummaryRow` 式裸摘要行
   （沿用上一轮 `.kimi-tool-row-head` 的做法：无 padding-inline、hover 只提亮文字）
4. 移动端媒体查询里 `.kimi-tool-group-head { padding-inline: 12px }` 一并删除

**验收**：`allToolCards` 分支渲染后，整组外围 `getComputedStyle` 无 border / 无 background。

### P1 · 预览区头部收敛成单行

1. `ToolPreviewPanel.tsx:186-221` 三行头 → 单行 breadcrumb（`PreviewPane.tsx:1531-1570` 结构）
2. `ActionView.tsx:591-655` 第二条头**删除**，其内容重新分配：
   - 预览/源码 → 收进「…」下拉（`PreviewPane.tsx:1621+`）
   - 两行文件名 → 并入 breadcrumb
   - 图标按钮（复制链接 / 刷新 / 下载 / 收藏）→ 保留为 ghost 图标，去掉 `border`
3. 补 `shouldShowPreviewPaneHeaderDivider()` 等价判定：纯代码/md/svg 不画 `border-b`
4. `ActionView.tsx:422` tab 栏线降为 `border-border/50`、去 `bg-surface/30`

**验收**：文件预览分支的头部 DOM 只有 **1 行 h-10**；`generate_fixtures.py` 只出现一次。

### P2 · tab 栏精细化

1. tab 项：关闭按钮改 `absolute`；标题加 `mask-image` 渐变；宽度 `flex-[1_1_9.75rem] min-w-15 max-w-39`；`border-transparent` 预留
2. 滚动容器：按 left/right 溢出分别挂 `mask-image`；`scrollbar-hide`
3. 交互补齐：中键关闭（`auxclick`）、右键菜单（关闭 / 关闭其他 / 全部关闭）
4. （可选）拖拽排序 —— 需要引入 dnd 依赖，单独立项

**验收**：hover 切换前后 tab 标题宽度不变；连开 8 个 tab 时两侧出现渐隐而非硬切。

### P3 · 散点清理

1. `FileList.tsx:242` 去卡片
2. `ActionViewFrame.tsx:23` 与 P1.4 对齐
3. 全局 grep 一遍 `border` + `bg-surface` + `rounded` 三件套，逐个确认是否属于「展开内容」

**验收**：`grep -rn "border.*rounded" src/components/ActionView src/components/Dialogue` 输出逐条有归属。

---

## 3. 与既有硬约定的冲突检查

| 约定（`.workbuddy-ai/memory/MEMORY.md`） | 本计划影响 |
| --- | --- |
| `.kimi-tool-row` 不得有 bg/border/radius | 一致，继续遵守 |
| `.kimi-tool-row-head-main` 必须 `flex: 0 1 auto` | 一致 |
| 箭头显隐靠 CSS（`.kimi-tool-row-toggle`） | 一致，`.kimi-tool-group` 同法处理 |
| `--color-text-subtle` **不存在**，用 `--color-foreground-subtle` | 新增样式注意 |
| 重依赖懒加载收口 `src/lib/lazy/*` | P2 若引入 dnd 需走懒加载 |
| 首屏 chunk 不得超 571,897 B | 每批做完跑 `vite build` 对比 |

---

## 4. 验证方式（每批都做）

1. `npx tsc --noEmit -p tsconfig.json`
2. `npx vitest run src/components/Dialogue src/components/ActionView`
3. `npx eslint <changed files>`，与 `git stash` 基线逐条对比
4. 临时页 + 真实组件渲染 + 无头 Chrome 截图（before/after 对照）
5. `npx vite build --mode production --outDir dist-verify-xxx`，入口 chunk 体积对比后删除产物

---

## 5. 建议

- **P0 单独一批先做**：改动集中在 `global.css` 一处，风险最低，且能立刻消掉截图里那个大方框。
- **P1 是本计划的核心**：它同时解决「三行头」「重复文件名」「两条头」三个问题。
- **P2 的拖拽排序建议先不做**：需要新依赖，收益低于前两批。
