---
title: Cute Agent 工作站设计规范
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-27
verified_commit: 09e1229c2
scope: ui + product
source_zread:
supersedes:
superseded_by:
---

# Cute Agent 工作站设计规范

> 本文件是 Cute-agent 前端的设计规范。它从 Apple (apple.com) 的设计方法论中提炼可复用的部分，
> 并按**工作台**场景重写——不是营销页的翻版。
>
> 上游来源：`awesome-design-md/apple/DESIGN.md`（apple.com 营销页设计分析）。
> 适配决策见文末「适配决策记录」：哪些拿、哪些弃、为什么。

---

## 0. 核心立场

Cute 是一个**工作台**，不是一个橱窗。界面本身就是能力的证明，用户要在界面上完成并审查工作。
因此本规范的取舍标准只有一条：

> **任何让信息更难读、让状态更难辨、让操作更难找的"美感"，都不采用。**

这与上游 Apple 营销页的原则（"UI chrome recedes so the product can speak"）在根本上是相反的——
我们**没有产品图可以让界面退让**，界面自己就是主角。

---

## 1. 排版：双轨制（采纳）

上游最值得抄的是**字距纪律**，与产品类型无关，是纯字体工艺。

### 1.1 展示轨 — 中文标题字距归零（2026-12-23 修订）

大字号标题用负字距收紧是拉丁/SF Pro 的字体工艺；`-0.02em` 套到雅黑中文
会让字形粘连重叠（2026-12-23 实测，global.css h1–h3 与生图大标题）。
页面 `lang=zh-CN`、标题默认中文，**中文标题字距一律归零**；纯拉丁
Logo/数字（如侧栏「Cute」、DataChat 数值）才可保留 `-0.02em`，
并在 `check-design-tokens.mjs` 的 ALLOW 登记。禁止 Tailwind 内置
`tracking-tight`（-0.025em），门禁一并拦截 `tracking-[-0.02em]` 与
CSS `letter-spacing: -0.02em`。

| 场景 | 字号 | 字距 | 权重 |
|---|---|---|---|
| 欢迎页主标题 | 48px | `0` | 500 |
| 工作区标题 / 页面 H1 | 32–36px | `0` | 600 |
| 分区标题 H2 | 22px | `0` | 600 |
| 会话标题 | 15–16px | `-0.01em` | 600 |
| `font-semibold` 的 14–18px 强调文字 | — | `0`（小标题可 `-0.01em`） | 600 |

**规则**：

- ≥ 19px 的中文标题字距必须为 0，不得收字距
- 禁止在 ≤ 14px 的**正文**上使用负字距（会糊）
- **`font-mono` 一律不收**——等宽字体收紧会破坏字符对齐
- `text-ui-sm`(12px) 及以下的正文不收

### 1.2 正文轨 — 字距 ≈ 0

正文、说明、代码、表格一律 `letter-spacing: 0`。

上游的 `-0.374px` 是针对 17px SF Pro 的调校，**不适用于我们的界面字体**，不要照搬。

### 1.3 字重阶梯（采纳，去掉 500 争议）

上游明确**没有 weight 500**，阶梯是 300/400/600/700。我们收敛为三级：

| 权重 | 用途 |
|---|---|
| 400 | 正文、说明、次要信息 |
| 500 | **仅限**侧栏导航、segmented tab、主按钮（default/action 变体）等"常态强调"控件；欢迎页 48px 主标题按 §1.1 例外。行标题/字段标签 400，卡片/分区/弹窗标题 600（2026-12-22 字阶批收敛） |
| 600 | 标题、强强调 |

> 偏离说明：上游禁 500，但工作台的导航项需要比正文重、又比标题轻的中间态。保留 500 并限制使用范围，比强行二选一更可用。

### 1.4 数字必须等宽

所有会跳动的数字（轮次计数、token 用量、时间戳、页码、评分）一律 `tabular-nums`。
否则数字更新时行宽会抖。

### 1.5 中文字体回退

上游指出：非苹果平台用 Inter 近似 SF Pro，且需 `-0.01em` 修正。
我们有额外约束——**中文回退字体必须显式声明**，否则不同系统下渲染差异极大。

实际字体栈（`global.css` 中 `--font-ui` 唯一定义，`--font-sans` 别名指向它）：

```
--font-ui: -apple-system, BlinkMacSystemFont, "SF Pro Text", "SF Pro Display",
  "Inter Variable", Inter, "PingFang SC", "Hiragino Sans GB",
  "Microsoft YaHei UI", "Noto Sans CJK SC", "Segoe UI", system-ui, sans-serif
```

即苹果平台 SF 优先、其余平台 Inter 承接拉丁字形、中文显式回退。因此
`@fontsource-variable/inter` 不是死加载：Windows/Linux 上它就是界面拉丁字体，
登录页 `--font-inter` 也直接读它。删字体包必须先改字体栈，反之亦然
（2026-12-21 重复定义清理时核定）。

---

## 2. 强调色：单色纪律（采纳）

上游的铁律：**一个蓝管所有交互**，禁止第二个强调色。

> 2026-12-18 定版：品牌蓝为 Apple 系统蓝，`--color-action: #007AFF`、hover `#0066CC`、soft `#E5F1FF`、bd `#B3D7FF`；暗色 `#0A84FF` / hover `#409CFF`。`--primary` 与 `--color-action` 同值，主 CTA 只此一种蓝；侧边栏灰色不随品牌蓝调整。

这直接对症"每个模块一个色"的常见病——本项目此前 `WorkspaceSop` 用 sky、`CapabilityLibrary` 用 emerald、
绘图页用 rose，就是这种病。

### 2.1 规则

- 可交互元素（链接、主按钮、聚焦环、选中态、active 指示）**只能用** `--chat-accent`
  （实现源头是 `--color-action`，`--chat-accent` 只是别名；不要用 `--color-accent` 表达品牌色）
- 语义色（success / danger / warning）**只用于状态表达**，不能当作装饰或交互色
- 品牌色图标（如 YouTube 红、TikTok 黑）是内容资产，属于白名单例外，必须有清单登记

### 2.2 状态色边界

| 用途 | token |
|---|---|
| 交互、选中、聚焦 | `--chat-accent` / `--chat-accent-soft` / `--chat-accent-bd`（源头 `--color-action*`） |
| 运行成功 | `--status-success-bg` / `--status-success-text` |
| 运行失败 / 危险操作 | `--color-danger` / `--color-danger-soft` |
| 待处理/警告 | `--color-warning` / `--color-warning-soft` |

