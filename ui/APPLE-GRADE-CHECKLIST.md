# Apple-grade 验收清单

> 常驻目标见 [`CLAUDE.md`](./CLAUDE.md) 顶部「当前常驻目标」。
> 状态：`待办` / `进行中` / `已验收`。每轮只推进一个界面，改完立刻更新本表。
> 四项底线：① 语义 token 零硬编码 ② 弹簧动效只来自 `lib/motion.ts` ③ 材质克制 ④ 排印与无障碍。

## 2026-12-18 苹果风对齐改造（worktree `apple-ui-align`，分支 `feat/apple-ui-align`）

决策：品牌蓝换 Apple 风格；侧边栏及灰色不改；SOP 下线删除；登录页不改造；任务复盘并入侧栏壳；暗色做。主仓库不直接改。

| 阶段 | 内容 | 状态 | 备注 |
|------|------|------|------|
| 0 | 基线对齐 | 已验收 | 2026-12-18 实测：`check:tokens` 初始 2 处违规（SchemaToolCall `text-[10px]`×2，已改 `text-ui-xs`）；`audit:css:check` 通过（unlayered 4.1%，!important 0）；`tsc --noEmit` 通过；`pnpm test` 242 文件 / 1880 测试全过。截图基线待阶段 1 前补（需后端在跑时同机位截） |
| 1 | token 唯一真相源 | 已验收 | codemod 99 文件 1623 处任意值直引映射到语义工具类（等值 inline 映射，零视觉变化）；修未定义 token、消同名不同值、命名阴影映射 token 刻度；check:tokens 新增防回潮规则（侧边栏宽度变量豁免，侧边栏不改） |
| 2 | 品牌蓝 Apple 化 + 主按钮收敛 | 已验收 | --color-action/--primary 同为 #007AFF（暗 #0A84FF），hover/soft/bd 同源派生；链接/ring/dot-pulse 收敛；侧边栏灰未动 |
| 3 | B 套标题升格 32–36px | 已验收 | WorkspaceAdminHeader 标题 32px/600/-0.02em、去 kicker，六页共用；容器 token 三档；生图标题与侧栏统一并补描述；侧边栏未动 |
| 4 | 机器人收敛 / SOP 删除 | 已验收 | SOP 页面/service/view/路由全删，旧地址回首页；机器人套 admin 骨架+token+EmptyState，扫码改共享 Dialog；Home overflow 反转逻辑修双滚动。登录页未动 |
| 5 | 工具兜底 + legacy 卡迁移 | 待办 | |
| 6 | 字体收敛（Inter + mono 中文兜底） | 待办 | |
| 7 | 圆角/阴影/材质封口 | 已验收（部分） | 任意圆角收刻度（新增 radius-3xl=24，18/20→16、22–32→24、14→12），kimi 卡 14→12；浮层 backdrop-blur-2xl 统一 xl+saturate-150；SimpleTable 表格皮肤 hex 全换 token；结构面 bg-white 换表面 token（DataQuery/DeepSearch/DataChat/FileList/Markdown 预览）。保留：媒体/画布/文档白底、遮罩 bg-black、二维码白底、侧边栏 hover 黑透明（侧栏不改） |
| 8 | 产品感收尾 | 已验收（部分） | 任务复盘列表并入侧栏壳（?view=task-review、侧栏激活态、旧 /task-review 带参重定向、ChatView 入口改壳内地址；详情仍独立路由、返回回壳）；删死代码 WorkspaceToolSwitcher；侧栏列表头「任务」统一为「会话」；精品详情 reason 中文化；404「您」改「你」。未做：Composer 两套并一、终答外壳二选一、Tooltip 全量收 Radix（原生 title 仍多处）、能力库补搜索——风险/规模原因留待后续单界面轮次 |
| 9 | 暗色完整 | 已验收（无截图） | 苹果暗色阶梯（#000 画布/#1c1c1e 表面/#2c2c2e 抬升/#0a84ff 蓝，状态色换 Apple 值，侧栏灰 --chat-nav 未改）；lib/theme.ts 主题 store（系统跟随默认+localStorage 覆盖，侧栏底部三态开关为暗色必需最小改动）；同时翻 dark class 与 data-theme；index.html 首帧脚本防闪+暗骨架；MarkdownRenderer data-theme 动态。未做视觉截图验证（后端/登录态不可用），靠 token 完整性/门禁/测试 |

