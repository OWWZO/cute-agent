# 前端样式级联与职责收敛计划

> 2026-12-22 计划审计确认已完成，归档。

> 日期：2026-11-22
> 范围：`ui/` 前端样式体系
> 目标：让同一类视觉状态只有一个样式来源，消除“改了 CSS 但页面不变”的级联问题。

## 1. 问题基线

当前问题不是单个组件的 bug，而是三层职责叠加：

1. Tailwind 开启了 `important: true`，所有工具类都带 `!important`，且位于 `@layer utilities`。
2. `global.css` 绝大多数规则在 layer 外，layer 外的 `!important` 会输给 layer 内的 `!important`。
3. 同一个组件存在多代覆盖：基础组件、业务组件 TSX、`global.css` 都各自定义同一属性。

已确认的典型现象：

- composer 字号：`global.css` 写 15px，实际被 `text-ui-lg` 顶成 16px。
- composer 底部 padding：`global.css` 写 `6px 8px 8px`，实际被工具类顶成 `2px 10px 8px`。
- 移动端 shell padding：`global.css` 写 `8px 12px 0`，实际被 `px-4 pt-4 md:px-6` 顶成 `16px 24px 0`。
- 发送按钮背景：`global.css` 想用 accent 蓝，实际被 `bg-primary` 顶成黑色。
- `--accent`（浅灰）与 `--color-accent`（蓝色）同名不同义。

## 2. 改造原则

1. **一个视觉状态只有一个 owner**：要么由 TSX 工具类负责，要么由组件 CSS 负责，不能双写。
2. **不新增 layer 外的 `!important`**：需要覆盖 Tailwind 时，先判断是否应该改组件结构或语义 token。
3. **组件 CSS 进入明确的 layer**：组件样式放 `@layer components`，工具类放 `@layer utilities`。
4. **token 先解决语义，再谈合并**：不能把“中性 hover 背景”和“品牌强调色”都叫 accent。
5. **每阶段必须可独立验证和回滚**：不把全站样式改造压成一次提交。

## 3. Phase 0：护栏与基线

### 目标

让“新增同类问题”在进入代码前被拦住，并给后续阶段提供可重复的检查命令。

### 任务

- [x] 新增 `ui/scripts/audit-css-cascade.mjs`：
  - 统计 layer 外规则、layer 外 `!important`。
  - 检测同一选择器 + 同一属性的重复声明。
  - 检测无作用域的 `[data-slot]` 选择器和通用 `has-disabled`。
  - 输出可读报告，支持 `--check` 模式。
- [x] 在 `ui/package.json` 增加 `audit:css` 脚本。
- [x] 保持 `check:tokens` 可运行；当前 291 个历史违规作为基线，不强行清零。
- [x] 为 `InputGroup` 的禁用语义补回归测试。

### 验证

- `npm run audit:css` 能输出报告且不误报。
- `npm run test -- src/components/ui/input-group.test.tsx` 通过。

### 回滚

仅新增脚本和文档，可单独回滚，不影响运行时。

## 4. Phase 1：Composer 样式收敛

### 目标

让 composer 的视觉状态只有一个来源，删除已被证明无效的旧规则。

### 任务

- [x] 盘点 `global.css` 中 composer 的三代规则：
  - 旧 prompt-input 通用块（约 1523 起）。
  - `.cute-input-flat` 作用域块（约 1649 起）。
  - Kimi composer 块（约 4924 起）。
- [x] 保留仍生效的布局/尺寸规则，删除被工具类完全覆盖的声明。
- [x] 将 textarea 的边距、光标色、字体等少量独有规则收敛为最小集合。
- [x] 删除重复的 footer padding、send button 背景/透明度规则。
- [x] 为 composer 记录一组“改造前/改造后”的计算样式基线（字号、颜色、padding、背景、透明度）。

### 验证

- 空输入、有文字、禁用、移动端四种状态下，关键计算样式与改造前一致。
- `npm run test -- src/components/GeneralInput` 通过。
- `npm run build` 通过。

### 回滚

只改 `global.css` 与少量 composer TSX；按块回退即可。

## 5. Phase 2：Token 语义收敛

### 目标