**禁止**：用 success 色给"保存"按钮（保存不是成功状态，是普通交互）；
用 danger 色给非破坏性操作的装饰。

**允许（明确列举，避免误判为违规）**：

| 场景 | 用法 | 理由 |
|---|---|---|
| 删除按钮 hover | `hover:text-[var(--color-danger)]` | 危险操作的预览提示，是状态表达 |
| 删除按钮 hover 底 | `hover:bg-[var(--color-danger-soft)]` | 同上，弱化版 |
| danger 变体按钮边框 | `hover:border-[var(--color-danger)]` | 危险操作的强调 |
| 错误文案与边框 | `text/border-[var(--color-danger)]` | 错误状态 |
| 必填标记 | `text-[var(--color-danger)]` | 缺失即错误 |

**判断口诀**：这个红色是在说"这有风险/这出错了"，还是仅仅"我想用红色"？
前者合法，后者违规。

> 2026-10-25 复查结论：全站 5 处 danger hover 全部属于「删除操作的危险态」，
> 判定为**合法用法**，非误用。

---

## 3. 分层：靠表面色差，不靠边框（采纳，有保留）

上游做法：整屏磁贴明暗交替，色变本身是分隔线，零边框。
我们拿这条原则，但**不拿极端形式**。

### 3.1 分层阶梯（由轻到重）

| 层级 | 手段 | 用途 |
|---|---|---|
| 1. 同平面 | 无边框无底色 | 页面背景内的连续内容 |
| 2. 表面差 | 仅换 `--chat-surface-soft` | 侧栏、面板、分组容器 |
| 3. 细边 | `--chat-border` 1px | 输入框、卡片、可点击容器（**必须有**，否则不知道能点） |
| 4. 浮层 | 边框 + `--shadow-sm` | 下拉、popover、模态 |

### 3.2 保留边框的理由

工作台里"这块能不能点"是高频问题。输入框没有边框，用户要逐个 hover 才知道哪能输入。
上游营销页没有这个压力（到处都是链接），我们有。

**所以：`border` 用于"可交互性提示"，`shadow` 用于"浮起"，两者不混用。**

---

## 4. 阴影与材质（部分采纳）

上游只留一个阴影（产品图专用），我们反过来：**阴影必须服务于层级**。

### 4.1 阴影阶梯

| token | 用途 |
|---|---|
| `--shadow-xs` | 图标按钮静止态 |
| `--shadow-sm` | 卡片、面板 |
| `--shadow-md` | 输入框（含聚焦光晕） |
| `--shadow-lg` | 下拉、浮层 |
| `--shadow-xl` | 模态 |

### 4.2 毛玻璃只给真浮层（采纳）

半透明 + `backdrop-filter` **只允许**出现在真正浮起、下方有内容滚动的层：

- ✅ 移动端抽屉遮罩、sticky 顶栏、下拉面板
- ❌ 侧栏、主内容区、卡片——这些是**结构面**，不是浮层

> 这是本轮实测踩过的坑：侧栏改半透明后，因 `--page-gradient` 是纯白，模糊后透出的还是白，
> 侧栏与主区糊成一片，层次感反而丢失。结构面必须用实色。

---

## 5. 圆角（采纳体系，重设数值）

上游圆角落点很细（5/8/11/18/pill）。我们按工作台密度重设：

| token | 值 | 用途 |
|---|---|---|
| `--radius-xs` | 2px | 极小元素（用户气泡右上角） |
| `--radius-sm` | 6px | 小按钮、内联元素 |
| `--radius-md` | 8px | 图标按钮、tab |
| `--radius-lg` | 10–12px | 卡片、输入框、面板 |
| `--radius-2xl` | 16px | 大卡片、会话气泡 |
| `rounded-3xl`（Tailwind 默认档） | 24px | 超大卡片、整页容器 |
| `--radius-full` | 9999px | 头像、状态点、pill 标签 |

**禁止**混用邻近档位（如同时用 10 和 12）。一个组件族内只用一个值。

---

## 6. 间距（采纳 8px 基准）

上游基准 8px，结构值 8/12/16/20/24。我们沿用，并显式声明与 CSS 变量对齐：

```
--space-1: 4px   微调（图标与文字间距）
--space-2: 8px   紧凑内距
--space-3: 12px  默认内距
--space-4: 16px  卡片内距
--space-6: 24px  分区间距
--space-8: 32px  大分区
```

---

## 7. 组件规范（按工作台重写）

### 7.1 按钮

| 类型 | 外观 |
|---|---|
| Primary | `--chat-accent` 实底 + `--color-text-on-accent` 文字，`--radius-lg` |
| Secondary | `--chat-surface` 底 + `--chat-border` 边 |
| Ghost | 透明底，hover 时 `--chat-surface-soft` |
| Danger | `--color-danger` 文字 + 透明底，hover 时 `--color-danger-soft` 底 |

**按压反馈**：`active:scale-[0.97]`，`motion-reduce` 下降级为无变换。
上游用 `scale(0.95)`，我们在小按钮上取 0.97——按钮越小，缩放越要克制。

**焦点环**：`--p-focus-ring`（3px `--color-accent-soft`），全部可交互元素必备。

### 7.2 输入框

- 静止：`--chat-surface-soft` 底 + `--chat-border` 边
- 聚焦：边框转 `--chat-accent` + `--p-focus-ring` 光晕
- 错误：边框转 `--color-danger` + 错误文案（**必须有**，上游明确记录这是它的 Known Gap）

### 7.3 状态徽章

统一胶囊形，语义色背景 + 对应文字色：

```
bg-[var(--status-success-bg)] text-[var(--status-success-text)]
bg-[var(--status-failed-bg)]  text-[var(--status-failed-text)]
bg-[var(--status-running-bg)] text-[var(--status-running-text)]
```

### 7.4 侧栏导航

- 底色：`--chat-nav` **实色**（不用半透明，见 §4.2）
- 选中态：`bg-black/[0.08]` + `layoutId` 共享位移动画
- 图标 18px、文字 14px/500、行高 36px
- 间距 `--space-2`
- 收起/展开：外层宽度 280↔64 由 `--duration-panel` + `--ease-spring` 平滑收放；完整栏固定 280px 向左裁剪、图标栏固定 64px 原位接力，两层只交叉淡入，不叠位移；reduced-motion 下宽度瞬切

---

## 8. 动效（采纳工艺，明确禁止项）

### 8.1 唯一来源