## Phase 0 — 一致性清账（风格升级的前置条件）

| # | 界面 | 文件 | 状态 | 备注 |
|---|------|------|------|------|
| 0.1 | SOP 工作台 | `pages/WorkspaceSop/index.tsx` | 已验收 | 50 处 slate/sky/rose/emerald 已收敛到 `--chat-*` / `--color-*` / `--status-*` token；`tsc --noEmit` 通过 |
| 0.2 | 能力库 | `pages/CapabilityLibrary/index.tsx` | 已验收 | 10 处已收敛到 `--chat-*` / `--color-*`；tsc 通过 |
| 0.3 | 绘图智能体 | `pages/WorkspaceImageGeneration/index.tsx` | 已验收 | 5 处已收敛 |
| 0.4 | OpenUI 演示页 | `pages/OpenUiDemo.tsx` | 已验收 | 6 处已收敛（仅 DEV 路由） |
| 0.5 | 工具目录 | `pages/ToolCatalog/*` | 已验收 | 5 处已收敛 |
| 0.6 | OpenUiMarkdown | `components/openui/OpenUiMarkdown.tsx` | 已验收 | 4 处已收敛 |
| 0.7 | 其余散点 | `Dialogue/AgentDetailPanel`、`ActionPanel/HTMLRenderer`、`ActionPanel/Loading`、`Dialogue/Timeline`、`WorkspaceMRag/view`、`Auth/liquid-glass/LiquidGlassAuth` | 已验收 | 各 1–2 处已收敛；全站调色板残留 0 |
| 0.8 | 裸 hex 清账 | `ConversationSidebar`（focus 边框）、`SearchListRenderer`、`DeepSearchChapterPanel` | 已验收 | UI 组件内的 `#fafafa` / `#f5f5f7` / `#1d1d1f` / `#0000004d` 已改语义 token |

## Phase 1 — 质感升级（性价比最高）

| # | 界面 | 动作 | 状态 |
|---|------|------|------|
| 1.1 | 动效基础设施 | `lib/motion.ts` 增加弹簧预设（`SPRING_SOFT` / `SPRING_SNAPPY` / `SPRING_GENTLE`）与 `useSpring` 工厂 | 已验收 |
| 1.2 | 会话侧边栏 | 高亮块 `layoutId` 改 `SPRING_SOFT`；reduced 时瞬时切换 | 已验收 |
| 1.3 | 工作区标签栏 | 已评估：tab 为即时换底色（CSS transition），高密度控件不应有弹簧延迟；ActionView 入场改用 `DURATION.message` 消除魔法数 | 已验收 |
| 1.4 | 欢迎页主视觉 | 推荐问题区（`SPRING_SOFT`）、输入区与精品区（`SPRING_GENTLE`）入场改弹簧 | 已验收 |
| 1.5 | 侧栏 + 移动端顶栏 | 改 `--chat-panel-strong` + `backdrop-blur-2xl`（`supports-backdrop-filter` 保护） | 已验收 |
| 1.6 | 排印 | 主标题 `tracking-[-0.02em]`；`RecentSessionList` 轮次计数加 `tabular-nums` | 已验收 |

## Phase 2 — 体验闭环