消除“同名不同义”的 token，先解决最危险的 accent 冲突。

### 任务

- [x] 将非 Auth 作用域的 `bg-accent` / `hover:bg-accent` / `focus:bg-accent` 迁移为中性 hover token（`bg-hover` 等）。
- [x] 保留 `--color-accent` 作为唯一品牌强调色；`--accent` 仅作为 shadcn 中性变量保留，不再用于业务语义。
- [x] 在 `global.css` 的 token 定义处补充 ownership 注释：
  - `--chat-*`：业务公开 API。
  - `--color-*`：Kimi 内容层兼容 token。
  - `--zc-*`：ZCode 内部实现 token。
  - `--background/--foreground/...`：shadcn 兼容别名。
- [x] 修正 `ui/CLAUDE.md` 中 `../DESIGN.md` 的失效路径。

### 验证

- `rg "bg-accent|hover:bg-accent|focus:bg-accent" ui/src` 在非 Auth 目录为 0。
- `npm run test`、`npm run build` 通过。
- 关键页面的 hover/选中态颜色不发生可见变化。

### 回滚

迁移是机械替换，可按目录回退；不改变 token 值本身。

## 6. Phase 3：移除 Tailwind 全局 `important: true`（高风险，后置）

### 目标

恢复正常的 CSS 级联顺序，让组件 CSS 和工具类按 layer 正常竞争。

### 前置条件

- Phase 1 和 Phase 2 已完成。
- 已建立 Home / Chat / Workspace / TaskReview / Auth 的视觉冒烟清单。
- 已清理会因移除 important 而突然生效的全局元素选择器（如 `a`、`ul`、`ol`）。

### 任务

- [x] 在独立改动中删除 `tailwind.config.js` 的 `important: true`。
- [x] 逐页检查关键页面，记录差异。
- [x] 将仍然需要覆盖的组件规则移入 `@layer components`。
- [x] 删除不再需要的 `!important`。

### 验证

- 全站视觉冒烟通过。
- `npm run build` 通过。
- 计算样式基线无意外变化。

### 回滚

该阶段必须单独提交，可整体回退。

## 7. Phase 4：组件职责拆分

### 目标

降低“改一个状态要动三个文件”的概率。

### 任务

- [x] `GeneralInput` 拆分：模型目录 hook、工具条组件；提交逻辑仍留在容器（依赖草稿、附件、上下文，强行拆出只会增加透传）。
- [x] `ChatView` 拆分布局壳与数据/流状态：新增 `ChatWorkspaceLayout`，数据与流状态仍在 `ChatView`。
- [x] TaskReview 迁入统一 token：先以 `NarrativeReportPanel` + 复盘列表/详情为样板，再覆盖
  `TaskReviewReport`、`DeveloperActionCard`、`EvidenceInspectorDialog`。

### 验证

- 组件单元测试通过。
- 页面行为不变。

## 8. 总体验收标准

1. 非 Auth 业务代码不再使用 `bg-accent` 表达中性 hover。
2. composer 不再存在同一属性三处定义。
3. 新增 layer 外 `!important` 会被审计脚本拦截。
4. `check:tokens` 的违规数量不高于 291，并逐步下降；本轮已清零。
5. Phase 3 完成前，不删除 `important: true`。

## 9. 非目标

- 不在本计划中重写 ChatView 的流式逻辑。
- 不在本计划中统一所有第三方 CSS（OpenUI、GitHub Markdown、KaTeX）。
- 不为了“看起来干净”而批量删除仍生效的样式。

## 10. 当前执行记录（2026-11-22）

### 已完成