**时长数值只有一个真相源：`ui/src/lib/motion.ts` 的 `DURATION`**（2026-12-22 口径收敛定版，见 §18）。JS 直接引用 `DURATION` / 预设；CSS 无法 import TS，`global.css` 的 `--duration-*` 是逐值镜像供 CSS 消费，由 `ui/src/lib/motionContract.test.ts` 逐项对账，改一处不改另一处测试即红。`EASE_OUT` 与 `--ease-out-quart` 同值，同样对账。

| 预设 | 用途 |
|---|---|
| `SPRING_SOFT` | 侧栏高亮、tab 切换等"跟随选择"的块位移 |
| `SPRING_SNAPPY` | 卡片浮起、hover/按压反馈 |
| `SPRING_GENTLE` | 面板展开、欢迎页主视觉 |
| `DURATION_QUICK` / `DURATION_MESSAGE` / `DURATION_PANEL` / `DURATION_MODAL` | 纯透明度/旋转/进场（无位移，弹簧无从回弹） |
| `DURATION` 刻度 | press 100 / fast 140 / layerExit 150 / feedback·tooltip 160 / quick 180 / base 200 / dropdown 220 / message 260 / panel·slow 320 / modal 380 / intro 500 / reduced 120 / theme 250 / digit 300 / imageReveal 600 / morph 820（ms） |

**禁止**散写：`duration-[160ms]`、`duration-200`（Tailwind 内置档位不在刻度上）、私造 `cubic-bezier(...)`（CSS/WAAPI/内联字符串/Tailwind 任意值全形态）、`transition={{ duration: 0.18 }}`、CSS 裸毫秒/秒（含 calc 交错步进）、字符串/模板字面量裸时长与交错步进（如 `` `transform 160ms …` ``、`` `${i * 40}ms` ``）。门禁 `pnpm check:tokens` 全部拦截（2026-12-24 动效批次 E 扩围，存量清零后硬失败，基线只降不升）；数据驱动的 `${delayMs}ms` / `${DURATION.base}s` 不含字面数字不拦。登记特例：ContextMeter 数字滚动预设（`DIGIT_ROLL_TRANSITION`，仍在 motion.ts）、ContextMeter 分段占比 morph（`DURATION.morph`/`--duration-morph` 820ms 数据形变）、MoonSpinner 帧动画、hotspot reduced 熔断 0.01ms。交错步进走 `--stagger-step`（28ms）/`--stagger-step-wide`（60ms）或 `staggerDelay()`，spinner/blink 节奏走 `--loop-spin`/`SPIN_LOOP_MS`（1s）。品牌玻璃球（`AnimatedOrb` → `.cute-glass-orb`）只做静态玻璃质感 + hover 微放大，**不再挂任何循环动画**，因此不需要门禁例外登记。

#### 六个语义角色（2026-12-24 动效审计定版，批次 A–E 落地）

时长刻度按用途/频率归入六角色，新动效先选角色再选刻度，不新发明曲线：

| 语义角色 | 刻度 | 用在哪里 | 频率与打断规则 |
|---|---|---|---|
| 即时反馈（0–100ms） | `press` 100 或瞬时 | 按压、悬停底色 | 高频操作；只动 transform/底色。非 button 的 `[role=button]`/`[role=tab]` 带 `transition-colors` 时按压过渡同样补回（motion-utilities.css） |
| 微交互（140–160ms） | `fast`/`feedback`/`tooltip` | 图标互换、对勾、Tooltip、行状态色、diff 高亮落定 | 可连续触发，后一次覆盖前一次，不用 keyframes 重播 |
| 召唤层进出（180–220ms，退出 150ms） | `quick`/`dropdown` 进、`layerExit` 出、`EASE_SPRING` | Popover、菜单、命令面板、轻量浮层 | transform-origin 锚触发器，退出收回触发器；键盘召唤可只淡入 |
| 布局与展开（220–320ms） | `dropdown`/`panel` + `proportionalExpandDurationMs` | Collapsible、面板高度、Composer dock | 只用一条 WAAPI/transition 路径；按剩余距离算时长；折叠内容流式长高不启动动画 |
| 视图与面板切换（250–320ms，关闭 220ms） | `theme`、`panel`/`panelClose` | 主题切换、移动端抽屉、工作区面板 | 同视图切 tab 不整树重挂，保滚动与内部状态 |
| 品牌与特殊状态（各自保留） | MoonSpinner 帧动画、`morph` 820、首次入场 `intro` 500 | 月相等待、数据占比形变、首屏一次视觉 | 只播一次或只在唯一位置播，不再叠加其他循环动画；品牌玻璃球保持静态，靠 hover 微放大表达可交互 |

### 8.2 减少动态效果

三层兜底，缺一不可：①根部 `MotionConfig reducedMotion="user"`（`App.tsx`）统一停掉所有 motion 组件的 transform/layout 位移，只留 opacity；②`useEnterTransition()` / `useSpring()` / `useMotionConfig()` 把保留下来的 opacity 时长收敛到唯一 reduced 档 `DURATION.reduced` = `--duration-reduced` = 120ms，交错延迟归零；③纯 CSS 场景用 `prefers-reduced-motion` 媒体查询，颜色/边框/阴影过渡停掉、只留 120ms opacity。无限循环（脉冲/闪烁/数字滚动）在 reduced 下必须停掉或静态呈现，**不允许**只把动画隐藏但保留循环。

加载态同样遵守这条：`.cute-spinner` 与 Tailwind `animate-spin` 在 reduced 下停转，只保留静态图标 + 文案；加载反馈由骨架屏（`.cute-skeleton` 静态底色）承担，不再用无限旋转表达「正在工作」。

### 8.3 动画预算