| # | 界面 | 动作 | 状态 |
|---|------|------|------|
| 2.1 | 按钮微交互 | `active:scale-[0.97]` 统一按压反馈：按钮组件、欢迎页推荐卡片、MRAG 工具条；停止按钮 0.92 为破坏性操作刻意强调 | 已验收 |
| 2.2 | 输入框 | focus 光晕统一为 ring-3 + accent-soft（WelcomeView / ToolCatalog / ToolTaskDialog / ReplayDisclosure）；GeneralInput 图标按钮补回焦点环（无障碍修复） | 已验收 |
| 2.3 | 全局加载 | Loading `branded` 落地 AnimatedOrb，Home 两处 Loading 已接入 | 已验收 |
| 2.4 | 欢迎页 → 对话页 | **已评估，放弃 `layoutId`**：`AnimatePresence mode="wait"` 下两视图永不同时在场，共享布局无从对接；改成同时在场会让两个文字密集界面透明度交叉糊成一片，且 `GeneralInput` 双实例并存。改为「轻微上浮就位」表达方向（对话页自下升起 / 欢迎页自上落回），reduced 时纯淡入 | 已验收 |
| 2.5 | 浮层动效 | 下拉 / popover / hover-card / select / tooltip / dialog / alert-dialog 从 `duration-100` 改走 `--duration-dropdown` / `--duration-tooltip` / `--duration-modal` + `--ease-out` | 已验收 |
| 2.6 | 减弱动态 | `global.css` 补 `animate-pulse` 停止与浮层缩放/位移清零（`--tw-enter-*` / `--tw-exit-*` 分别清除）。`animate-spin` **刻意不降级**——它是加载反馈，关掉会像卡死 | 已验收 |

## Phase 3 — 样式单一来源（基础设施）

| # | 项目 | 动作 | 状态 |
|---|------|------|------|
| 3.1 | 交互色命名 | 产品交互色 `--color-accent*` → `--color-action*`；`accent` 只保留 shadcn 中性 hover 语义；删除 `tailwind.config.js` 里未生效的 `#4040FFB2` 主色并加门禁 | 已验收 |
| 3.2 | 级联层级 | `RelayIcon` / `github-markdown` / `chat-shell` 三个未分层入口改为 `@import ... layer(components)`，Tailwind utilities 恢复正常优先级 | 已验收 |
| 3.3 | 冗余 `!important` | 清掉 composer 相关 20 条已被层级覆盖的 `!important`（审计 68→48 declarations） | 已验收 |
| 3.4 | 后台/MRAG 拆分 | `workspace-admin.css` 尾部 219 行 `.mrag-*` 迁到 `styles/workspace-mrag.css`，只随 MRAG 页加载；OpenUI 保持独立作用域，不并入本应用层级 | 已验收 |
| 3.5 | 后台按钮语义化 | 新增 `action` / `action-outline` / `danger-ghost` 三个 Button 变体，替换 22 处 `workspace-admin-*`，删除 10 个 `!important` | 已验收 |
| 3.6 | 死类清理 | 删除 `glass-dark` / `glass-editorial` / `noise-overlay` / `workspace-fade-enter` / `workspace-fade-in` / `genui-root` / `genui-patch-flash` | 已验收 |
| 3.7 | token 收敛 | `--color-brand` 改为 `var(--color-action)`；surface 三层（`--zc-*` → `--color-*` → `--chat-*`）在源码中注明职责 | 已验收 |
| 3.8 | global.css 拆分 | 4,932 → 885 行；历史皮肤迁到 `styles/global-legacy.css` 并放入最后声明的 `@layer legacy`。应用 CSS 未分层从 89.8%→3.4%，未分层 `!important` 从 68→0；2026-12-21 legacy 已按簇迁到组件共置 CSS 并改 `@layer skin`，global-legacy.css 删除 | 已验收 |

## 逐界面验收清单（Phase 0 全绿后逐项跑）