- Phase 0：`audit:css` / `audit:css:check` 已加入 `ui/package.json`。
- Phase 1：删除 composer 旧通用块，收敛 textarea/footer/工具条规则。
- Phase 2a：非 Auth 作用域的 `bg-accent` 已迁移为 `bg-hover`；剩余 `bg-accent` 仅在 `pages/Auth/liquid-glass` 的独立作用域内。
- Phase 2b：`MarkdownRenderer` 显式声明 `data-theme="light"`，避免系统深色模式把报告正文染暗；已补断言。
- Phase 3：删除全局 `important: true`；元素重置移入 `@layer base`，composer 内部覆盖、`workspace-admin.css`、`.font_family` 移入 `@layer components`。
- Phase 3：`react-resizable-panels` 两个 Panel 显式声明 `overflow: hidden`，恢复被库内联 `overflow: auto` 抢走的原行为。
- Phase 3：`audit:css:check` 新增“禁止重新开启全局 important”检查。
- Phase 4：`GeneralInput` 抽出 `useComposerModelCatalog`、`ComposerFooter`、`composerMode`，容器 716 → 507 行。
- Phase 4：`ChatView` 抽出 `ChatWorkspaceLayout`，单栏/双栏、分隔条、面板约束从容器移出（2549 → 2471 行）。
- Phase 5：TaskReview 完成 token 迁移，`check:tokens` 291 → 0（457 个文件）。
  - 样板：`NarrativeReportPanel`、`pages/TaskReview/index.tsx`、`detail.tsx`。
  - 覆盖：`TaskReviewReport`、`DeveloperActionCard`、`EvidenceInspectorDialog`。
  - 规则：调色板直写 → `--color-success/warning/danger` / `--chat-accent`；白/黑透明度 →
    `--chat-surface*` / `--chat-border`；散写字号 → `text-ui-*` / `text-display-*`；任意阴影 →
    `--shadow-*`。
  - 新增 `--code-block-bg` / `--code-block-fg`，收口两处固定深色代码块。
  - 修复 `tailwind-merge` 不识别自定义字号、会吞掉 `text-ui-*` 的问题，并补测试。
  - 新增报告皮肤契约测试：禁止回写调色板类与 10–19px 任意字号。
- Phase 5：清理全站最后 14 条 token 违规（调试面板、渠道状态点、二维码说明、时间线动效）。
  `TimelineDebugPanel` 的固定深色终端皮肤按既有 ALLOW 机制登记，并写明理由。
- Phase 6：markdown 正文统一到全局 `.kimi-md`，删除组件级第二套排版。
  - `NarrativeReportPanel`：删除 `[&_h1..h3]`、`[&_p]`、`[&_ul]`、`[&_strong]`、
    `[&_blockquote]` 共 14 组覆盖。
  - `WorkspaceMRag/view.tsx`：删除 `mrag-document-body` 内联 `<style>`（表格 / 引用块 /
    标题 / 列表 / 段落，约 55 行）及 3 处失效的字号类。
  - `PlanApprovalCard`：删除 `text-ui-base leading-relaxed`。
  - 可见差异只有 3 处：报告 h2 失去 24px 上留白与分隔线、列表项少 4px 缩进、引用块的
    透明边框颜色变化（宽度为 0，不可见）。
  - 复盘详情页 457 个元素复核：除上述 4 个属性外，字号、颜色、间距、DOM 结构全部一致。
- Phase 7：统一 className 合并实现。
  - `components/ui` 的 21 个文件原来从 npm 包 `cn` 导入，与项目 `@/lib/utils` 是两套
    合并表；现已全部切到 `@/lib/utils`，并从 `package.json` 移除 `cn` 依赖。
  - `pnpm-lock.yaml` 同步删除 10 行；`package-lock.json` 因既有 `@openuidev/react-ui`
    peer 冲突无法用 npm 重算，保持原样（项目以 pnpm 为准）。
  - 9 个页面逐元素比对：只存在光球动画的相位差异，布局、颜色、字号、圆角均无变化。
- Phase 7：删除 6 个已无引用的旧皮肤类（`kimi-appr-path`、`kimi-diff-hunk`、
  `kimi-think-wrap`、`kimi-tool-file-chip`、`kimi-tool-row-summary`、
  `kimi-tool-row-trailing`），并修正 `liquid-glass.css` 中“全局 important: true”的过期说明。