- 只动 composite 属性（`transform` / `opacity`），避免 layout/paint
- 高密度控件（tab、列表项）**不加**弹簧延迟——那会让操作显得拖沓
- 同屏同时运动的元素不超过 2 组
- 运行态声部分工（2026-12-24 动效批次 A 定版）：主声部是轮次状态行（品牌玻璃球 + 阶段名 + 计时，唯一文案更新处）加尾随月相等待指示（王指定个人印记，见下条）；次声部侧栏运行点只留静态状态色、不脉冲，计数 tabular-nums 静更；顶栏只留静态状态点 + 会话标题，不再 shimmer 文案重复播报（「正在推进任务…」保留为读屏 status 标签，等待用户仍明示文案）；ContextMeter 角标不翻滚（tabular-nums 瞬换，批次 C），逐位翻滚只留点开后的大面板且只动 transform/opacity
- 月相等待位（2026-12-25 恢复，取代 2026-12-24 动效批次 A 的单点规则）：MoonSpinner 在首帧无轮次时出现，有轮次运行中时尾随在轮次列表之后出现，两分支互斥、同一时刻只出现一处；轮次状态行的品牌玻璃球平文行是品牌位、保持不动，月相不与之互换。月相本身不删、不换普通 Spinner，撤掉尾随那处会让运行中月相消失（2026-12-25 E2E 实证），不要再撤
- 「这一轮在不在跑」唯一事实源：账本 run 非终态派生（`resolveRunPresenceActive`），顶栏/轮次行/月相/停止按钮/发送↔停止/ContextMeter 同源，终答落账同一帧收口；`control.canStop` 只决定停止/注入可用性，不参与运行判定
- 阶段文案规矩：「阶段名」才配动画，「计数/工具名」不配整段重播。阶段只在四档切换时淡入淡出（等待确认 → 思考中 → 使用工具 → 生成回复）；「已完成 N 步」tabular-nums 静更；工具名 600ms 最小驻留，驻留期内多次变化合并为「正在执行 N 个步骤」不逐个点名（批次 C）

---

## 9. 可访问性（硬门槛）

上游在这方面是 Known Gap（未记录表单错误态、未提供深色卡片变体）。我们必须补齐：

- **WCAG 2.1 AA**：正文对比度 ≥ 4.5:1，大字 ≥ 3:1
- **键盘可达**：所有可交互元素有焦点环，顺序符合视觉顺序
- **reduced-motion**：见 §8.2
- **明暗双主题**：两套都必须是完整设计，不是"深色版反色"
- **触控目标（桌面指针优先，2026-12-22 定版）**：本产品是桌面工作台，细指针下热区下限 **28px**、高频控件 **32–36px**（与 §16 控件档位 xs 28 / sm 32 / default 40 / lg 44 对齐）；`@media (pointer: coarse)` 粗指针下关键热区统一放大到 **44px**（global.css `@layer base` 一条规则覆盖 button/tab/menuitem/option/select/input，checkbox/switch 放大伪元素命中区不涨本体）。旧「≥44×44」是移动口径，已废止
- **错误状态**：所有表单有明确的错误文案与视觉标记

---

## 10. 令牌引用方法论（采纳，最值钱的部分）

上游的 Iteration Guide 里最值得抄的不是具体数值，而是这套工作方法：

1. **一次只改一个组件**，直接引用它的 YAML key
2. **变体作为独立条目**（`-active` / `-focus` / `-2`），不挤在同一个定义里
3. **处处用 `{token.refs}`，绝不 inline hex**
4. 改组件时先确认它的 token 依赖，再动值

本项目对应落地：

- token 定义集中在 `ui/src/global.css`（`--chat-*` / `--zc-*` / `--color-*` / `--status-*`）
- 门禁脚本 `ui/scripts/check-design-tokens.mjs` 自动拦截 hex / 调色板 / 散写动效
- 白名单必须写明理由，不接受"临时这么写"

### 已知缺口章节惯例

本规范承认并记录未覆盖的部分（学上游的做法），而不是假装完整。

### 当前实测差距（2026-10-25 扫描）

| 维度 | 实测 | 规范要求 | 差距 |
|---|---|---|---|
| **字号刻度** | ✅ 已收敛 | 走 `text-ui-*` 刻度 | **已完成**：209 处任意值归并（11px→10/12、13/12/14/10/16/18px→对应刻度、15px→`--content-font-size`） |
| **负字距** | ✅ 已系统化 | 中文标题归零，拉丁/数字才 `-0.02em` | **2026-12-23 修订**：原统一 `tracking-[-0.02em]` 套雅黑中文粘连，全仓中文标题已归零、门禁拦截回潮，Logo/数字例外登记 |
| **Display 轨刻度** | ✅ 已建立 | 标题字号走 `text-display-*` | **已完成**：7 档（22/32/36/40/42/44/48px），10 处使用；与界面刻度分离，不随 `--ui-font-size` 缩放 |
| **单一强调色** | ✅ 已达成 | 唯一交互色 | 唯一源头是 `--color-action`；`--brand`/`--icon-blue`/`--accent-primary` 直接使用 **0 处** |
| **状态色误用** | ✅ 复查完成 | 状态色只表状态 | 5 处 danger hover 全为删除操作的危险态，**合法**；无 success 色误用 |
| **毛玻璃** | ✅ 已复核 | 只给真浮层 | 10 处均在浮层（dialog / 遮罩 / sticky / tooltip）。`AiChatSurface` 组件**无消费者**（死代码，未删） |
| **数字等宽** | 已在 PdfViewer / PptxRenderer / ActionView / Card 等落地 | 所有跳动数字 | 部分达标 |
| **表单错误态** | ✅ 已补全 | 必须有明确错误文案+视觉 | `ToolTaskDialog` 补上错误边框 + `aria-invalid`；登录页已有内联错误；`ModelAdmin` 用 toast（保存类操作，可接受） |

#### 字号归并决策记录（2026-10-25）

**决策**：11px 不增设新档，统一归并到 10 / 12px。按语义分流：

| 原值 | 归并到 | 判断依据 | 处数 |
|---|---|---|---|
| 11px + `uppercase` / `tracking-wider` / 计数徽章 | `text-ui-xs` (10px) | 大写小标签、角标，视觉上本就该更小 | 16 |
| 11px 其余（说明文字、弱元数据） | `text-ui-sm` (12px) | 可读性优先 | 34 |
| 13px / 12px / 14px / 10px / 16px / 18px | `text-ui-caption` / `-sm` / `-base` / `-xs` / `-lg` / `-xl` | 已有对应刻度，机械替换 | 183 |
| 12.5px / 10.5px / 9px | `text-ui-caption` / `text-ui-xs` | 就近归并 | 16 |
| **15px** | `text-[length:var(--content-font-size)]` | **不归入界面刻度**：这是阅读区正文字号，`--content-font-size` 是专门 token | 12 |
| 22–48px | **保留任意值** | 属 Display 轨（标题），`text-ui-*` 是界面字号刻度，不该管标题 | 11 |

**关键判断**：15px 不是"漏网的任意值"，而是 `--content-font-size: 15px` 这个专门 token 的硬编码副本。归入 `text-ui-*` 会破坏阅读区的独立字号体系。

### 剩余缺口