| 界面 | ① token | ② 动效 | ③ 材质 | ④ 排印/无障碍 | 状态 |
|-------|:--:|:--:|:--:|:--:|------|
| 欢迎页 `WelcomeView` | ☐ | ☐ | ☐ | ☐ | 待办 |
| 登录 / 注册 `Auth` | ☐ | ☐ | ☐ | ☐ | 待办 |
| 精品对话列表 / 卡片 / 详情 | ☐ | ☐ | ☐ | ☐ | 待办 |
| 对话流 `ChatView`（multiAgent / dataAgent） | ☐ | ☐ | ☐ | ☐ | 待办 |
| 输入区 `GeneralInput` | ☐ | ☐ | ☐ | ☐ | 待办 |
| 会话侧边栏 `ConversationSidebar` | ☐ | ☐ | ☐ | ☐ | 待办 |
| 移动端抽屉遮罩 | ☐ | ☐ | ☐ | ☐ | 待办 |
| 工作区标签栏 `ActionView` | ☐ | ☐ | ☐ | ☐ | 待办 |
| 文件列表 `FileList` / `TaskFileSidebar` / `WorkspaceFileTree` | ☐ | ☐ | ☐ | ☐ | 待办 |
| 文件预览 `FilePreview` / `FilePreviewSwitch` | ☐ | ☐ | ☐ | ☐ | 待办 |
| MRAG 工作台 | ☐ | ☐ | ☐ | ☐ | 待办 |
| 绘图智能体 | ☑ | ☑ | ☑ | ☑ | 已验收 |
| SOP 工作台 | ☐ | ☐ | ☐ | ☐ | 待办 |
| 子 Agent 装配 | ☑ | ☑ | ☑ | ☑ | 已验收 |
| 模型接入 | ☑ | ☑ | ☑ | ☑ | 已验收 |
| 能力库 | ☐ | ☐ | ☐ | ☐ | 待办 |
| 工具目录 | ☐ | ☐ | ☐ | ☐ | 待办 |
| 计划视图 / HITL 交互 | ☐ | ☐ | ☐ | ☐ | 待办 |
| 机器人 `ChannelAdmin` | ☐ | ☐ | ☐ | ☐ | 待办（2026-12-18 补入清单） |
| 任务复盘 `TaskReview` | ☐ | ☐ | ☐ | ☐ | 待办（2026-12-18 补入；定版并入侧栏壳） |
| 精品对话详情 | ☐ | ☐ | ☐ | ☐ | 待办（2026-12-18 补入） |
| 404 `NotFound` | ☐ | ☐ | ☐ | ☐ | 待办（2026-12-18 补入） |

## 自动化门禁（防回潮）

| 门禁 | 命令 | 状态 |
|------|------|------|
| CSS 级联 + 同作用域重复 token | `pnpm audit:css:check`（`scripts/audit-css-cascade.mjs`） | 已接入：同作用域自定义属性重复定义基线 0（2026-12-21 清掉 global.css 37 处后新增此规则；.dark/@media/@layer/@theme inline 为不同作用域不误报） |
| 颜色 + 动效零散写 | `pnpm check:tokens`（`scripts/check-design-tokens.mjs`） | 已接入：591 文件 0 违规（含 `duration-[...]` / `ease-[cubic-bezier]` / 内联 transition 校验）；**2026-12-18 复测：初始 2 处违规（SchemaToolCall 任意字号），已修复，见上方阶段 0** |
| 类型检查 | `npx tsc --noEmit` | 已通过 |
| Lint（改动文件） | `npx eslint <changed files>` | 已通过：本轮改动文件 0 error |
| 视觉基线 | Playwright 截图对比 | 待接入 |
| 无障碍 | axe-core | 待接入 |

## 完成判据

- [ ] 上表 Phase 0 全绿
- [ ] 逐界面清单在浅色 + 深色下全部勾选
- [ ] 门禁全部接入且零违规
- [ ] 未参与项目者只看操作录屏，评价「像苹果做的」

## 2026-12-20 Apple Design unification