- Phase 8：markdown 渲染器收敛到一套。
  - `MessageResponse` 保留逐字动画、节流、自动滚动、流式光标，内部从 `<Streamdown>`
    换成 `MarkdownRenderer`；空内容不再渲染“暂无内容”。
  - `MarkdownRenderer` 新增 `density="compact"`；`.kimi-md-compact` 定义在全局 markdown
    皮肤内，字号仍由 token 管理。
  - `reasoning.tsx` 删除整串 `[&_...]` 覆盖，只声明 `density="compact"`。
  - `streamdown` 依赖保留：`lib/markdownBlocks.ts` 仍在使用 `parseMarkdownIntoBlocks`。
  - 删除 `.ai-chat-markdown` 专用兜底规则（该 class 已无产出），保留通用
    `.markdown-body:not(.kimi-md)` 兜底。
  - 对照页验证：旧 Streamdown / 新 default / 新 compact / 流式中未闭合表格与代码块四种状态；
    流式渲染、代码块 chrome、compact 字号均正常。
- 文档：修正 `ui/CLAUDE.md` 的 DESIGN.md 路径。

### 指标变化

| 指标 | 改造前 | 当前 |
|---|---:|---:|
| layer 外 `!important` 声明 | 184 | 68 |
| layer 外 `!important` 规则 | 72 | 36 |
| layer 外规则占比 | 99.1% | 89.8% |
| 重复 selector+property | 6 | 0 |
| 无作用域 `[data-slot]` 选择器 | 12 | 1 |
| `GeneralInput` 相关测试 | — | 79 passed |
| `audit:css:check` | — | 通过 |
| `check:tokens` 违规 | 291 | 0 |
| className 合并实现 | 2 套 | 1 套 |
| markdown 渲染器 | 2 套 | 1 套 |
| 受影响区域 `vitest run` | — | 510 passed |
| 全量 `vitest run` | — | 1953 passed / 1 条既有无关失败 |
| `npm run build` | — | 通过 |
| 计算样式逐页对照 | — | 9 个页面无结构性差异；复盘详情页另行比对 |

### 计算样式对比

以下值在改造前后保持一致：

- textarea padding：`14px 16px 8px`
- textarea font-size：`16px`
- textarea color：`oklch(0.12 0.01 60)`
- footer padding：`2px 10px 8px`
- send button background：`oklch(0.12 0.01 60)`
- send button opacity：`0.45`
- 移动端 send/stop 尺寸：`36px`

### Phase 3 视觉回归范围

- 页面：首页、MRAG、生图、子 Agent、模型、任务复盘、精品对话列表、精品对话详情、登录。
- 方式：同一 Chromium、同一接口 mock、1440×900，逐元素比较计算样式与位置。
- 结果：布局、字号、颜色、圆角、滚动行为均与改造前一致；仅剩呼吸灯、渐变球、光标闪烁的动画相位差异。

### 尚未执行

- 提交逻辑的进一步拆分（当前与输入草稿、附件、上下文强耦合）。
- 报告正文 markdown 的层级归属：Phase 3 移除全局 `important` 后，`.kimi-md`（layer 外）
  开始压过组件上的 `[&_h1]:text-display-sm`、`text-[var(--chat-text-soft)]`。
  结果是正文改为 15px / 1.6 / `--color-text`，与 DESIGN.md 的阅读刻度一致，但不再跟随
  `NarrativeReportPanel` 的组件级意图。是否把 `.kimi-md` 降入 `@layer components`
  让组件样式赢，需要单独决策（会影响聊天区所有 markdown，必须再做一轮全站比对）。
  - 决策（2026-11-22）：保持全局 `.kimi-md` 优先，并删除组件级覆盖，见 Phase 6。
- ~~第二套 markdown 管线~~：已完成，见 Phase 8。

### Phase 5 视觉比对（复盘详情页）

- 方式：同一 Chromium、同一份完整 `TaskReviewJob` mock、1440×900，逐元素比较计算样式与位置。
- 结果：元素数量与 DOM 路径完全一致（457/457，0 mismatch）；差异均为预期迁移：
  - 11px → `text-ui-sm`（12px）、9px → `text-ui-xs`（10px）。
  - `bg-black/4.5%` → `--chat-surface-muted`（#f1f1f3）。
  - `border-black/5.5%` → `--chat-border`，卡片描边略清晰。
  - 自定义双层阴影 → `--shadow-lg` / `--shadow-xl`。
  - 报告正文的 markdown 差异来自 Phase 3（见上一条），不属于本次 token 迁移。

### 已知既有失败（与本次改动无关）