> 2026-12-18 全量审计（master 09e1229c2）新增，改造在 worktree `apple-ui-align`（分支 `feat/apple-ui-align`）分阶段推进，不直接改主仓库：
>
> - 多套 token 并行：`--chat-*` / `--color-*` / `--zc-*` / shadcn 别名同义不同值，业务代码任意值直引约 1500 处，待收敛到语义工具类唯一消费面（阶段 1）。
> - 主按钮双轨：近黑 `bg-primary` 与蓝色 `action` 并存；链接色仍有 Bootstrap 蓝残留（阶段 2）。
> - B 套工作台页标题 18px，违反 §1.1 工作区标题 32–36px（阶段 3）。
> - 工具 generic 兜底会露原始 JSON / 内部 ID；Browser 工具无专用渲染（阶段 5）。
> - 等宽字体栈无中文兜底，Windows 代码/JSON 中文可能落宋体（阶段 6）。
> - 暗色 token 为 GitHub 色且无运行时开关，三套触发机制并存（阶段 9 做完整暗色）。
>
> 2026-12-18 产品决策（覆盖旧口径）：品牌蓝换 Apple 风格（见 §12 修订）；侧边栏及其灰色不改；SOP 下线删除；登录页不改造；任务复盘并入侧栏壳；暗色做。

- 深色模式下部分工作区卡片缺少独立表层 token（复用浅色值）
- 表格的密集排版（`--p-table-cell-max`）未建立完整规范
- 图表配色属于数据编码，不在本规范范围（见 §11 豁免）


---

## 11. 豁免清单（不属于 UI 皮肤的用色）

门禁脚本按此清单跳过，新增豁免必须写理由：

| 范围 | 理由 |
|---|---|
| `assets/styles/github-markdown.css` | 已归化（2026-12-20 大一统）：变量名保留，值全指 `--apple-*`；上游主题升级时复核变量清单 |
| `lib/openui/` | 已归化：`--iui-*` 为组件 API 名保留，值全指 `--apple-*`；仅地图底图制图色为 JS 字面量，上游升级复核 theme.css |
| `components/DataChat/` | 已归化：色板改 HIG system colors，JS 字面量镜像 `--apple-system-*`，改色须两处同步 |
| `components/genui/GenUiModel3D.tsx` | 3D 查看器场景底色 |
| `lib/webElementPicker/` | 注入宿主页的脚本，不能依赖本应用 token |
| `lib/promptContexts/` | 发往 LLM 的提示词内容 |
| 品牌色映射（`WelcomeView` 平台图标等） | 品牌资产，有清单登记 |

> 注：AI热点公开站与运营后台（`pages/Hotspot/`、`styles/hotspot.css`）**不在豁免清单内**。自 2026-12-27 Apple Design 统一重构起，热点全站（含后台）与主工作台共用 `--apple-*` token、`@/lib/motion` 弹簧预设和 `check:tokens` / `check:debt` 门禁。

---

## 12. 适配决策记录

从上游 apple.com 设计分析中的取舍，以及理由。**后续改动前先读这张表。**

### ✅ 采纳

| 项 | 理由 |
|---|---|
| **排版双轨制**（Display 字距纪律 / Text 字距≈0） | 纯字体工艺，但负字距只适用于拉丁，中文标题归零（§1.1，2026-12-23） |
| **单一强调色纪律**（一个蓝管所有交互） | 直接压住"每个模块一个色"的常见病 |
| **无边框、靠表面色差分层** | 工作台同样受用，比一堆 1px 边框干净（但保留可交互边框，见 §3.2） |
| **`{token.refs}` 写法 + Known Gaps 章节** | 这套方法论比具体内容值钱 |
| **字重去掉中间态的随意性** | 阶梯要收敛，不能凭感觉选权重 |
| **数字等宽** | 上游用 `font-variant-numeric`，我们推广到所有跳动数字 |
| **8px 间距基准** | 与 CSS 变量对齐，避免魔法数 |
| **按压 `scale` 微反馈** | 系统级微交互，比位移更贴 |
| **明暗双主题完整性** | 上游是 Known Gap，我们当硬门槛 |

### ❌ 弃用

| 项 | 理由 |
|---|---|
| **整屏磁贴明暗交替** | 营销页独有的叙事结构，工作台需要稳定的内容平面 |
| **摄影优先、hero 图 eager load** | 工作台没有 hero 图 |
| **零阴影** | 会直接降低可用性——卡片、下拉、模态都需要层级提示 |
| **锁 1440px 内容宽** | 工作台要全宽，对话流要最大化阅读区 |
| **Never document hover** | **必须反着做**。工作台的核心就是状态可辨：hover 是"这可点"的主要信号，必须显式规范 |
| **SF Pro 专有字体栈** | 跨平台项目：SF 优先（苹果平台），Inter 承接非苹果平台拉丁字形，中文显式回退（见 §1.5） |
| **17px 正文 / weight 300** | 营销页的"阅读节奏"设定；工作台 14px 界面字体是信息密度的选择 |
| **`-0.374px` 字距照搬** | 针对 SF Pro 的调校，不适用于我们的字体 |
| ~~**Action Blue 原值**~~ | ~~我们有既定的 `--chat-accent` 品牌色~~ **2026-12-18 已推翻**：品牌蓝换 Apple 风格，以系统蓝 `#007AFF` 为基准派生 `--color-action*`（hover/soft/bd 同源），暗色对应 `#0A84FF` 方向；实施在阶段 2，届时同步改 §2 数值 |

### ⚠️ 保留但调整

| 项 | 上游 | 我们的调整 |
|---|---|---|
| 圆角数值 | 5/8/11/18px | 2/6/8/10-12/16/24px（按工作台密度重设） |
| 按压缩放 | `scale(0.95)` | 小按钮用 `scale(0.97)`，更克制 |
| 边框策略 | 零边框 | 保留"可交互性提示"边框（§3.2） |
| 毛玻璃 | 仅 sticky 栏 | 仅真浮层；结构面用实色（§4.2） |
| weight 500 | 明确禁止 | 限用于侧栏导航等常态强调（§1.3） |

---

## 13. 改设计前必读

1. 先读 §12 适配决策记录——你的"改进"可能正是被明确弃用的
2. 改颜色先查 `global.css` 是否已有 token，禁止新增近义 token
3. 改动效只能加/改 `src/lib/motion.ts` 的 `DURATION`/预设，并同步 global.css `--duration-*` 镜像（对账测试会拦漂移）
4. 跑 `pnpm check:tokens` 确认没有引入硬编码
5. 侧栏、主内容区等**结构面不要加半透明**（§4.2 有实测教训）
6. token 同作用域只定义一次：改值改原定义处，不要在文件尾再定义一遍靠顺序覆盖；
   `pnpm audit:css:check` 拦截同作用域重复定义（.dark / @media / @layer /
   @theme inline 是不同作用域，属有意覆盖）