- [x] Stage A: --apple-* semantic token source; four families re-pointed
- [x] Stage B: material frost + spring motion + press feedback + a11y signals
- [x] Stage C: controls (pill primary, filled input, iOS switch, card, empty)
- [x] Stage D: sidebar material + composer glass
- [ ] Visual screenshot baseline (needs logged-in preview by owner)
- [x] Stage F: 715 old-family references migrated to --apple-* (a807a7d)
- [x] Stage G: old token family definitions deleted, 557 lines (565cffc)
- [x] Stage I: OpenUI/DataChat/github-markdown unified to Apple (7aa263c)
- [x] Stage H: hardcoded hex cleanup, residual documented (89cc0e2)
- [x] Stage J: DESIGN.md section 11/15 + this checklist synced

## 2026-12-20 shape/layout finish (stages K-N)

- [x] K admin open canvas + container ladder + typography/label-3 rule
- [x] L material in components, radius ladder, control sizes, spring enter, 3 signals
- [x] M legacy shape convergence, dead rules removed, chart colors read tokens
- [x] N auth components merged into main ui
- [ ] Login-state screenshot baseline (needs Wang preview; localhost unreachable from agent browser)

## 2026-12-21 前端地层优化第 1 步：清 global.css 重复定义

- [x] 同作用域重复 token 清零：37 组（:root 31 / .dark 5 / @theme inline 1），删旧定义、保留最后生效值（除防复发条的注释 bug 修复外视觉零变化）；github-markdown.css 另有 1 处同值冗余（.markdown-body --fgColor-accent）一并删除，其余 CSS 文件为 0
- [x] 防复发：`audit-css-cascade.mjs` 新增同作用域自定义属性重复检查 + CSS 解析失败拦截，`audit:css:check` 基线均 0（顺带修复注释 `--chat-*/` 提前闭合导致 global.css 无法解析、亮色 `--apple-bg-elevated-2` 被吞的 bug，恢复 #ffffff）
- [x] 字体包与字体栈对齐：SF 优先、Inter 承接非苹果平台，`@fontsource-variable/inter` 保留加载（DESIGN.md §1.5）
- [x] global.css 文件头与各段过时注释（--chat-*/--zc-*/Kimi 家族）更新为空壳清理
- [ ] 登录态截图基线（需王预览；同上）

## 2026-12-21 ChatView running-state Apple redesign

- [x] Stage 1 tool rows: approval split, triple-coded marks, contrast,
  visible chevrons, spring expand
- [x] Stage 2 expanded IO: de-carded surface, copy, human param labels
- [x] Stage 3 thinking: selectable, sweep shimmer, streaming rail
- [x] Stage 4 overall: cursor dedupe, glass pill, stop/approval, signals
- [ ] Login-state streaming + dark visual check (needs Wang preview)

## 2026-12-27 AI热点（AI Hot）Apple Design 重构验收

| 项目 | 结果 | 证据 |
|---|---|---|
| 平行 token 拆除 | ✅ | 删除 `hotspot.css` 中失效的 `--color-*` 覆盖与 `global.css` 中 50+ 个 AIHOT 专属字号/颜色 token；全站统一 `--apple-*` + `bg-action` / `bg-card` / `text-foreground` |
| 暗色模式修复 | ✅ | 侧栏白底、AI 评分空白胶囊、AI 导读隐形已修复；统一走 `html.dark` + `cute:theme`；Playwright 桌面浅色/暗色截图实测通过 |
| 弹簧与可中断交互 | ✅ | 侧栏选中胶囊、`PillTabs`、MoreMenu、Spotlight 搜索、`Sheet`（含手势拖拽与速度关闭）全部走 `motion/react` + `@/lib/motion`；删除手写 WAAPI 滑块 |
| ⌘K Spotlight 搜索 | ✅ | 桌面居中毛玻璃面板与手机全屏搜索统一由 `SearchOverlay` 提供，支持最近搜索、热门主题与实时热点建议 |
| 门禁取消豁免 | ✅ | `pages/Hotspot/`、`styles/hotspot.css` 移除 SKIP_PATH；`check:tokens` 0 违规、`check:debt` 全项达标（halfSpacingDelta 负值） |