- `src/pages/WorkspaceMRag/utils.test.ts`：`toolBaseUrl` 默认值断言不一致；该文件本次未修改。

## 11. Phase 16：死代码与死样式盘点（2026-11-22，审计完成，待执行）

> 范围：`ui/src` 全量（排除 `lib/openui/**`、`pages/Auth/liquid-glass/**`、
> `components/DataChat/**`）。
> 审计方式：import 图扫描 + 全文反查 + 逐条人工确认；脚本存于
> `C:\Users\WWZ\AppData\Local\Temp\cute-style-check\`（dead-files / scan-css-classes /
> unused-exports / dead-vars / dead-css-lines）。

### 16.1 整文件死代码（第一批，可直接删）

| 文件 | 证据 | 处理 |
|---|---|---|
| `ui/src/utils/chat/frameBuffer.ts` | `FrameBuffer` 类 90 行，全仓库零引用，无测试 | 删 |
| `ui/src/components/ui/skeleton.tsx` | 零引用；`App.tsx` 的 boot-skeleton 是 index.html 内联骨架，与此无关 | 删 |
| `ui/src/pages/Home/RecentSessionList.tsx` | 仅 `RecentSessionList.test.tsx` 引用；页面用 `ConversationSidebar` | 删文件 + 测试 |
| `ui/src/components/ai-elements/code-block.tsx` | 217 行，仅测试引用；线上走 `KimiCodeFence` + `lib/shikiTokens` | 删文件 + 测试 |
| `ui/src/services/agent.ts` | `agentApi` 五个接口零调用；`getWhiteList` 后端不存在 | 删 |

验证：`npx tsc -b` + `npm run build` + 受影响测试。

### 16.2 写了但未接线（第二批，需单独判断）

| 文件 | 现状 | 建议 |
|---|---|---|
| `ui/src/components/ChatView/followObservation.ts` | 注释称"从 useConversationStream 抽出"，但零生产引用；主会话仍在 `useConversationStream.ts:342` 自带退避 | 接线或删除；删除则连 `followObservation.test.ts` |
| `ui/src/services/sessionCapability.ts` | 前端零调用，后端 `AgentSessionCapabilityController` 存在 | 客户端已写好未接 UI；接上或明确搁置，不盲删 |
| `utils/askUserRestore.ts` / `desktopControlRestore.ts` / `planApprovalRestore.ts` 的 `restore*ForSession` | 零调用；生效路径是同文件 `mergePending*` | 保留（备用 API），优先级最低 |

### 16.3 CSS 死代码（第二批）

**`ui/src/styles/global-legacy.css`**（共约 282 行）：

- 34 条死规则（147 行）：`.animate-fade-in-up:555`、`.animate-fade-in:559`、
  `.animate-scale-in:563`、`.animate-slide-in-right:567`、`.lottie:583`、
  `.focus-ring:595`、`.transition-apple:601`、`.will-change-transform:744`、
  `.will-change-opacity:748`、`.streaming-text:769`、`.streaming-container:774`、
  `.loading-shimmer:820`、`.panel-transition:832`、`.message-appear:840`、
  `.timeline-tool-row:937`、`.timeline-thinking-label:3467`、`.thinking-pulse:3535`、
  `.font-display:3567`、`.char-reveal:3595`、`.line-reveal:3623`、`.float-up:3640`、
  `.hover-float:3646`、`.shimmer-border:3672`、`.card-editorial:3680`、
  `.focus-ring-editorial:3699`、`.pulse-glow:3714`、`.breathing:3730`、
  `.animate-marquee:3744`、`.scale-reveal:3760`、`.word-preview-body:3832`（含
  `.docx-preview-wrapper`、`.docx-preview` 子规则）。
- 15 组只被死类使用的 `@keyframes`（135 行）：`fadeInUp/fadeIn/scaleIn/slideInRight`（512-548）、
  `shimmer(811)`、`messageAppear(844)`、`thinkingShimmer/thinkingPulse(3525/3539)`、
  `charReveal/lineReveal/floatUp(3582/3612/3629)`、`shimmerBorder/pulseGlow/breathe(3660/3705/3719)`、
  `marquee/scaleReveal(3735/3749)`。
- reduced-motion 名单（616-644）中 `delay-200/300/400`、`stagger-100…800`、
  `animate-fade-*`、`animate-scale-in`、`animate-slide-in-right`、`transition-apple`、
  `message-appear`、`panel-transition`、`hover-float`、`card-editorial`、`float-up`、
  `line-reveal`、`scale-reveal`、`char-reveal`、`animate-marquee`、`pulse-glow`、
  `shimmer-border`、`will-change-*`、`streaming-*`、`loading-shimmer`、
  `timeline-tool-row`、`thinking-pulse`、`font-display`、`breathing` 等引用需随死类同步修剪。

**`ui/src/global.css`**：

- `.zai-dark`（534-546）：零引用，删。
- `.genui-root`（644-653）：零引用，删。**注意：`APPLE-GRADE-CHECKLIST.md:51` 记录"已删除"但实际仍在**，本轮修正记录。
- 13 个定义但无人读的 token：`--destructive-foreground:40`、`--warning:42`、
  `--border-strong:46/247`、`--chat-panel:62`、`--chat-panel-strong:63`、
  `--chat-interactive-active:76`（`.genui-root` 内还有一处）、`--accent-primary:82`、
  `--space-4:117`、`--json-view-inner-bg:162`、`--chat-content-width:184`、
  `--header-height:185`、`--input-height:186`、`--font-brand:210`（双主题 + `.genui-root` 内同
  名项一并处理）。

**`ui/src/components/chat/chat-shell.css`**：

- `.image-bounce`（55-58）、`.composer-intro`（229-231）、`.text-blur-intro-delay`（251-254）
  及 reduced-motion 名单对应行（258/260/262）：零引用，删。
- `.text-blur-intro`（246）有引用，**保留**。

**确认是误报、不能删**：`.markdown-media-video/audio`（`MarkdownMedia.tsx:51` 模板拼接）、
`.orb-circle-1..5`（`AnimatedOrb.tsx:87` 拼接）、`.kw-dot--*`、`.ui-moon--*`、
`.is-*` 系列均为动态 className。

### 16.4 资源与依赖（第二批）

- `ui/src/assets/relayFonts/RelayIcon.html`（171KB 厂商 demo 页）、`RelayIcon.js`（108KB）、
  `icon_RelayIcon.js`：应用零引用（字体本体 `.woff2/.ttf/.eot` 仍被 `RelayIcon.css` 使用，保留）。
- `ui/public/vite.svg`、`ui/public/favicon.svg`：零引用（`index.html:6` 用 `favicon.png`）。
- `ui/public/favicon.png` 298KB，作为 favicon 明显过大：压缩到 ≤10KB。
- `package.json` 运行时依赖零引用：`@assistant-ui/react`、`@base-ui/react`
  （`components.json` 注册表地址不算使用）；devDependencies 中 `@types/react-router-dom`
  是 v5 旧类型包，与 v7 运行时不匹配。
- 依赖变更后同步 `pnpm-lock.yaml`（项目以 pnpm 为准）。

### 16.5 死导出（第三批，逐条确认后删）

全仓库 **59 个零引用导出**（不含测试引用），分布在 34 个文件。重点清单：

| 文件 | 死导出 |
|---|---|
| `utils/utils.ts` | `getQuery`、`scrollToTop`、`getSessionId`、`getOS`、`parseCSVData` |
| `utils/chat.ts` | `handleExistingTask`、`handleNewTask`、`buildAttachment` |
| `utils/constants.ts` | `demoList`、`RESULT_TYPES`、`InputSize` |
| `components/ai-elements/message.tsx` | `MessageAttachments`、`MessageBranch*` 六件套 |
| `components/ai-elements/plan.tsx` | `PlanDescription`、`PlanAction`、`PlanFooter` |
| `components/ai-elements/conversation.tsx` | `ConversationEmptyState` |
| `components/Dialogue/DesktopControlCard.tsx` | `isPendingDesktopControl` |
| `components/Dialogue/tools/toolMeta.ts` | `opensWorkspacePreferentially` |
| `components/genui/genUiActionBus.ts` | `fireGenUiControl` |
| `services/sopWorkspace.ts` | `getSop` |
| `lib/pptx/presentationElementModel.ts` | `hitTestPresentationElement` |
| `pages/WorkspaceImageGeneration/utils.ts` | `extractImageFromUnknown`、`extractTextFromUnknown`、`downloadDataUrl`、`formatHistoryTime` |
| `components/ActionView/filePreviewModel.ts` | `resolvePreviewCanPreview` |
| `components/ActionView/workspaceFiles.ts` | `workspaceFileUrl` |
| `utils/taskArtifacts.ts` | `artifactRefsToFileInfo`、`isExcelFileLike`、`isPptFileLike` |
| `utils/chat/agentRuntimeProjector.ts` | `projectAssistantChatTurn`、`projectAgentMemberByToolCallId` |
| `utils/chat/taskIdentity.ts` | `identitiesOverlap` |
| `lib/promptContexts/*` | `dispatchConversationSelectionRemoveFromChat`、`dispatchCodeCommentRemoveFromChat`、`dispatchWebElementRemoveFromChat`、`countComposerPromptContexts` |
| `utils/activeRunStorage.ts` | `resetSessionCursor` |
| `components/Dialogue/tools/GenericToolCall.tsx` | `aggregateToolStatuses` |
| `components/Dialogue/tools/useToolEntranceAnimation.ts` | `resetToolEntranceAnimationKeys` |

另有 **444 个"仅文件内部使用却写了 export"** 的符号：不是死代码，只多写了 `export`
关键字，收益低，**本轮不动**。

### 16.6 明确排除

- `lib/openui/**`：智能体独立渲染面，不纳入本计划。
- `pages/Auth/liquid-glass/**`、`components/DataChat/**`：按用户指示本轮不动。
- `empty.tsx` / `spinner.tsx` / `MoonSpinner` / `LoadingSpinner`：不同视觉角色，维持上轮结论。
- surface 三层 token（`--zc-*` → `--color-*` → `--chat-*`）：有意分层，不是重复。
- `.dark` 两块主题（`global.css:230-333`、`446-516`）：预留未启用，**待用户拍板**后再处理。

### 16.7 验收方式（每批完成后）

1. `npx tsc -b` 通过。
2. `npm run audit:css:check` 与 `npm run check:tokens` 保持 0 违规。
3. `npm run build` 通过。
4. 受影响目录 `vitest run` 通过；第二批后跑全量（基线 1 条既有失败）。
5. 样式改动页用 9 页计算样式比对脚本确认无视觉位移（预期：仅动画相位差）。

## 12. Phase 17/18：执行排期

### Phase 17（第一、二批：整文件 + CSS + 资源 + 依赖）

- [x] 删除 16.1 五个整文件与对应测试。
- [x] 删除 16.3 全部死 CSS；同步修剪 reduced-motion 名单。
- [x] 删除 `.zai-dark`、`.genui-root`、13 个死 token。
- [x] 删除 RelayIcon 演示文件、public 下两个死 SVG（favicon.png 压缩未执行）。
- [x] 移除 `@assistant-ui/react`、`@base-ui/react`、`@types/react-router-dom`；lockfile 已重算（-331 行）。
- [x] 跑 16.7 全套验证（build 通过；受影响测试 251 例全过；全量 1955/1956，仅剩既有 `toolBaseUrl` 失败）。

### Phase 18（第三批：死导出）

- [x] 按清单删除 55 个死导出（每删一组跑 `tsc -b`）；剩余 4 个按 16.2 保留
  （`sessionCapabilityApi` 未接线客户端 + 3 个 restore 备用 API）。
- [x] `followObservation.ts` 拍板（2026-11-23）：用户确认删除 —— 文件与测试已删，
  主流程退避逻辑仍在 `useConversationStream.ts`；ChatView 测试 161 例全过。
- [x] `.dark` 主题块拍板（2026-11-23）：用户确认保留，后续接入深色模式时启用。
- [x] favicon.png 拍板（2026-11-23）：1024×1024 / 298KB → 64×64 / 5.6KB，
  `index.html` 引用不变。
- [x] 收尾验证：`tsc -b`、ChatView 161 例、`npm run build` 均通过。