7. 用户已认可的配色不要单独"优化"——除非你能说清解决了什么具体问题

---

## 14. 与其他规范来源的关系

项目历史上存在过两套外部设计依据，现已统一到本文件：

| 来源 | 状态 |
|---|---|
| `awesome-design-md/apple/DESIGN.md`（apple.com 营销页分析） | 已按 §12 取舍后吸收进本文件 |
| `D:\zcode\zcode\ZCode-main\DESIGN.md`（ZCode 设计系统） | 已落地为 `--zc-*` token 命名空间（见 `plans/017-zcode-design-refactor.md`），其**具体数值**继续生效，**原则层面**以本文件为准 |

`plans/017-zcode-design-refactor.md` 是已完成的历史执行记录，不是现行规范。遇到两者冲突时：

1. **token 数值** 以 `global.css` 实际定义为准
2. **设计原则** 以本文件为准
3. **历史理由** 查 `plans/017` 的「关键工程决策」章节


## 15. Apple Design unified layer (2026-12-20)

- Single source of truth: `--apple-*` semantic tokens in `ui/src/global.css`
  (da-yi-tong F-J, 2026-12-20). The `--chat-*` / `--zc-*` / Kimi `--color-*`
  value families and shadcn aliases are DELETED; all references resolve to
  `--apple-*` directly. Only Tailwind `@theme` `--color-*` utility
  registrations remain (framework namespace; values point at `--apple-*`),
  plus OpenUI `--iui-*` / github-markdown variable names as component APIs
  whose values likewise resolve to `--apple-*`.
- Hardcoded hex residual (174): token definitions themselves (79), JS palette
  mirrors of HIG system colors (chart/orb/picker), map cartography colors,
  test fixtures, comment examples. No component-level hex remains.
- Skeleton = Apple HIG semantic colors; surface = apple.com language
  (#1d1d1f label, #6e6e73 secondary, #86868b tertiary, #f5f5f7 grouped bg,
  hairline separators). Dark ladder #000 / #1c1c1e / #2c2c2e.
- One blue only: HIG #007aff (dark #0a84ff); #0066cc is hover derivation only.
- Radius tiers 5/8/11/14/18/22/26; two-layer shadows; material frost
  saturate(180%) blur(20px) only where layers overlap (popover/menu/dialog/
  toast/sidebar/composer).
- Motion: --ease-spring cubic-bezier(0.32,0.72,0,1) for summoned layers,
  --ease-out-quart for small moves, press scale(0.97) at 100ms.
  Reduced-motion / reduced-transparency / increased-contrast all handled.
- Former exemptions unified 2026-12-20: OpenUI values, DataChat palette
  (HIG system colors), github-markdown grays/syntax all resolve to --apple-*.
- MoonSpinner moon-phase emoji waiting state is a protected brand element:
  never delete or replace with a generic spinner.
- Duplicate token definitions cleaned 2026-12-21: global.css had 37
  same-scope re-definitions (radius/shadow/duration/ease/font-ui etc.
  defined in an old layer and again in the Apple layer, later value
  winning by order), plus 1 same-value redundancy in github-markdown.css
  (.markdown-body --fgColor-accent). Old definitions deleted, effective
  values unchanged;
  .dark / @media / @theme inline overrides kept as distinct scopes.
  audit-css-cascade.mjs now fails --check on any same-scope duplicate
  custom property across ui/src CSS, and on CSS parse errors (a comment
  containing "--chat-*/" used to close early, making global.css
  unparseable by PostCSS and silently dropping the light
  --apple-bg-elevated-2 definition; fixing it restores #ffffff). Font stack/package aligned per
  section 1.5 (Inter stays loaded for non-Apple platforms).

## 16. Shape & layout layer (2026-12-20, stages K-N)

- Container ladder (only these): reading 760 / composer 920 / content 1180 /
  workbench 1400 (`--container-*`). Page containers must use the ladder.
- Admin/management pages are open canvas: white ground, hairline-separated
  sections and list rows, grouped-gray rail; no card walls, no shadowed
  section boxes. Segmented tabs are pill track + white thumb.
- Radius ladder by role: dialog 22 / card 18 / popover-menu 14 / input 11 /
  chip 8 / pill 999. Nested corners concentric: inner = max(6, outer - padding).
  Shadowed cards carry no extra ring/border (contrast-more excepted).
- Material lives in the ui components (`.apple-material-menu/popover/toast`
  classes in global.css), never in data-slot patch selectors.
- Control sizes: button/input/select default 40px, sm 32, xs 28, lg 44;
  all pill buttons. Menu rows 8px radius, 6px vertical padding.
  Desktop-pointer-first hit areas (section 9): 28px floor, 32-36px for
  high-frequency controls; pointer:coarse bumps key targets to 44px
  via one @layer base rule in global.css.
- Summoned layers enter with interruptible spring transition
  (`@starting-style` + `.apple-layer-enter`/`.apple-dialog-enter`), anchored
  transform-origin; exit is a short animate-out for Radix Presence.
  Three signals cover all material surfaces: reduced-motion keeps
  --duration-reduced (120ms) opacity only, reduced-transparency falls
  back to solid elevated bg,
  contrast-more deepens separators and borders cards.
- Typography: font-optical-sizing auto; zh line-height 1.7 / en 1.55;
  `text-ui-xs`(10px) only for badges/shortcuts/corner labels — metadata is
  `text-ui-sm`(12px) + label-2, section heads `text-ui-caption`/600.
  ui primitives use `text-ui-*` only (native Tailwind sizes banned by
  check:tokens); radius by role per ladder above (card 18, dialog 22, chip 8).
  page title 32/600/letter-spacing 0 for zh (-0.02em Latin logo/numeric only), section title 17/600.
- `--apple-label-3` (#86868b, ~3.5:1 on white) is for >=14px or decorative
  text only; small meta/hint text uses `--apple-label-2`.
- Auth page uses main `components/ui` button/input/label; Liquid Glass is
  background material only, radius ladder is global.
- Component skins are co-located per cluster (Dialogue markdown/thinking/
  attention-cards/tool-rows, ChatView workspace-composer, motion-utilities)
  in `@layer skin` with `cute-*` class names (migrated 2026-12-21 from the
  former `global-legacy.css` kimi/zcode pipe, now deleted); shape values
  follow the ladders above. Chart/canvas colors read
  `--apple-*` via `lib/appleTokens.ts`.

## 17. ChatView running state (2026-12-21)

- Tool rows are a hairline list layer, never cards: status is triple-coded
  (shape + color + human word) — running accent dot pulse, approval
  (`pendingApproval`, frontend-mapped, protocol unchanged) orange pause,
  ok green check, error red triangle + word, suspended gray minus.
  Summary name is `--apple-label` 500, object `--apple-label-2`;
  label-3 is decorative only (section 16 contrast rule).
- Disclosure chevrons always visible at 45% (hover/focus/open 100%);
  press scale(0.97) + focus ring. Expand uses interruptible grid-row
  spring transition; entrance is spring translateY(4px)+fade, deduped.
- Expanded IO is a code surface, not a card: hairline, grouped weak
  fill, 11px radius, no shadow, inner code 8px concentric. Params /
  result / error / raw sections have copy buttons; param keys use human
  labels with raw key demoted; error red mixes danger with label.
- Thinking sits below body, above background (label/label-2 mix, 400);
  shimmer uses `--apple-sweep-*`; streaming rail takes accent border;
  body selectable, click does not collapse; auto-collapse unchanged.
  MoonSpinner unchanged.
- Glass only where layers overlap: back-to-bottom pill, approval dock.
  Stop is 36px danger-soft, press 0.97. Three signals cover running
  surfaces (gentle reduced-motion, solid pill, contrast borders).

## 18. 口径收敛定版 (2026-12-22, UIUX batch 5)

- **Hit areas, desktop-pointer-first**: fine pointer floor 28px,
  high-frequency 32-36px (section 16 ladder xs 28 / sm 32 / default 40 /
  lg 44); `@media (pointer: coarse)` raises key targets (button / tab /
  menuitem / option / select / input, vertical separators) to 44px via
  one rule in global.css `@layer base`; checkbox/switch grow their
  pseudo-element hit area instead of the visual body. The old section 9
  ">=44x44" mobile rule is retired.
- **Motion durations, one source of truth**: `ui/src/lib/motion.ts`
  `DURATION` owns every value; global.css `--duration-*` is a verbatim
  mirror for CSS, reconciled item-by-item by
  `ui/src/lib/motionContract.test.ts`. No scattered durations: no
  `duration-<number>` Tailwind steps, no bare ms in CSS transitions,
  no inline `transition={{ duration: … }}`. Registered exceptions:
  digit-roll preset (still in motion.ts), ContextMeter segment morph
  820ms (data shape change), MoonSpinner frames (protected, untouched).
- **Reduced motion, one duration**: `--duration-reduced` /
  `DURATION.reduced` = 120ms everywhere; color/border/shadow transitions
  stop, only opacity fades; root `MotionConfig reducedMotion="user"`
  kills JS transform/layout motion, `useEnterTransition`/`useSpring`
  converge the remaining opacity duration and zero stagger delays;
  loops (pulse/blink/digit roll) stop or render static.
- **Global feedback layer**: focus ring, button transitions and press
  scale live in `@layer base` so Tailwind utilities and component
  classes always win. **Focus ring has one definition** `--focus-ring`
  (3px, `--focus-ring-color`); `--apple-ring` / `--p-focus-ring` /
  `--shadow-glow` are aliases. Destructive/invalid focus rings and the
  file-tree inset ring (same color token) are the semantic exceptions;
  OpenUI `--iui-*` and github-markdown keep their component-API names
  per section 11.

## 19. 对外产品展示页（2026-12-23）

适用范围：`ui/src/pages/Product/`、`ui/public/images/cute-wave.webp`、`night-ride.webp`、`petal.webp`。本层只服务对外产品首页，不改变工作台内部的克制规范。

- **入口与边界**：`/product` 始终可看；未登录且无查询参数/锚点的 `/` 渲染展示页，已登录用户仍直达工作台，带 `?view=` 或 hash 的 `/` 继续进入登录/工作台链路（`shouldShowProductHome`）。完整业务、回放与文件预览仍由工作台承担。
- **视觉语言**：首屏纯白、分区 `--apple-bg-grouped` 浅灰、协作章节深色，交互色只使用 `--apple-accent` 系统蓝；展示标题最大 `6.5rem`，中文标题字距保持 0，正文与控件沿用既有语义 token。样式全部锁在 `.product` 作用域与 `@layer skin`，不新增全局皮肤。
- **主视觉与转场**：首屏使用玻璃品牌球与流光丝带（`cute-wave.webp`）建立识别；桌面端向下滚动时，品牌球沿对角线缩小并并入顶部 Cute Logo，光带淡出，工作台从下方接续，不留空白段。该飞行只在 `min-width: 821px`、`min-height: 760px` 且未开启减少动态效果时启用；手机和 reduced-motion 直接呈现静态主视觉，内容完整可读。
- **任务演示**：`TaskDemo` 用固定视口的分段滚动展示「阅读访谈 → 提炼需求 → 生成提案」，也可通过阶段按钮直接跳转；每阶段有独立文档预览，不连接真实模型或真实文件。演示数据统一使用城市夜骑案例，并标注「任务演示」。
- **智能体协作**：`Team` 用深色背景、发光品牌球、三条细连接线和节点切换表达分工；连接线只做一次生长动画，切换节点仅改变高亮与说明，不做持续背景运动。
- **作品与真实案例**：`Showcase` 以类型胶囊切换图像创作、数据分析、深度研究、办公创作四类示例，画面标注「示例作品」；切换由按钮驱动，不使用自动轮播。示例作品不冒充真实案例，下方入口指向站内 `/featured-conversations` 精选回放。
- **响应式与无障碍**：820px 以下导航收成菜单，按钮展开并可由 Escape 关闭；菜单跳转关闭后滚动到目标章节。阶段、作品类型与智能体按钮使用 `aria-pressed`，预览区使用 `aria-live`，入口与移动菜单可键盘操作，手机横向溢出保持为 0。动画参数来自 `src/lib/motion.ts`、`--duration-*` 与 `--ease-out`，减少动态效果下停用位移与滚动联动。
- **保护测试**：`ui/src/pages/Product/Product.test.tsx` 保护首屏与分区文案、示例阶段/类型、登录/已登录入口；`ui/src/router/routes.test.ts` 保护匿名首页判定边界。

## 20. 工作台首屏加载与导航手感（2026-12-27）

适用范围：`ui/src/router/index.tsx`、`ui/src/components/ui/skeleton.tsx`、`ui/src/pages/Home/`、`ui/src/lib/openui/lucide-icon-set.ts`。

- **懒加载兜底**：工作台与调试路由用 `WorkspaceShellSkeleton`（侧栏 + 顶栏 + 内容同构骨架）托底；公开页（`/product`、登录注册、精选回放、Hotspot 阅读站及其管理台）用 `PublicRouteFallback`。两者都不再渲染整页居中的品牌加载球，避免首屏先白屏、再被模糊球占满。
- **冷加载预算**：OpenUI 卡片的图标改为项目内静态表 `lucide-icon-set.ts`（`vite.config.ts` 把 `lucide-react/dynamicIconImports.mjs` 指到这里），不再展开 lucide 的 1700+ 动态 import。实测冷打开 `/?view=capabilities`：模块请求 3952 → 1159，就绪耗时约 5–54s → 1.9s。新增图标时只要往这张表加一条；未收录的由 OpenUI 的 `circle-dot` 兜底。
- **品牌玻璃球**：`AnimatedOrb` 只保留一层 `.cute-glass-orb`（复用 `/images/cute-wave.webp` 裁切），静态玻璃质感 + hover 1.04 微放大；去掉 5 层 blur 圆点、hue 旋转、5 条无限环绕与呼吸循环。`.orb-intro` / `.text-blur-intro` 的首次进场保留。
- **欢迎页标题**：`KeyboardTypewriter` 由逐字打字/回删改为整句交叉淡入（`DURATION.base` + `EASE_OUT`，y 位移 6px）；`holdMs` 默认 8s；reduced-motion 直接静态展示首句。
- **推荐分类胶囊**：桌面端 `min-w-full` 居中；溢出时左右各 18px 渐隐（`.cute-category-scroll`，由 `ResizeObserver` 判定是否溢出），点击任意胶囊平滑滚到可视区中间，reduced-motion 用 `auto`。


## 21. AI热点 Apple Design 统一（2026-12-27）

适用范围：`ui/src/pages/Hotspot/`（公开站、Agent 接入页、运营后台）与 `ui/src/styles/hotspot.css`。本节取代 2026-12-26「1:1 复刻 AIHOT」的旧平行皮肤方案。

### 根因与决策

旧方案在 `.hotspot-scope` 内重定义 `--color-accent` / `--color-surface` / `--color-sidebar` / `--color-line` 试图覆盖主站，但 Tailwind v4 `@theme inline` 直接把 `--apple-fill-2`、`--apple-sidebar` 编译进 `.bg-accent` / `.bg-sidebar`，导致覆盖失效、暗色侧栏变白、「AI 评分」胶囊空白、详情页「AI 导读」几乎隐形。旧方案还通过门禁豁免把这套有缺陷的平行 token 保护起来。

本次重构按产品整体判断彻底拆除平行系统，**只保留一个 Apple 语义底座**：

| 维度 | 新标准 |
|---|---|
| 色彩真相源 | 全部消费全局 `--apple-*`（`--apple-accent` 系统蓝为唯一交互强调色；卡片用 `--apple-bg-elevated`、分组画布用 `--apple-bg-grouped`）。禁止 `--color-accent` 同名覆盖，禁止暖纸色/青绿/砖红平行色板 |
| 明暗主题 | 统一走 `lib/theme.ts`（`html.dark` + localStorage `cute:theme`），切换时走 View Transitions 250ms 交叉过渡；删除 `data-hotspot-theme` 与旧 `hotspot:theme` 读取兼容。侧栏主题按钮为三态 spring segmented control（浅色/跟随系统/深色），支持系统跟随 |
| Token 类映射 | 交互蓝用 `text-action` / `bg-action` / `bg-action-soft`；表面用 `bg-card` / `bg-background-alt` / `bg-fill-2`；文字用 `text-foreground` / `text-foreground-subtle`；状态色用 `danger` / `warning` / `success` 语义类。圆角统一 `rounded-sm(8)` / `rounded-md(11)` / `rounded-lg(14)` / `rounded-xl(18)` 与胶囊 `rounded-full` |
| 字体与排印 | 沿用 `--font-ui`（SF 优先、Inter 承接、中文显式回退），阅读字体 serif 只作用在 `.prose` 正文；中文标题字距一律为 0，去掉报纸式 0.3em 宽字距 kicker；字号走 `text-ui-*` 与 `text-display-*`，删除旧的 `text-ui-micro-*` / `text-ui-body-*` / `text-ui-title-*` 等 50 余个平行字号 token；分数、时间、热度数字一律 `tabular-nums` |
| 材质与毛玻璃 | 只给真浮层与悬浮 chrome：侧栏 `.hotspot-sidebar-material`、底部 TabBar/顶栏 `.hotspot-material`、Spotlight 搜索与 More 弹层 `.hotspot-popover-material`、iOS Sheet 与卡片 `bg-card` + `--apple-shadow-card`。支持 `prefers-reduced-transparency` 与 `prefers-contrast` 降级 |
| 动效唯一来源 | 弹簧预设只从 `@/lib/motion` 取（`SPRING_SOFT` 侧栏选中胶囊与 `PillTabs` `layoutId`、`SPRING_GENTLE` 面板/Sheet 进场、`DURATION_QUICK` 纯透明度/遮罩）；`PillTabs` 旧的手写 WAAPI 240ms 滑块动画删除；所有浮层/Sheet/菜单由 `AnimatePresence` 托管，退出动画真正播放且可中途打断反向 |
| 交互模式 | 桌面 `⌘K` / `Ctrl+K` 与侧栏/页头搜索框统一唤起 Spotlight 毛玻璃面板（手机为全屏弹簧搜索页）；底部 `Sheet` 支持手柄 `useDragControls` 1:1 跟手拖拽、超阈值/速度关闭与橡皮筋回弹；下拉菜单以触发器为 `transform-origin` 做缩放展开；全局 `MotionConfig reducedMotion="user"` + CSS reduced-motion 双兜底 |
| 布局与信息架构 | 桌面侧栏 224px（中屏图标栏 80px），宽屏首页 `hs-side`（≥1176px）为左时间线 + 右 300px 吸顶「当前热点」双栏；文章阅读页不渲染侧栏，减少阅读干扰 |
| 自动化门禁 | `pages/Hotspot/` 与 `styles/hotspot.css` 从 `check-design-tokens.mjs`、`check-ui-debt.mjs` 的 `SKIP_PATH` 中移除，`rounded-3xl` 豁免清空；`nativeTitle` 计数口径修正为只统计小写 DOM 标签（不误伤组件 `title` prop），基线收紧到 12 |

