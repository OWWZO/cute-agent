---
title: Cute Agent 工作站设计规范
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2027-01-01
verified_commit: 0762a783b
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
>
> 第三来源：Kubai「Vibe Design Tips」37 条 tip 与 2 条笔记（kubai-design-tips 2026.12.29），
> 逐条裁决后沉淀为 §22，补组件行为、状态处理与症状查法层；与 §0–21 冲突时地基赢。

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

**禁止**散写：`duration-[160ms]`、`duration-200`（Tailwind 内置档位不在刻度上）、私造 `cubic-bezier(...)`（CSS/WAAPI/内联字符串/Tailwind 任意值全形态）、`transition={{ duration: 0.18 }}`、CSS 裸毫秒/秒（含 calc 交错步进）、字符串/模板字面量裸时长与交错步进（如 `` `transform 160ms …` ``、`` `${i * 40}ms` ``）。门禁 `pnpm check:tokens` 全部拦截（2026-12-24 动效批次 E 扩围，存量清零后硬失败，基线只降不升）；数据驱动的 `${delayMs}ms` / `${DURATION.base}s` 不含字面数字不拦。登记特例：ContextMeter 数字滚动预设（`DIGIT_ROLL_TRANSITION`，仍在 motion.ts）、ContextMeter 分段占比 morph（`DURATION.morph`/`--duration-morph` 820ms 数据形变）、MoonSpinner 帧动画、AnimatedOrb 品牌球循环（chat-shell.css，门禁 ALLOW 登记）、hotspot reduced 熔断 0.01ms。交错步进走 `--stagger-step`（28ms）/`--stagger-step-wide`（60ms）或 `staggerDelay()`，spinner/blink 节奏走 `--loop-spin`/`SPIN_LOOP_MS`（1s）。

#### 六个语义角色（2026-12-24 动效审计定版，批次 A–E 落地）

时长刻度按用途/频率归入六角色，新动效先选角色再选刻度，不新发明曲线：

| 语义角色 | 刻度 | 用在哪里 | 频率与打断规则 |
|---|---|---|---|
| 即时反馈（0–100ms） | `press` 100 或瞬时 | 按压、悬停底色 | 高频操作；只动 transform/底色。非 button 的 `[role=button]`/`[role=tab]` 带 `transition-colors` 时按压过渡同样补回（motion-utilities.css） |
| 微交互（140–160ms） | `fast`/`feedback`/`tooltip` | 图标互换、对勾、Tooltip、行状态色、diff 高亮落定 | 可连续触发，后一次覆盖前一次，不用 keyframes 重播 |
| 召唤层进出（180–220ms，退出 150ms） | `quick`/`dropdown` 进、`layerExit` 出、`EASE_SPRING` | Popover、菜单、命令面板、轻量浮层 | transform-origin 锚触发器，退出收回触发器；键盘召唤可只淡入 |
| 布局与展开（220–320ms） | `dropdown`/`panel` + `proportionalExpandDurationMs` | Collapsible、面板高度、Composer dock | 只用一条 WAAPI/transition 路径；按剩余距离算时长；折叠内容流式长高不启动动画 |
| 视图与面板切换（250–320ms，关闭 220ms） | `theme`、`panel`/`panelClose` | 主题切换、移动端抽屉、工作区面板 | 同视图切 tab 不整树重挂，保滚动与内部状态 |
| 品牌与特殊状态（各自保留） | MoonSpinner 帧动画、`morph` 820、首次入场 `intro` 500、AnimatedOrb 循环 | 月相等待、数据占比形变、首屏一次视觉 | 只播一次或只在唯一位置播，不再叠加其他循环动画 |

### 8.2 减少动态效果

三层兜底，缺一不可：①根部 `MotionConfig reducedMotion="user"`（`App.tsx`）统一停掉所有 motion 组件的 transform/layout 位移，只留 opacity；②`useEnterTransition()` / `useSpring()` / `useMotionConfig()` 把保留下来的 opacity 时长收敛到唯一 reduced 档 `DURATION.reduced` = `--duration-reduced` = 120ms，交错延迟归零；③纯 CSS 场景用 `prefers-reduced-motion` 媒体查询，颜色/边框/阴影过渡停掉、只留 120ms opacity。无限循环（脉冲/闪烁/数字滚动）在 reduced 下必须停掉或静态呈现，**不允许**只把动画隐藏但保留循环。

加载态同样遵守这条：`.cute-spinner` 与 Tailwind `animate-spin` 在 reduced 下停转，只保留静态图标 + 文案；加载反馈由骨架屏（`.cute-skeleton` 静态底色）承担，不再用无限旋转表达「正在工作」。

### 8.3 动画预算

- 只动 composite 属性（`transform` / `opacity`），避免 layout/paint
- 高密度控件（tab、列表项）**不加**弹簧延迟——那会让操作显得拖沓
- 同屏同时运动的元素不超过 2 组
- 运行态声部分工（2026-12-28 定版，2026-12-30 动效计划同步）：执行中唯一月球为状态行 MoonLoader 黑白五状态（等待/思考/工具/回复/终态勾叉），首轮未出现时 MoonSpinner 包装月球等待，两分支互斥、同一时刻只出现一处；欢迎页保留彩色 AnimatedOrb 品牌位，执行页不恢复彩球、不在列表尾部加第二颗月球。终态有限动画画完退出调度，减弱动态静态终帧。阶段文案 600ms 最小驻留，ContextMeter 角标不翻滚（tabular-nums 静更），侧栏运行点静态状态色，顶栏静态状态点。
- 月相等待位：MoonSpinner 首帧无轮次出现，有轮次后状态行 MoonLoader 接管，同一时刻只一处；月相不删、不换普通 Spinner。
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

项目历史上存在过三套外部设计依据，现已统一到本文件：

| 来源 | 状态 |
|---|---|
| `awesome-design-md/apple/DESIGN.md`（apple.com 营销页分析） | 已按 §12 取舍后吸收进本文件 |
| `D:\zcode\zcode\ZCode-main\DESIGN.md`（ZCode 设计系统） | 已落地为 `--zc-*` token 命名空间（见 `plans/017-zcode-design-refactor.md`），其**具体数值**继续生效，**原则层面**以本文件为准 |
| Kubai「Vibe Design Tips」（vibedesign.tips，kubai-design-tips 2026.12.29） | 37 条 tip + 2 条笔记逐条裁决后沉淀为 §22（组件/状态/症状层）；原文全文不在仓库，数值与裁决以 §22 登记为准，demo 链接见 §22.9 |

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
- Radius tiers 4/8/12/16/20/24/28; two-layer shadows; material frost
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
- Radius ladder by role: dialog 24 / card 20 / popover-menu 16 / input 12 /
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
  check:tokens); radius by role per ladder above (card 20, dialog 24, chip 8).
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

- **入口与边界**：展示页暂不启用，组件保留原地不删；`/` 直接进入登录/工作台链路，`/product` 重定向回 `/`。恢复时重新挂载路由并恢复匿名访客分流。完整业务、回放与文件预览仍由工作台承担。
- **视觉语言**：首屏纯白、分区 `--apple-bg-grouped` 浅灰、协作章节深色，交互色只使用 `--apple-accent` 系统蓝；展示标题最大 `6.5rem`，中文标题字距保持 0，正文与控件沿用既有语义 token。样式全部锁在 `.product` 作用域与 `@layer skin`，不新增全局皮肤。
- **主视觉与转场**：首屏使用玻璃品牌球与流光丝带（`cute-wave.webp`）建立识别；桌面端向下滚动时，品牌球沿对角线缩小并并入顶部 Cute Logo，光带淡出，工作台从下方接续，不留空白段。该飞行只在 `min-width: 821px`、`min-height: 760px` 且未开启减少动态效果时启用；手机和 reduced-motion 直接呈现静态主视觉，内容完整可读。
- **任务演示**：`TaskDemo` 用固定视口的分段滚动展示「阅读访谈 → 提炼需求 → 生成提案」，也可通过阶段按钮直接跳转；每阶段有独立文档预览，不连接真实模型或真实文件。演示数据统一使用城市夜骑案例，并标注「任务演示」。
- **智能体协作**：`Team` 用深色背景、发光品牌球、三条细连接线和节点切换表达分工；连接线只做一次生长动画，切换节点仅改变高亮与说明，不做持续背景运动。
- **作品与真实案例**：`Showcase` 以类型胶囊切换图像创作、数据分析、深度研究、办公创作四类示例，画面标注「示例作品」；切换由按钮驱动，不使用自动轮播。示例作品不冒充真实案例，下方入口指向站内 `/featured-conversations` 精选回放。
- **响应式与无障碍**：820px 以下导航收成菜单，按钮展开并可由 Escape 关闭；菜单跳转关闭后滚动到目标章节。阶段、作品类型与智能体按钮使用 `aria-pressed`，预览区使用 `aria-live`，入口与移动菜单可键盘操作，手机横向溢出保持为 0。动画参数来自 `src/lib/motion.ts`、`--duration-*` 与 `--ease-out`，减少动态效果下停用位移与滚动联动。
- **保护测试**：`ui/src/pages/Product/Product.test.tsx` 保护首屏与分区文案、示例阶段/类型、登录/已登录入口，展示页停用期间继续保留。

## 20. 工作台首屏加载与导航手感（2026-12-27）

适用范围：`ui/src/router/index.tsx`、`ui/src/components/ui/skeleton.tsx`、`ui/src/pages/Home/`、`ui/src/lib/openui/lucide-icon-set.ts`。

- **懒加载兜底**：工作台与调试路由用 `WorkspaceShellSkeleton`（侧栏 + 顶栏 + 内容同构骨架）托底；公开页（登录注册、精选回放、Hotspot 阅读站及其管理台）用 `PublicRouteFallback`。两者都不再渲染整页居中的品牌加载球，避免首屏先白屏、再被模糊球占满。
- **冷加载预算**：OpenUI 卡片的图标改为项目内静态表 `lucide-icon-set.ts`（`vite.config.ts` 把 `lucide-react/dynamicIconImports.mjs` 指到这里），不再展开 lucide 的 1700+ 动态 import。实测冷打开 `/?view=capabilities`：模块请求 3952 → 1159，就绪耗时约 5–54s → 1.9s。新增图标时只要往这张表加一条；未收录的由 OpenUI 的 `circle-dot` 兜底。
- **推荐分类胶囊**：桌面端 `min-w-full` 居中；溢出时左右各 18px 渐隐（`.cute-category-scroll`，由 `ResizeObserver` 判定是否溢出），点击任意胶囊平滑滚到可视区中间，reduced-motion 用 `auto`。


## 21. AI热点 Apple Design 统一（2026-12-27）

适用范围：`ui/src/pages/Hotspot/`（公开站、Agent 接入页、运营后台）与 `ui/src/styles/hotspot.css`。本节取代 2026-12-26「1:1 复刻 AIHOT」的旧平行皮肤方案。

### 根因与决策

旧方案在 `.hotspot-scope` 内重定义 `--color-accent` / `--color-surface` / `--color-sidebar` / `--color-line` 试图覆盖主站，但 Tailwind v4 `@theme inline` 直接把 `--apple-fill-2`、`--apple-sidebar` 编译进 `.bg-accent` / `.bg-sidebar`，导致覆盖失效、暗色侧栏变白、「AI 评分」胶囊空白、详情页「AI 导读」几乎隐形。旧方案还通过门禁豁免把这套有缺陷的平行 token 保护起来。

本次重构按产品整体判断彻底拆除平行系统，**只保留一个 Apple 语义底座**：

| 维度 | 新标准 |
|---|---|
| 色彩真相源 | 全部消费全局 `--apple-*`（`--apple-accent` 系统蓝为唯一交互强调色；卡片用 `--apple-bg-elevated`、分组画布用 `--apple-bg-grouped`）。禁止 `--color-accent` 同名覆盖，禁止暖纸色/青绿/砖红平行色板 |
| 明暗主题 | 统一走 `lib/theme.ts`（`html.dark` + localStorage `cute:theme`），切换时走 View Transitions 250ms 交叉过渡；删除 `data-hotspot-theme` 与旧 `hotspot:theme` 读写兼容。侧栏主题按钮为三态 spring segmented control（浅色/跟随系统/深色），支持系统跟随 |
| Token 类映射 | 交互蓝用 `text-action` / `bg-action` / `bg-action-soft`；表面用 `bg-card` / `bg-background-alt` / `bg-fill-2`；文字用 `text-foreground` / `text-foreground-subtle`；状态色用 `danger` / `warning` / `success` 语义类。圆角统一 `rounded-sm(8)` / `rounded-md(12)` / `rounded-lg(16)` / `rounded-xl(20)` 与胶囊 `rounded-full` |
| 字体与排印 | 沿用 `--font-ui`（SF 优先、Inter 承接、中文显式回退），阅读字体 serif 只作用在 `.prose` 正文；中文标题字距一律为 0，去掉报纸式 0.3em 宽字距 kicker；字号走 `text-ui-*` 与 `text-display-*`，删除旧的 `text-ui-micro-*` / `text-ui-body-*` / `text-ui-title-*` 等 50 余个平行字号 token；分数、时间、热度数字一律 `tabular-nums` |
| 材质与毛玻璃 | 只给真浮层与悬浮 chrome：侧栏 `.hotspot-sidebar-material`、底部 TabBar/顶栏 `.hotspot-material`、Spotlight 搜索与 More 弹层 `.hotspot-popover-material`、iOS Sheet 与卡片 `bg-card` + `--apple-shadow-card`。支持 `prefers-reduced-transparency` 与 `prefers-contrast` 降级 |
| 动效唯一来源 | 弹簧预设只从 `@/lib/motion` 取（`SPRING_SOFT` 侧栏选中胶囊与 `PillTabs` `layoutId`、`SPRING_GENTLE` 面板/Sheet 进场、`DURATION_QUICK` 纯透明度/遮罩）；`PillTabs` 旧的手写 WAAPI 240ms 滑块动画删除；所有浮层/Sheet/菜单由 `AnimatePresence` 托管，退出动画真正播放且可中途打断反向 |
| 交互模式 | 桌面 `⌘K` / `Ctrl+K` 与侧栏/页头搜索框统一唤起 Spotlight 毛玻璃面板（手机为全屏弹簧搜索页）；底部 `Sheet` 支持手柄 `useDragControls` 1:1 跟手拖拽、超阈值/速度关闭与橡皮筋回弹；下拉菜单以触发器为 `transform-origin` 做缩放展开；全局 `MotionConfig reducedMotion="user"` + CSS reduced-motion 双兜底 |
| 布局与信息架构 | 桌面侧栏 224px（中屏图标栏 80px），宽屏首页 `hs-side`（≥1176px）为左时间线 + 右 300px 吸顶「当前热点」双栏；文章阅读页不渲染侧栏，减少阅读干扰 |
| 回工作台入口 | 桌面侧栏底部常驻「返回工作台」→ `ROUTES.HOME`（中屏图标栏同位置放图标）；手机端底部 TabBar 常驻「工作台」→ `ROUTES.HOME`，且「我的」页首行也放「返回工作台」。路径直达 `/`，不做 `history.go(-1)`，避免从外部链接进入时退回站外或反复浏览历史；文章详情页 TabBar 隐藏，但侧栏/「我的」入口仍在 |
| 自动化门禁 | `pages/Hotspot/` 与 `styles/hotspot.css` 从 `check-design-tokens.mjs`、`check-ui-debt.mjs` 的 `SKIP_PATH` 中移除，`rounded-3xl` 豁免清空；`nativeTitle` 计数口径修正为只统计小写 DOM 标签（不误伤组件 `title` prop），基线收紧到 12 |


---

## 22. Vibe Design Tips 沉淀层（2026-01-01，kubai-design-tips 2026.12.29）

> 本节沉淀 Kubai「Vibe Design Tips」系列（vibedesign.tips）37 条编号 tip 与 2 条笔记的规则、数值与禁忌，按 cute 工作台立场逐条裁决后写入。它补的是 §0–21 较少覆盖的**组件行为、状态处理与症状查法**层：某个具体地方不舒服时，查哪条、改成什么、怎么验收。每条标注编号，索引与 demo 链接见 §22.9；原文全文不在仓库内，数值以本节登记为准。

### 22.0 来源、地位与冲突裁决总则

**地位。** §0–21、`ui/src/global.css` 的 `--apple-*` 语义 token、`ui/src/lib/motion.ts`的 `DURATION` 与弹簧预设是地基；本节是沉淀层，只补组件/状态/症状层，不另起体系。冲突时**地基赢**：本节数值一律是默认值，落地时映射到现有 token 与刻度，不新增近义 token、不散写裸值。§0 立场（让信息更难读、状态更难辨、操作更难找的美感不采用）对本节全部条目有否决权。

**裁决总则（逐条适用，不再重复论证）：**

1. **颜色**：单蓝 `--apple-accent #007AFF`（暗 `#0A84FF`）管全部交互，状态色只表状态。原 tip 的多色调色板在工作台与热点站一律收敛为品牌蓝同色阶；多色只许出现在欢迎页品牌球既有语境与对外产品展示页，且不承担交互语义。裸 hex/rgba 必须吸附 `--apple-*`。
2. **材质**：结构面（侧栏、主区、卡片）实色，毛玻璃只给真浮层与压媒体面（§4.2、§15）。折射、色散、背景采样自适应、用户可调色调不进工作台。
3. **曲线**：不新增曲线 token。kubai 的角色划分映射现有 `EASE_OUT`、`--ease-spring cubic-bezier(0.32,0.72,0,1)` 与`SPRING_SOFT/SNAPPY/GENTLE`；禁止在组件里私造 `cubic-bezier(...)`（§8.1 门禁口径不变）。确需新曲线，先在`motion.ts`登记角色并同步 CSS 镜像，再全站使用。
4. **时长**：`DURATION` 刻度赢——press 100 / fast 140 / layerExit 150 /feedback·tooltip 160 / quick 180 / base 200 /dropdown 220 / message 260 /panel 320 / modal 380 / intro 500 / reduced 120 / theme 250 / digit 300 /morph 820 （ms）。kubai 更长的时长（菜单 360、点击预览约 540、loader morph 520、数字 380–1200、删除 1.2–2s）只登记给欢迎页/展示页/报告档，且必须进 `motion.ts`命名登记，不散写。退场短于入场这一原则保留，数值归刻度。
5. **reduced-motion**：全节统一 `reduced(120)`，只留 opacity；位移、缩放、挤压、stagger、回弹、循环一律去掉（§8.2）。原 tip 的 150ms 淡化与带位移降级不采用。
6. **品牌保护**：月相 MoonSpinner/MoonLoader 不删、不换普通 spinner、不被玫瑰曲线、点阵或其它 loader 图形替换；欢迎页彩色 AnimatedOrb 保留，执行面不恢复彩球（§8.3）。
7. **审批**：审批期间保持原审批界面、不许插话。队列入口仅 Working 阶段开放，审批期关闭；Toast 在审批期间排队，审批结束再出（层级顺序见 §22.4）。
8. **刷新恢复**：刷新回来首帧即已渲染界面、无缝续流；禁止「正在恢复」占位、禁止借转场之名重播入场。骨架只适用于无缓存冷启动（见 017 裁决）。
9. **调参面板**：原 tip 的实时滑杆面板只许开发环境，写组件实际读的同一组 token；生产构建一律不出现，选定值写死为token/具名常量并注释来源 tip 编号。
10. **效果准入**：12 条 effect 默认不进工作台与热点站，按 §22.7 四面准入表执行；024 生图等待以等待反馈身份破例，且只破例到收敛版。

**适用级别（§22.9 索引逐条标注）：**

| 级别 | 含义 |
|---|---|
| A 默认采纳 | 工作台默认执行，审查时逐项核对 |
| B 按需采纳 | 产品有此组件/场景才用，无此场景不硬造 |
| C 仅展示面 | 只许欢迎页/产品展示页（及表中注明的公开面），工作台禁用 |
| D 只借机制 | 材质或形态不进，只吸收其行为机制与数值纪律 |

### 22.1 总原则与工作方法

**规则与效果之分。** 27 条 rule 是判断：大多数产品都需要，UI 审查时逐条对照信号检查。12 条 effect 是外观选择：产品有合适位置或用户点名才建议，没有位置就不塞，更不许为了用效果而改造信息结构。

**三种工作方式（Agent 做前端优化时按此走）：**

- **症状匹配**：用户只描述症状（「数字一变旁边的字就晃」「弹窗被挡住」「悬停提示太慢」）时，先把请求复述为「什么元素、发生什么、何时发生」，再按 §22.9 索引与各条覆盖面按意思匹配，通常取 1–3 条。不要按标题猜：下拉被裁切、下拉从错角打开、下拉本该是分段控件，是三条不同的 tip（026 / 弹出层原点 / 020）。只做命中该症状的段落，不顺手做整条 tip 的全产品巡查。查不到覆盖时明说无 tip 覆盖，再按 §0–21 处理，不许编造 tip。
- **审查**：用户要求审查 UI 时，先读产品（平台与技术栈、主屏、共享组件、token、动效），再逐条 rule 对照代码信号检查；effect 只在有合适位置时考虑。报告至多 8 行，按「收益最大、工作量最小」排序，每行含：位置、现状、改法、tip 编号（附demo 链接）、改动规模 S/M/L。末尾一行说明查过且无问题之处，并点名无 tip 覆盖的问题。审查只报告不改代码，等用户选行。
- **拆任务**：选定行逐条写成任务（目标、涉及文件与组件、tip 中的开放问题及为本产品选定的默认值、步骤、验收方法），再逐个实施。开放问题（选哪种效果、哪几处生效）动手前问清，不替用户默认开启效果类改动。

**实施纪律：**

- 改共享组件与 token，不加一次性样式；同一修复要在多处重复时，先做成可复用组件。
- 建在产品已有物之上：保留现有标记、间距、圆角、字体、图标、文案与数据语义，只改 tip 指向的那一层；不擅自加依赖、组件库、动画库，不改路由。
- 改完在真实运行的产品或浏览器里验收（截图、DOM、慢放），不以测试通过代替目测；单组件可临时单独渲染看布局、间距与动效。静止时外观与改造前一致是多条 tip 的共同验收线，逐条注明处必须守。
- 数值是起点不是圣旨：先映射 token 与刻度，再按产品密度微调；微调结果回写本节或登记为角色，不留在组件里成孤值。
- 诊断先于改造：多条 tip 要求先盘点出表（位置/现状/建议/理由）、批准后只改选中行。已正确的明确标注，两可的说清决定因素并提问；行为变化项（生效时机、入口位置）单独点名，不混在样式改动里带过。

### 22.2 动效补充规范（011 / 027 / 015 / 005 / 弹出层原点）

本小节补 §8 的角色划分与姿态数值；曲线与时长数值仍以 §8.1 为唯一真相源。

**角色映射表（011 按场景选择缓动曲线，A）：**

| 角色 | kubai 原曲线 | cute 落点 | 用在哪 |
|---|---|---|---|
| 入场 | ease-out `(0,0,.58,1)` | `EASE_OUT` / `--ease-spring` | Toast、菜单、popover、对话框、抽屉出现 |
| 点击后小部件落位 | 强 ease-out `(.22,1,.36,1)` | `SPRING_SNAPPY` | 图标、标签、选中胶囊 |
| 退场（仅退场） | ease-in `(.42,0,1,1)` | 现有曲线 + `layerExit(150)` | Toast 超时、对话框/抽屉关闭、菜单收起 |
| 屏内换位/换尺寸 | ease-in-out `(.42,0,.58,1)` | `SPRING_SOFT` | 标签指示器、重排让位、侧栏缩放、锚点滚动 |
| 过冲 | `(.34,1.56,.64,1)` 约冲过 10% | `SPRING_SNAPPY` 参数表达 | 仅 ≤64px 小确认：勾选、点赞、角标、开关滑块 |
| 松手弹簧 | `linear(...)` 采样 | 动画库真弹簧喂松手速度 | 拖拽/滑动释放后的吸附与回弹 |
| 运转 | `linear` | 循环节奏 token | 只给 spinner、进度条、跑马灯，不给位移 |

- 禁止：未设曲线吃默认 `ease`；位移用 `linear`；入场用 ease-in（慢起步读作卡顿、落点有撞击感）；对话框、抽屉、64px 以上元素带过冲；全天高频动作带俏皮回弹；逐组件私调曲线与时长；动画 `top/left/width/height`（只动 transform/opacity，filter 少量）。
- 入场姿态：从元素「该来的地方」来（Toast 从顶边、菜单从触发器），位移 8–24px，缩放从 96% 起，opacity 比位移稍早完成、先显形后落稳。退场沿原路反向且更短。hover/press 归 press(100)–fast(140)，hover 永不动画布局。
- 手势跟随期间 1:1 无缓动，松手进弹簧并带释放速度。动画永不阻塞输入，新动作从当前位置接管，不排队、不重启。

**弹性入场（027，A）：** 一切出现/打开/展开/被替换的元素，位移、形变、opacity 与周围反应一起设计，禁止只淡入或不分来源一律从 0.9/0.95 均匀缩放、origin 停在中心。

- 回弹按尺寸给：从触发器打开的小元素可冲过终点几个百分点；越大回弹越小，大窗口至多约 3%，sheet/抽屉/全幅面板/页面为零。文字本身、背后页面永不回弹。
- 从触发处来：transform-origin 放在触发器一侧，起始向触发器方向退 6–8px；翻转方向时 origin 与偏移同步转向。无触发器者（居中面板、页面）均匀缩放；从边缘滑入者从该边缘来。工作台映射为 origin 正确 + 6–8px 偏移 +均匀小缩放约 0.96–0.98 + `SPRING_SNAPPY`；原 tip 的非均匀挤压（菜单 `scale(0.96,0.86)`、子菜单 `scale(0.88,0.98)`、约 6.6% 过冲）偏果冻，只许欢迎页/展示面。
- 时长映射：菜单/下拉归 dropdown(220)（不用原值 360ms 弹性入场，弹性靠弹簧参数）；tooltip/悬停卡归feedback/tooltip(160)、opacity 更短、无回弹；手风琴展开归 base(200)–dropdown(220)、收起更短，内容晚约 40ms 淡入下移6px，下方内容同步移动不跳变；标签面板/页面切换出场约 quick(180) 量级、入场顺行方向 8px 外进入；点击预览类低频大窗口可登记 intro(500) 档（原值约 540ms、从点击点 scale(0.78) 长出、origin 钳在窗口内）；居中面板（命令面板）键盘触发可快速落位，须登记为「键盘触发更短」角色（fast(140)–quick(180)），不与 modal(380) 并存无名数值；按键后超过约 280ms才打开则直接显形不播入场。
- 容器先行、内容跟随：内容晚 20–30ms 从 6–10px 处滑入、opacity 从 0.72 或 0 起；列表/网格条目间隔约 30ms、至多约 8个，之后其余一起。011 的「小部件晚100–200ms」只用于低频大面板的分步落位，且计入同屏组数。
- 背后退后：工作台默认变暗不模糊（015 的 scale 约 0.94 + 变暗约 30% 与027 的 scale(0.95) + blur 4px 二选一登记，工作台取变暗）；模糊只给展示面。共享空间者同曲线同时长让位；状态延续的元素作为一个整体移动，不替换。
- 快速开关从当前位置打断，永不卡在半途、半透明或错位；元素已有定位 transform（如 `translate(-50%)` 居中）时入场叠加其上，落点不偏。结束清 `will-change`。

**界面连续性（015，A）：** 用户作用于某元素后，下一状态应由该元素「长成」，不许消失后被新元素替换；硬切、整屏交叉淡化、从无关边缘滑入都算跳变。先诊断排序、只做被选中的，不整站重构。

- 八类模式：行长成详情（标题长成页标题、返回全程反演）；卡片长成全屏/对话框（框、圆角、图片同一元素，内容待基本打开后淡入，关闭缩回原位）；紧凑条长成面板（迷你播放器、上传/任务 pill、带详情 Toast，面板全程不透明）；搜索框上移成搜索页/命令面板；摘要长成详情（迷你折线即图表线、数字缩放不重绘）；控件长成其控制对象（⋯/+ 按钮→菜单、select→列表，条目间隔约 25ms 淡入、高亮随指针滑动）；单个指示器在标签/分段/侧导航间旅行（前缘先走后缘跟随、途中拉伸约 15% 高度挤压足够）；布局变化时每项从原位移到新位，换行项从本行末端离开、下一行始端进入，不横穿网格。
- 实现：同一元素或按 id 匹配的共享元素，量起止两框、用 transform 动画；永不动画 width/height/top/margin。仅终点有的内容在位移约 45–55% 后淡入，仅起点有的在最初 25–35% 淡出；变尺寸文字靠缩放，不与副本交叉淡化。移动元素途中位于邻居之上，落位回原层级；圆角平滑变化，嵌套同心。
- 曲线与时长：推荐曲线 `cubic-bezier(.32,.72,0,1)` 与现有 `--ease-spring`同值，直接作为连续转场指定曲线。工作台内卡片→面板、行→详情归panel(320)–modal(380)；指示器旅行归 base(200)–dropdown(220)（原值 400–450ms 高频下显拖，不采纳）；真正全屏级（欢迎页→工作台）可用intro(500)，morph(820) 只作共享元素上限登记。键盘触发更短，归 fast(140)–quick(180)。
- 手势拖拽 1:1 跟随（被拖卡片缩到约 0.82），松手带速度朝较近一端完成。焦点移到新状态标题/首控件，关闭回到打开它的元素；读屏照常播报。
- 桌面差异：卡片/行长成侧面板或对话框而非全窗，不缩放整个窗口；hover 永不启动布局动画；动画途中指针目标保持原位；窗口缩放与断点变化不是转场，不动画。cute 高价值落点：会话行→会话视图、能力卡→详情面板、搜索框→命令面板、侧栏指示器、任务pill→任务面板、指标砖→图表。刷新恢复不属于转场，守 §22.0 第 8 条。

**拖拽排序（005，B）：** 可拖元素 pointer 手型、拖动中 grabbing；被拖项跟随指针并离开原平面（横排浮到行上方、纵列侧拉并缩到约 90%），原槽位随即闭合不留空洞。落点缝隙一条细淡线（约文字色 15%），从中点向两端生长、换缝隙时滑过去、回原槽位时不显示。涟漪避让：距线第 n 个（贴线 n=0）位移 `A×0.7^n`（图标 A≈10px、卡片 A≈8px），延迟 `24ms×n`，快弹簧几乎不过冲、约 0.25s 落稳；落稳时长归 dropdown(220)–message(260) 或用 `SPRING_SNAPPY` 表达，级联延迟与全局 stagger 共用一个常量。放下全体弹簧归位；Esc 或拖出列表取消、全体弹回。只用 transform 移动；键盘必须也能排序；reduced-motion 只保留落点线。适用面：会话列表、能力/模型列表、标签与工具栏排序；虚拟化长列表先确认避让 transform 不与回收打架。禁止被拖项盖住落点、邻居瞬间跳位、只有鼠标能拖。

**弹出层原点（笔记，A）：** 一切带 scale 的菜单/popover/tooltip/子菜单，transform-origin 贴离触发器最近的点并随翻转/平移同步移动；右键菜单从指针处长出；关闭向同一 origin 缩回。用组件库给的 origin 变量（Radix `--radix-*-content-transform-origin`、Base UI `--transform-origin`、Floating UI最终 placement），禁止手写写死。仅浮层居中于触发器且覆盖它时才用中心。未设时长者打开归 fast(140) 或 dropdown(220)（按浮层级别）、关闭归 layerExit(150)，scale 从 0.96 起。居中对话框/命令面板/全屏 sheet 无触发点，不适用本条。交付时逐浮层列「旧 origin → 新 origin」。

**同屏 ≤2 组计数口径（§8.3 的细化）：** 一套系统内部多层计一组——拖拽避让、入场 stagger、流式正文+状态行各算一组，前提是共用同一曲线与时钟。跨系统优先级：审批/状态 > 流式正文 > 入场 > 装饰。超限降级顺序：装饰光带先停、stagger 取消、背后不模糊。流式正文与 Agent 状态同现时，浮层入场必须降级或让位。stagger 全站一个常量，约 30ms（005 的 24ms、015 的约25ms、027 的 20–40ms 同族收敛）；内容跟随 20–30ms 一档。

### 22.3 组件与表面（001 / 002 / 004 / 010 / 012 / 020 / 023 / 026 / 032 / 037 / 设计系统笔记）

**拟物按钮（001，D 只借机制）：** 不整体引入——中性灰五级面、近黑 primary、10px 圆角与单蓝 accent、pill999 角色直接冲突，改蓝又丢其克制基调。只借按压机制增强现有 pill 按钮：按下 `translateY(1px)`、外影塌缩为`0 1px 1px`、顶高光翻转为内凹影 `inset 0 1px 2px`、浅面下方保留 1px 白线；静止与按下两态内嵌层数量相同（不足以 `inset 0 0 0 transparent` 补齐），防阴影跳变而非过渡；内嵌层写在元素自身 `box-shadow` 里排在外投影之前，禁止伪元素覆盖层（角部不对齐）。时长transform/shadow/color 三档映射press(100)/fast(140)/feedback(160)。材质随字号等比缩放（`u = 标签字号/14`），禁止固定像素；数值吸附 `--apple-*` 阴影 token，不新增裸 hex。尺寸映射：md 高 40 与 default40 对齐，lg 取 44 并按 u 推材质，圆角维持 pill999。禁止扁平无按下态、高光泽/发光/大模糊的廉价拟物。工作台主按钮、发送、审批按钮维持现有体系；拟物面至多在展示面次级按钮试点。

**级联菜单（002，A）：** 目标「有意才开、斜移不丢、滑出不闪」，机制并入现有菜单组件的子菜单逻辑，保留 API/键盘/无障碍。

- 四个延时命名常量集中一处：打开 220ms（离开行取消，触摸立即）；关闭 360ms（离开锚点+全部展开层+安全区后整菜单关，回来取消，点外部立即关）；拖拽悬停文件夹 420ms 才开；安全窗口内每 80ms 复查、悬停满 1200ms 强制切换。
- 安全三角区：以指针上一位置为顶点、子菜单近边两角为底边；跟踪最近两个pointermove 位置、用较旧一个作顶点防三角塌缩。指针在三角内且处于父级朝子菜单方向最后 `min(90px, max(56px, 父宽×43%))` 内时，穿越行不高亮、不开自己的子菜单。进入已展开子菜单内部即结束全部保护。
- 行高亮由组件状态驱动（hovered/active/skipped 三态），禁用 CSS `:hover`。
- 几何：子菜单向右开、与父级重叠 8px、首行与父行对齐；空间不足翻左且安全区改用右边缘。层宽 210–260px、高上限`min(420px, 100vh-24px)` 自滚动、padding 6px。数值吸附：层圆角取 popover-menu 16（原值 12 不采用），行高 32 = sm32、图标 18 与侧栏一致、行圆角 8（菜单行同心例外，或改 padding 使同心成立，须在组件内注明）。面色/边色/投影映射`--apple-*`浮层 token；`blur(18px) saturate(135%)` 属真浮层毛玻璃，可作浮层材质参数。
- 动效：子菜单从父边缘展开、根层从锚点展开，origin 与偏移按 §22.2 弹性入场映射（不用原值 360ms 与非均匀挤压）。顶层渲染防裁切：与现有组件库定位二选一收敛，不双轨（见 §22.4 层级顺序）；安全区数学抽纯函数单测（点在三角内用三边叉积符号判定）。

**圆角（004，A，与 §5/§16 同构）：** 内半径 = 外半径 − 间距（`r = R − p`），从外向内推：对话框/卡片 → 面板/输入/按钮 →芯片/标签；同层同圆角；padding、gap、半径走 4px 网格；胶囊与圆形全圆。cute 下限保护`inner = max(6, outer - padding)`比原 tip 下限 4 更严，保留 cute 版。角色阶梯 dialog24/card20/popover-menu16/input12/chip8/pill999 是唯一取值来源，公式用于校验嵌套（如 card20 内 padding 12 的面板应为 8，不再取 16）。连续曲率 `corner-shape: superellipse(1.25)` 渐进增强（`@supports` 包裹，不支持回退普通圆角），**禁止全局 `:where(*)` 一刀切**，只套卡片/面板/按钮层，胶囊/圆形显式`corner-shape: round`。有 radius token 改 token 不写死，改完逐项列 `element: old -> new`。

**液态玻璃（010，D 只借机制）：** 不进工作台结构面（见 §22.0 第 2 条；原 tip 亦承认玻璃压纯色发灰）。允许范围：①真浮层（popover/menu/toast/悬浮工具栏）可借边缘高光、内发光、hover 提亮约 14% 不抬阴影，模糊参数与 002 的`blur(18px) saturate(135%)` 统一成一套浮层 token，不两套并存；②压图片/视频的媒体面（生图悬浮操作条、图片预览工具栏、精品封面控件）可按其材质落地，墨色档位映射 `--apple-*`，禁止裸 rgb。边缘透镜折射、色散、背景采样自适应、用户可调色调（0–1.5）不进工作台，展示面单独评估。`prefers-reduced-transparency` 与强制颜色模式回退同色调实色面，作为浮层材质通用降级。玻璃上高亮行用更亮一层玻璃（hover 白 42%、选中白 76% + 白描边），禁用灰色洗染；图标不透明色绘制整体调 opacity，禁止半透明色（重叠处加深）。只换表面不换布局：标记、间距、圆角、字体、图标、文案全保留，材质进 token 不进单个组件。

**消息气泡（012，D 只借机制）：** 六种材质（Cirrus/Pixel/Aqua/Gradient/Skeuomorphic/Solid）整体不进工作台——助手回复含Markdown、工具卡、思考轨迹，不适合胶囊气泡与尾巴造型；材质与单蓝+实色结构面全部冲突。用户消息泡保留纯色时直接用`--apple-accent`，不引入新蓝。demo 尺度（字 28px、padding 17/26、距边 48px、宽 680px）不可照搬。只借机制：同发送者分组距比例（组内 4px/组间 16px）、成员进出时圆角 200ms 过渡重塑组形、线程增删用 transform/FLIP加弹簧跟随且永不重叠、发送入场克制版（下方约 40px 升起 + 缩放 + 淡入，归 message(260)）、删除时上方沉降填空加速度反向小回弹（保留 20–45%）、钉底但用户上滚不强拉、reduced-motion 只留淡入淡出。点阵等待不替换MoonLoader。气泡维持普通圆弧不用 superellipse，与曲率分层套用一致。改造聊天时默认只动气泡本身；输入框/发送按钮、消息菜单、打字指示器逐项单独征求同意才动，图标一律不动。

**选择控件（020，A）：** 先诊断后改造：盘点全部选择处，逐个记录设什么、选项数与标签长、是否需说明行、可选几个/能否不选、何时生效、所在位置、选完显示什么；先汇报再改，只改批准项。

- 开关 vs 复选框看生效时机：开关 = 拨动立即生效（自保存、无保存按钮）；复选框 = 表单答案、提交才生效。一个东西的开/关永不用两个单选；反面只是「不」即开关，两边各有名字（浅色/深色）即单选。
- Select vs 下拉菜单看值 vs 动作：Select 持有值（选完字段显新值、列表打勾）；菜单持有动作（点完执行、按钮名不变，归页头/工具栏/行尾不进表单）。拆分按钮用于一动作远比同类常用时。Tabs 切页不设值，分段控件设值或切视图。
- 多选一按数量：2–5 个短选项分段控件；2–5 个需说明纵向单选（说明在标签下、整组贴设置标签左边缘）；6 个以上 Select；标签会变或数量会长一律 Select；数百个用带搜索 Select，无匹配明说不留空白。
- 单选恰好一个且全部展示，选后不可清空，允许「无」时加出口选项或改复选框组；复选框任意个含零个。Select 单值打勾永不用单选圈；多值前置复选框，字段以 chips 或计数呈现。
- 通用：标签说清设什么；当前值不打开可见；立即生效展示效果，表单提交前不装作已生效；默认值取安全常见项，禁止预勾订阅/报名项；不可用说明原因不只变灰。无障碍：开关 `role="switch"` + `aria-checked`，单选一个 radiogroup 方向键移动，菜单`role="menu"` Esc 关闭。
- cute 映射：生图比例 1:1/3:4/16:9 用分段控件（不选模型口径不变）；模型选择数量会长用带搜索 Select、列表打勾；输入栏工具栏全展开不收拢，工具栏动作按菜单语义；设置页逐项按生效时机审计。热区细指针下限 28px、粗指针 44px（§9），控件高走default40/sm32/xs28/lg44 不另设。

**移动网页（023，B）：** cute 是桌面优先工作台，PWA/底部 Tab 整套不直接套；沉淀三条通用规则：①全站`html { -webkit-tap-highlight-color: transparent; }`关点按暗框，每个控件保留 `:active` 按下态（Safari 不显时 document加空passive touchstart 监听）；②全部 `:hover` 规则进 `@media (hover: hover)`，与 focus 联写的选择器拆开保键盘不变，`:active` 留媒体查询外；宽度不等于触摸，iPad 横屏 >1024px 仍是触屏；只 hover 才显的操作（会话行删除、工具卡动作）必须有点击/常显路径；脚本区分鼠标/手指用`pointerType` 不用 `matches(':hover')`。③Safari 取色对策：透明全屏层用`visibility: hidden` 隐藏（禁止只靠 opacity 0/透明背景冻结取色），贴边磨砂栏材质移 `::before`、栏本体无背景，遮罩不贴窗口底。输入栏属必须常驻类，永不滚动让位折叠，与工具栏全展开互相印证。safe-area 与粗指针 44px 热区守 §9；standalone 尺寸（距边 21px、高 62px）、图标规格（192/512/maskable 居中 80%/apple-touch-icon 180 无透明）、离线策略（网络优先、永不缓存 API 与视频）记为做 PWA 时的储备参数，现阶段不实施。

**浮层避让（026，A）：** 修组件使全部使用处受益，不逐页面打补丁。浮层恒在窗口内缩 16px 的活动空间内，页面内再扣吸顶头与固定底栏；渲染进 portal；打开、滚动、resize、自身尺寸变化时都重定位，禁止只定位一次。菜单/下拉距触发器 8px，首选侧无空间先翻对侧、再沿该侧平移，仍太高限高内部滚动（Floating UI 口径 offset(8) + flip + shift + size，padding 16，autoUpdate）；页面滚动且指针不在菜单内时淡出关闭。弹窗高不超过窗口减 16px，标题栏与按钮栏固定、仅中间滚动，内容滑过两栏处 1px 分隔线。Tooltip 贴边翻转或平移，箭头恒指触发器；跟随指针型贴边换侧、指针再深入 24px 后才回来（迟滞防抖）。任何浮层不盖吸顶头与底栏；Toast 在底栏（cute 即输入栏）上方 16px；触发器滚到吸顶头下时其浮层随之隐藏。禁止手写absolute/fixed top/left定位、浮层被滚动容器裁切、弹窗超高顶出按钮。002 子菜单重叠父级 8px是级联特例，不与触发器偏移8px混淆。圆角守角色阶梯。

**滚动条（032，B）：** 方法论：保留原生滚动、只藏原生条、自绘细条覆于其上、显隐跟随系统设置。禁止样式化`::-webkit-scrollbar` 本身（macOS 会无视系统设置占宽）；禁止 transform 重实现滚动（惯性/锚定/查找全保留）。分两层实施：基础层可沉淀为共享 ScrollArea（侧栏会话列表、主区、菜单列表统一）；增强层（搜索标记、对话轮次刻度、分组气泡、宽表吸底条）单独立项，其中对话轮次刻度对长会话导航价值最高，基础层默认不开增强层。

- 条本体：`scrollbar-width: none` + 旧 WebKit 隐藏；边缘外覆 16px 深命中区不占布局宽；滑块宽 4px、距边 3px、全圆、墨色40%，指针进命中区宽 8px/50%下衬 8px 轨道 6%，拖动 60%，宽与色 150ms 过渡（映射 fast(140)）。滑块长 = 可见比例 × 轨长，下限 32px，上限轨长 40%（防占满成重块）；长度变化指数趋近、滚动只移位不改长。拖滑块按比例滚，点轨道按 90% 视口翻页。条 `aria-hidden` 不可聚焦，滚动元素本身可聚焦可滚。内容右侧留至少 16px padding 防命中区吞点击/选字；菜单内列表给10px专用道，滑块距行高亮 6px、距菜单边 6px，永不压行高亮（与 002 菜单padding 合并计算）。
- 跟随系统靠测量不靠平台猜测：隐藏探针 `overflow: scroll`，`offsetWidth - clientWidth > 0` 为经典条常显，=0 为覆盖条（静止隐藏、活动时显示、最后活动后 800ms 开始 200ms 淡出，此态滑块 30%）；resize 与窗口重获焦点时重测。
- 增强层参数（立项时取）：宽表横条 `position: sticky; bottom: 2px` 吸底，吸住压内容时滑块实心浅灰加 2px 面色描边环；搜索标记 12×4px 全圆距边 1px，当前命中强色，hover 卡给上下文（前约 30 字后约 44 字）禁止计数文案，点击滚到视口 35%处；结构刻度 8×3px 距边 14px、墨色 22%/当前 55%，静止隐藏、指针进入时间隔 30ms 淡入，hover 卡显问题+回答开头禁止编号，点击滚到距顶 24px；分组气泡深色胶囊 15px semibold、padding `9px 14px`，松手 140ms 淡出。hover 卡圆角吸附 card20或popover16（原值 18 不在阶梯），命中色用单蓝 accent，状态色不参与。
- 降级：`forced-colors: active` 恢复原生条藏自绘条；触摸只在滚动时显滑块、去 hover 卡；reduced-motion 即时显隐；自绘条/标记/刻度/气泡对读屏全隐藏。单个 rAF 管全部可见滚动区，无显示/无运动停。

**长列表（037，B）：** 先问读者在这屏之后做什么：逐行核对或要回到某一行用分页；决定要不要看其余用展开更多；纯浏览用滚动。禁止一切长列表默认无限滚动。约一屏半内装得下就全显；一列表只用一种续法；分页不替代查找。

- 分页：页内小模块页码栏贴模块底边固定、行在其上滚动，整页列表页码栏在末尾。显示范围与总数（如「51–75 / 238」）；页码位数量恒定防按钮从指针下移走；当前页一处明确填充。默认 25 行/页；页码格取 28px 或 sm32 档（原值 26–28 下沿低于热区下限），条高 40–44 与控件高对齐，触屏热区 44px。页码栏首帧占位、内容淡入无位移；翻页回列表顶，旧行变暗保留到新行到达、永不显空盒，迟到旧响应丢弃。页码/页大小/筛选/排序进 URL；新筛选回第 1 页，超末页钳到末页；排序加 id 决胜键保等值行次序恒定；翻页期有新行用固定终点或游标防重复漏行。全选说清范围（先「本页 25 条」再 offer「全部 238 条」），跨页保留选择并显计数。
- 折叠长节：折叠高以手机上能看见下一节开头为准（demo 留 304px、末端 72px渐隐），渐隐用 mask 淡内容本身，不切半仍可读的一行；手风琴留给挑选型内容。按钮紧贴折叠处写明打开什么。决策所依赖者永不折叠：费用、限额、警告、审批相关信息；只藏两三行时不折。展开动画归 panel(320) 档同步去渐隐（原值 640ms 不照搬），再折叠带读者回打开处；全文留在页面中，隐藏部链接/字段展开前不可键盘聚焦。
- 按钮续载：按钮写明来多少（如「再显示 24 条」）；新项加在下方上方不动；加载中保尺寸、连点无效；到末尾按钮消失留一行短句。
- 滚动续载：提前约 500px 或半屏请求下一批，同时只一个请求，去重。有页脚或流下有内容时自动续载至多两次后停在按钮，页脚必须可达；仅下方空无一物的信息流可无限续。图片预留宽高比防跳；阅读中顶部来新项显「N 条新帖」点按，禁止直接插入顶走页面；数百项虚拟化且不改滚动高。
- 返回恢复：打开一项再返回回同一位置、同已载项/筛选/页码，三路返回一致；首帧前恢复无可见跳动、不重播加载；该项已消失停在其邻居；数据旧先显旧、原地静默刷新。
- 出错：失败保留屏上全部、续载处一行「重试」，禁止靠滚动无限重试；空列表/筛选无匹配/已到底三种不同文案；离线保留现有内容只说一次。
- cute 映射：侧栏会话列表保活+滚动位恢复（与切换不闪、刷新恢复同源），数百会话虚拟化；热点信息流滚动续载+新内容提示不顶走页面；能力库/模型/日志分页或按钮续载；长工具输出/长报告折叠，审批警告与费用类永不折叠。无障碍：页码栏带名 nav、当前页`aria-current="page"`、折叠钮 `aria-expanded`、续载后焦点去第一个新项并礼貌播报。

**设计系统检查（笔记，A）：** 漂移审计总纲，不新建系统。分层自下而上：颜色 → 样式 → 组件 → 模式 → 何时用何者。定期逐层数硬编码与近重复（同色多写法、同一角色 7/8/9px）、查绕开 token/组件的屏、查同职组件，产出 `old -> token` 合并清单，收益最大成本最小在前，一次一层。颜色层组件只用角色不用裸值；样式层阴影/圆角/边框 token 化备少数强度档，间距 4px 网格且组内距小于组间距，盒子四边等 padding；组件层每职一个基础组件备齐尺寸与强度档，按语义选组件不按长相（浮层 009、Toast 016、加载 017、选择 020 覆盖常见误用）；模式层同一任务两种做法并存时做成一个模式复用；文案层删重复界面已显信息的文字，说明平实不用营销腔，低频帮助进 tooltip 或内联 alert 不常显。纪律：不改品牌色、字体、布局，不加新视觉效果；shadcn/ui 仅作缺口对照参考，不引入其视觉与依赖。

### 22.4 反馈、状态与浮层（009 / 016 / 017 / 022 / 025）

**浮层层级唯一顺序（全节裁决）：审批模态 > 通知中心 > Toast > Tooltip/悬停卡。**不与现有 Radix/shadcn 定位双轨；平台top-layer（`popover` 属性）与 CSS anchorpositioning 未实测支持度前不迁移。模态打开时其内部要用的 Popover/Tooltip必须挂进模态元素内部，不浮在 inert 背景上抢交互。审批期间 Toast 排队、审批结束再出；紧急错误走审批卡内或状态行，不另浮一层。

**浮层选择（009，A）：** 按任务性质选种类，不按现成组件套：只补充说明文字用Tooltip；区域内随指针持续给数（图表）用跟随型 Tooltip（贴指针不遮指针、靠边翻转、数值吸附最近数据点，触屏点按显示）；单个自有对象的不可逆动作用锚定按钮旁的Popconfirm；影响大、牵涉他人、批量或需先做另一个决定用Dialog；长表单、需对照页面、需横向空间用 Drawer；任务是主业或需可分享/可刷新恢复 URL 用整页。能撤销就不确认：直接执行 + Undo。Tooltip 只放文字，需要可点操作升级为点击打开的Popover；触屏无 hover，hover 内容必须也能点开。Tooltip hover 与键盘焦点都触发，首个约 500ms 出现（与 025 标签档统一）、相邻触发器立即切换、不出视口、pointer-events 穿透、同时只显一个、`aria-describedby` 关联。Popconfirm 锚定触发按钮并从它长出，Esc/点外部关闭、焦点回触发按钮，确认按钮写动作名不写「确定」。Dialog 焦点困内部、Esc 取消、背景 inert，文案说清影响谁/什么、什么不可恢复，按钮写动作名（如「移除成员」）。Drawer 从所贴边滑入、页面仍可见、改动实时反映到背后，Esc 与关闭按钮都能关、焦点进出有去有回。带表单的浮层关闭时有未保存改动必须先问。审批卡属「必须停下来决定」类，保持Dialog 级语义。改造先盘点出决策表（位置/现状/推荐/一句理由），只改种类与缺失行为，不动颜色圆角阴影字体间距动画；缺的组件（如 UndoToast）先问再加。禁止 Dialog 确认单个小删除、Drawer 做确认、Tooltip 塞按钮、同一职责两套组件并存、z-index军备竞赛。

**Toast 与通知（016，A）：** 按谁引发、何时、要不要处理分流：用户刚做的事 →Toast（短、不打断、自动消失）；他人/系统/稍早别处发生 → 通知（标题+数行+至多两个动作、全站可见、留到处理、铃铛列表可找回并计数）；表单字段错误放字段旁；必须修复的失败留在条目上直到修好；不可撤销事前确认；只需瞥见的变化用角标/圆点/原地状态不发消息。

- Toast 三型：状态型（图标+几个词、无按钮）；动作型（事已办完留一个后续步，通常 Undo，一行一按钮加关闭，停留够久并显示剩余时间）；进度型（进行中原地变成结果，带查看按钮）。时长：状态型 3–5s（文字越长越久），动作型至少 5s，进度型跑完后再留 3s；指针悬停或焦点在内计时暂停。一次一条，新的替换或排队。
- 形态映射：高 40、圆角 16（就近阶梯）、图标内缩 8px/24px/圆角 8、按钮关闭内缩 6px/28px/圆角 10、文字 14/20、图标文字间距 8px；面色与边色换 cute 表面 token（原值白渐变与具体 rgba 不照搬）。完成图标强调色软底勾，进行中圆环，Undo 剩余时间用逐渐变空的圆环+中心秒数；按钮强调色文字、hover 才有底。进入慢于离开、整体一起动不逐字；原值进入 500ms + 8px 模糊 + 光泽扫过偏表演，工作台收敛到 panel(320) 档、去模糊，光泽默认关（至多完成态可选）。原地变化（进度→结果、归档→恢复）旧行退出新行进入、宽度过渡归 panel(320)，只有图标有独立动作；Undo 后「已恢复」约 1.5s 再离开。
- 通知：右上角顶栏下 12px、全站一致、宽 344；卡圆角 24、内边距 12、图片 32、按钮高 32 圆角 12 与外层同心；标题 14/20半粗、时间在右，正文至多三行 13/20，底部右对齐至多两个按钮主按钮在最后。堆叠最新在前，旧卡裁到与前卡同高、下方露出12px、缩放 95%/90%，至多露三张；新通知从上方 56px 滑落（归 modal(380) 档，原值 560ms 不照搬），旧卡被推下后退一档，被盖住的卡保留内容读作叠放而非替换；hover 展开成列表（各自真实高度、间距 8），展开态只留细边轻影；关闭钮 24px hover出现在卡左上角外侧，移除右滑 48px 淡出、下方合拢，展开态底部「全部清除」。铃铛与页面标题显示待处理计数；需决策类即使清掉也留在铃铛列表。
- Agent 长任务完成、后台结果属通知类（可找回）；审批请求本身不是通知，必须留在审批界面。成功/失败图标色只表状态，按钮文字与完成图标底用单蓝。
- 通用：`role="status"` 区域常驻页面只改文本，不每条新建 live region；重要通知到达播报一次；不抢焦点，按钮键盘可达，Esc 关闭聚焦中的那个；触屏同位置滑动关闭、堆叠靠点按展开。禁止表单错误/必须修复的失败只给会消失的 Toast、不可撤销事后补救、可撤销事前确认、多条 Toast 同屏堆积。

**加载状态（017，A）：** 按等待时长与可知性选型。阈值：<300ms 不显示独立加载指示（按钮自身表意图标可从按下转）；300ms–1s spinner 或骨架；1–10s 骨架或带说明的进度；>10s 进度+剩余时间+出路。按慢速移动网络实测，不按 localhost。延迟与最短显示全站共用一个 helper：300ms 后出现者至少停留 500ms。

- **骨架例外（裁决）**：300ms 延迟出骨架只适用于无缓存冷启动且布局已知；刷新/续流/有缓存首帧即已渲染界面，禁止骨架闪现。刷新时保留旧数据+安静刷新态，不换骨架。
- 骨架细则：不依赖数据的部分（标题、Tabs、筛选、表头）立即显示；其余按真实尺寸画骨架（行高、头像一致，文本线略短且长短有变化）；光带每 1.2s 整表一起扫；数据到达真实行原位自上而下淡入（每行 200ms、间隔 40ms），多余骨架淡出，全程无跳动。禁止空页面中央孤 spinner 代替骨架。与 WorkspaceShellSkeleton 同构口径一致，参数服从 reduced-motion 与动效token。
- 按钮等待：标签与宽度不变；表意图标从按下转、至少一圈、停在整圈；否则图标 300ms 后换 spinner 且至少显示 500ms；防重复按但不灰化整页；完成后复原+短 Toast 约 3s。结果不在视线内用短 Toast 确认。
- 进度：说清在做什么、计数或百分比+进度条，1s 数据后给剩余时间（此前「估算中」）；可离开继续干活的放通知卡全站可见留到处理，单条目的就地同尺寸；页面保持可用、提供取消，可后台跑的后台跑完成通知。运行 300–500ms 后才显示进度，更快完成的只给结果；结束原地变成结果。不可计数长任务报阶段名，约 10s 后说明比平时久并提供转后台。
- 乐观更新：几乎必成且易逆（勾选、点赞、改名、排序、移动、评论）立即在所有出现处生效，保存状态安静显示在条目固定位置（Saving→Saved 后淡出），不在变化本身上盖 spinner；失败全部回滚、条目上说明原因、原位置给 Retry、用户输入保留。支付、彻底删除、发给他人、无法悄悄还原禁用乐观更新；审批等待不属于乐观更新。
- AI 回答：先报步骤（读了什么、查了什么、正在写）每步变勾，随后文字随到随写（细节见 030）；从一开始留好空间只向下长，页面不随书写移动；结束给复制与重试，长回答才给停止；首字目标 1–2s，达不到步骤必须持续推进。步骤呈现守 §17 执行轨迹与月相口径。
- 通用：布局永不因内容到达移动；一次等待只一个指示器，禁止按钮 spinner+页面遮罩+顶部条叠加；失败留在发生处说明并给Retry；加载区 `aria-busy`、完成/失败礼貌播报、焦点不动、忙碌按钮仍可键盘到达；reduced-motion 去光带与旋转。进度完成态绿色只表成功状态，色值换 token。

**空状态（022，A）：** 先分清种类：首次使用、搜索/筛选无结果（产品不空，不许说它空）、全部处理完、加载失败（含离线）、无权限，以及不需要空状态直接收起的区域（明确列出保持原样）。

- 首次使用：展示「这里将来有什么」（本屏微缩线框图或双色图标），标题说状态，描述一句话说怎么开始，一个主按钮建第一个、至多一个次入口；第一个建好后原地替换，页面其他部分不动。
- 无结果：搜索词与全部筛选原样保留；标题点名搜了什么，描述给一个修复建议；次级清除搜索/筛选按钮；图至多 80×60 或不要。搜索菜单内只一行灰字随输入更新。
- 全部处理完：直说已处理完，描述说明接下来会出现什么；无按钮，图不用强调色。
- 加载失败：只在失败处显示（那张卡/列表/面板），不因一卡失败换整页；骨架同位置同尺寸变为空状态；标题说清什么没加载出来，描述说发生了什么、什么没丢；次级「重试」按钮、刷新图标重试时转动，成功内容原地进来。离线同类，说明恢复后会同步。
- 无权限：线框图表现门后内容+锁、不用强调色；标题点名打不开什么，描述说主人是谁、怎么获得；主按钮申请权限+幽灵返回；申请后按钮原地变带勾「已申请」，其余不动。
- 尺寸按空间不按种类：页面级（图+标题+描述+按钮居中，整组中心在区域高40% 处）；卡片级（一行：40×40 块+22px 图标、只有标题、行尾幽灵按钮）；行级（一行、列表行高、弱灰文字+行尾链接）；菜单级（一行弱灰无图无按钮）。管理页开放画布多为页面级或行级，不为套卡片级造卡。
- 结构固定：图、标题、描述、按钮，不需要的省略、不许再加。标题全站一种逻辑（都命名状态或都命名下一步）；永不道歉、不怪用户。描述只做三件事之一：发生了什么及原因、安抚什么没丢、最直接的修复（多步至多三步编号）。错误说人话，永不展示原始返回（500、timeout、堆栈），细节进日志或「详情」后。按钮用动词，至多一个主+一个次；迷你空状态只用链接/幽灵不抢页面主按钮。永不留白、永不裸「暂无数据」、永不无尽 spinner；保留页面框架只换内容区；一个区域一个空状态。
- 图取材产品本身：双色图标（页面 48px、卡片 22px）或本屏微缩线框图；永不用图库插画、人物、吉祥物、emoji——奶蛙品牌形象只在品牌面，不进工作台空状态。颜色用安静版强调色（蓝向灰拉的派生色），真强调色留给真按钮；线框图占位条正文高 4px、标题高 5px，槽/条/标题条弱灰 14%/28%/52%，至多一个强调元素且只给下一步。动效约 300ms 淡入上移 6px（映射message(260)），内容到达约 180ms 淡出接替；图 `aria-hidden`，无结果礼貌播报，焦点保持原处。落地为一个 EmptyState 组件四尺寸全站复用，保留各处既有数据逻辑；刷新续流时不闪空状态。

**悬停计时（025，A）：** 浮层越大、遮挡越多、里面可点越多，打开等待越久、离开后停留越久；用户已表明想看就不再让人等。按浮层本质分档，带按钮的「tooltip」是卡片档。

- 标签档（几个词、无可点）：停稳 500ms 打开；已有标签显示时移到相邻触发器立即原地换字不淡出淡入；离开组立即隐藏，此后400ms 内组内下一个仍立即显示，超时恢复 500ms；按下触发器隐藏其标签且离开前不再显示。
- 卡片档（带按钮/链接）：停 700ms 打开；离开启动 300ms 宽限，回来保持；触发器与卡片间隙算作卡片（同宽不可见区覆盖），穿越不启动宽限；同类另一触发器停稳原地换内容；Esc 或点外部立即关闭。
- 预览档（遮住部分页面的大面板）：停 900ms 打开；离开 400ms 宽限，列表、面板及间隙都算内部；快速划过的行不算，在另一行停稳原地换预览。
- 不该 hover 打开的（主业是动作、需打字、是选择而非瞥一眼）改点击并列明。
- 指针判读：按最近 90ms 算速度，快于约 0.1px/ms 为快速移动；等待计时进入触发器启动、换触发器重启，划过一排什么都不开；已打开换目标须在新触发器慢下来约 60ms 后接管，快速划过被跳过；斜穿不够时加安全三角（同 002）。全部计时共用一时钟、移走即取消、卸载即清理；每档同时只开一个。
- 动效：标签淡入约 140ms 淡出约 60ms；卡片淡入下落 4px 约 200ms 淡出约 120ms；预览淡入滑动 8px 约 250ms 淡出约 140ms；原地换内容交叉淡入约 200ms；关闭永远快于打开（数值映射刻度：入归 feedback(160)/base(200)/dropdown(220)，出归layerExit(150)）。浮层开合不移动周围任何东西。
- 键盘焦点到触发器立即显示标签；卡片/预览 Enter 打开或等同 hover 延时；Esc 关闭焦点还给触发器；标签`aria-describedby`。触屏标签靠长按或可见文字，卡片/预览点按打开。侧栏 64px 图标栏标签走标签档；会话行预览走预览档；截断文本 Tooltip 与本条统一 500ms 首开、组内立即（029 区间收敛到此）。审批期间 hover 浮层不得遮挡审批界面，审批卡内触发器挂审批容器内。用库就设库选项（如 Radix `delayDuration 500`、`skipDelayDuration 400`、HoverCard `openDelay 700`、`closeDelay 300`），不在旁边另加计时器。

### 22.5 排版、布局与长内容（007 / 008 / 028 / 029 / 033 / 036）

**中英文排版（007，A）：** 规则放全局文本样式全站继承，组件级只补覆盖处；全部渐进增强不加 polyfill；中文规则用`:lang(zh)` 圈定，`lang` 须正确。守 §1：中文标题字距归零，拉丁/数字片段才可 `-0.02em`。

- 标题 `text-wrap: balance` 防孤词末行（只适合短文本）；段落描述列表项`text-wrap: pretty`；不可拆搭配用 U+00A0 连接（数字与其单位、破折号与人名）。
- 变化或成列的数字 `tabular-nums` 并实测宽度不变；正文行文保持比例数字。
- 按钮及 flex 行内标签 `white-space: nowrap` 不折两行。
- 截断不溢出：flex 项先 `min-width: 0`，文本 ellipsis；确实被截才出全文 Tooltip（见 029）。
- 中文两端对齐限定纯中文长文段落：`text-align: justify` 且行宽整字取整（阅读容器 760px、正文 15px 时约 50 字，取整后实测中英混排间隙）；窄栏约 <15 字、短文本、图注、按钮、英文为主禁用。聊天与工具输出默认左对齐。
- `text-autospace: normal` 加中西文细间隙，文案里不再手打空格；代码、输入框、等宽文本跳过。`text-spacing-trim: trim-start` 去行首开括号半宽空（两字缩进长文用 `space-first`），渐进增强。
- 中文标题按词断行（BudouX 插 `wbr` + `keep-all`）为可选增强，只用于静态营销/文档标题，不作工作台硬要求；无断点永不用`keep-all`，不用 Intl.Segmenter，不用于正文。
- 避头尾浏览器已处理不重造；移除为防溢出写的 `line-break: anywhere`（它关掉避头尾）改 `overflow-wrap: anywhere`，保留处书面说明理由。Canvas/SVG/JS 手工换行文本无这些规则，须自行实现。

**Wiki 布局（008，B）：** 只适用于文档/帮助页、热点阅读页等读长文表面；聊天工作台、管理页、审批界面不适用（底部双半栏与输入区冲突）。改共享文档布局全站继承，只用 CSS+少量原生 JS，不加滚动/动画库，不改内容文案颜色字体。

- 三层：文章与页脚随页面滚动；页面列表与目录 `position: sticky`开始滚动不跳、布局末尾被顶上去；页头在横幅离开屏幕后才变 fixed 浮动条（半透明底+`backdrop-filter: blur(18px)`+柔影，材质换 cute token），进入归 panel(320)、滚回横幅离开归layerExit(150)，离开途中再下滚取消离开。标题 `scroll-margin-top`，锚点不落浮动条下。
- 页面列表独立滚动、隐藏其滚动条；只在确有更多方向边缘淡出（`data-more-above/below` 驱动 mask，顶部约 40px、底部约56px，各带完全透明边缘条，半截行不露 faint 线）；每条有更多的边小圆箭头点击平滑滚可见高 60%，箭头只给鼠标（`tabindex="-1"`、`aria-hidden`）。加载时当前页滚入视野；列表滚动位置存 `sessionStorage` 换页不重置，但不得造成首帧跳动。有搜索框时 `/` 聚焦，须与既有快捷键及输入聚焦协调（输入框内打 `/` 不触发）。
- 目录当前章节为视口 20% 高度线之上最后一个标题，链接`aria-current="location"`、单蓝左边框+文字标示，至多每帧更新一次。
- 文章结尾先帮助卡（真实渠道）后上一篇/下一篇带标题，首篇链回首页，最后页脚。
- 窄屏：平板隐藏目录、手机隐藏页面列表，并入固定底部栏左半页面列表、右半目录（显示正在读的章节名、省略截断）；点任一半升起 sheet（上滑 24px 淡入、背后不压暗），标记当前项并滚入视野，点条目/关闭/外部/Esc 关闭；点按目标比桌面大一号。阅读容器 760 与目录并存时总宽按 content 1180 阶梯核算。reduced-motion 关平滑滚动与页头进出动画。

**布局偏移（028，A）：** 元素在一切可能状态（加载中、已加载、空、选中、忙碌、完成、带错误、已翻译、另一主题）下占同样空间，变化发生在空间内部；尺寸真须改变时缓动而非跳变。在共享组件/样式/token 处修，平台优先于加代码；不改稳定后外观，只改变化期间占多少地方。

- 媒体给 `width/height` 或 `aspect-ratio`+`object-fit`；嵌入/图表/广告位加载前定尺寸；预留空间放既有占位，内容在其上淡入；头像/Logo 回退同尺寸。
- 标签会变的按钮不预留最长标签宽度；忙碌期锁定按下时实测宽度只居中 spinner，高度同锁；落定另一长度时量新标签约 240ms缓动宽度、旧新交叉淡入，邻居滑开不跳开（映射 dropdown(220)）；频繁翻转用近等长标签或只变图标颜色；宽度会变的控件尽量放行尾。
- 字段下消息常留一行，错误原地替换；计数器与强度条从一开始有位置；条件字段高度动画出现不跳。
- 数字 `tabular-nums`；位数可变盒子给最长值 `ch` 最小宽、其后须不动时右对齐；角标 1 到 99+ 同尺寸。
- 靠字重标记的 Tab/筛选/导航按粗体宽度占位（如 inline-grid + 隐藏粗体副本），或改用颜色/背景/下划线标记；选中态守layoutId 滑动不靠字重撑宽。hover/焦点永不加改变尺寸的边框/内边距，用 outline、box-shadow 或常驻透明边框。
- 骨架与替换物一致（同行高、同比例、同行数）；阅读中更新保住阅读位置（`overflow-anchor` 或锚定视野内条目），新条目加末尾或「显示新内容」后；空状态占约等于替换内容的空间；SSR 与客户端首渲一致。流式 AI 文本例外：最小高度只向下长、阅读锚点稳定，用户上滚不被拖走，不追求零增长。
- 横幅/Cookie/「新帖子」条/Toast 浮在内容上，或一开始预留位置，或只插入视野下方；吸顶页头定高，收缩时内容不跟着动。
- 字体 `@font-face` 用 `size-adjust` 与 ascent/descent/line-gap override对齐回退字体，预加载主字体，迟到不值得一跳时`font-display: optional`。
- 滚动条与锁滚动统一口径：`scrollbar-gutter: stable` 与自绘细滚动条方案二选一不双重占位；Dialog 锁滚动页面不横移是硬验收。
- 有意的移动（手风琴、增删、Toast 堆叠、侧栏 280↔64）用动效 token 动画，不许跳。验收每页 CLS < 0.1，且 Layout shiftregions 主流程目检无闪烁（CLS 不计点击后半秒内偏移，按钮变宽、提交出错误、选中变粗须逐个目检）；文本按最长译文检查。

**文本溢出（029，A）：** 先决定读者必须保留什么，让布局先让步，仍须截断时截在损失最小处并让全文易达。尾部省略号是默认且常最差。在共享组件处修，平台（CSS、容器查询、Intl）优先；放得下处不改文案布局。

- 同前缀标识中间截断保留尾部（文件版本与扩展名、路径最后文件夹与文件、ID 末几位、邮箱域名）；靠眼睛核对的编码（账号、卡号、Key、哈希）保留两端、整组删中间、永不删半组；按完整字符（字素簇）截；完整值保留给复制、搜索、读屏。会话名、文件名、模型名、Key、路径是 cute 高频同前缀标识，此条为规范。
- 可滚动的列表/Tabs/chips/菜单/表格有更多的一边边缘淡出，只在确有更多时淡、到头消失；Tabs/chips 整行滚动而非逐个截断；选中项完整可见避开淡出区；淡出边放安静箭头图标非浮动圆按钮。不适合滚动处溢出收「更多」菜单；面包屑保留首个与最后两个、中间折进菜单；头像组几个加 +N；菜单长名淡入行内而非省略号结尾。
- Tooltip 只给真被截文本（`scrollWidth > clientWidth`），放得下的永不显示，不用它代替修布局；贴文本旁正上方、起点对齐、同字号；hover 500ms 首开、组内立即、键盘焦点立即（与 025 统一）；不遮下一行、不出视口；触屏长按/详情/点按展开；被截链接按钮保留全文无障碍名。
- 先让步后截断，顺序按组件定死、文本最后：切换器折成头像、搜索占位变短、次级按钮去标签留图标（标签变 Tooltip 与无障碍名）、标题换行两行、次级细节先消失、状态丸变彩色圆点（标签留读屏、颜色只表状态）、侧栏收成图标。用容器查询判定，与容器阶梯 760/920/1180/1400 及侧栏收放衔接。
- 数字永不截断：先在字号刻度内降一档（不任意缩放至 85%），再换紧凑格式（Intl 紧凑记法、减少小数），精确值放 Tooltip 与无障碍名；同行同列一起变保持可比，`tabular-nums` 保持。日期按格式缩短永不截字符。
- 长文本 `line-clamp` 钳制、可能想看余下时给「展开更多」；长词/URL `overflow-wrap: anywhere` 盒内断行；装文本的flex/grid 子项`min-width: 0`；省略号随 RTL，永不截在 emoji 序列中间。普通省略号做对：ellipsis 三件套 +`min-width: 0`一路到容器 + 截断 Tooltip。用最长真实数据与译文验收，不只用示例文本。

**拥挤布局（033，A）：** 十几个元素挤一小块时四原则：分组用最弱够用的手段分隔；靠位置找的东西位置固定；同类短事实成块；每种信息用合其种类的组件。不删任何东西，折起的保持一次 hover/点击/菜单可达。

- 分隔由轻到重：空间（默认，组间隙约组内两倍）、线（同组条目间 1px 发丝线，有图标时从文字处起）、填充（独立组淡填充、线可在线内不用边框围，组内文字保持左边缘、填充向外拉）、边框（只围独立对象：输入框、可选/可拖卡片、文件、Popover）。一个区域一种分隔，永不框中框；只给框命名的标题内容自明时去掉。列表用线分隔行+选中行填充，不每行一张带边框卡（可拖或可选取除外）。嵌套圆角同心，距边缘至少一个圆角半径的部件不受此约束。管理页开放画布、无卡片墙即此条的既有落地，本条补数值与固定位纪律。
- 固定位：卡片/列表行左上是什么、右上状态、右下负责人或下一步、左下日期与 ID；面板/抽屉/Dialog 左上 ID 或面包屑、右上工具与关闭、右下固定页脚唯一主动作。同物每屏同位；值自明处去掉「状态：」式前缀，含糊时才留标签。
- 短事实成块：同类一起读的（状态、优先级、负责人、成员、日期、进度、金额）并成两三列、标签在值上方、列对齐、块内无框；长文本整行；文件图片链接并排成瓷砖；容器变窄块降列不截文本。
- 组件合种类：人群头像组++N hover 出名字；句子进度改短条+「6/10」；多彩标签只露前几个中性色++N；一排等权按钮改一个主按钮+两三个常用图标按钮（各带 Tooltip 与无障碍名）+「更多」菜单，破坏动作保留确认；「查看详情」按钮改整卡即链接（处理卡内嵌套动作的键盘读屏可达）；单字段编辑改原地编辑。状态改可编辑选择器仅限用户可编辑的业务状态，Agent 运行/审批状态不可随手改。
- 小对齐：同行不同字号基线对齐；表格文本列左对齐、数字列右对齐+tabular+同小数位、表头随列、永不整表居中；并排卡同高按钮钉底，行对齐用 subgrid；只居中一两行短文本；播放三角右移约其宽六分之一才显居中。验收边框数较改前下降、同物同角、每面板一个主动作、最窄宽降列不截字、暗色与 RTL 分隔与角落语义保持。

**侧边栏（036，B 只吸收纪律）：** cute 定版赢：实色侧栏、280↔64 收放、选中 layoutId（§7.4、§16）。原三式（Floating/Divided/Inset）、240px 宽、图标栏 68px、560–600ms 收放不照搬；Inset「页面是卡」与管理页开放画布冲突不采纳，Floating 只允许画布类全窗面。只吸收以下纪律：

- 图标收放不跳位：栏宽与图标中心距离关系恒定，组标题淡出但保留高度；收放按钮是常驻同一元素、高度不变只横滑，永不在别处重画，焦点不丢；侧栏内容在裁剪盒内保持全宽，标签永不换行挤压；页面重时按最终宽度布局一次而非逐帧；中途再按从当前处掉头。收放时长归 panel(320) 档实测，不用 560–600ms。
- 只用一种分隔手段：1px 线或填充变化，边框与填充不同时用，侧栏下无阴影。当前页一个信号（layoutId 选中块），不叠加侧边条与加粗；计数中性、需注意才染色。行高 36/图标 18/标签 14 与 text-ui 刻度对表取最近档。
- 第二面板宽 288–328；页面将低于约 560px 时同动作收起侧栏，仍太窄面板盖住页面而非挤压；产品自动收的面板关闭时回来，用户手动收的保持收起；打开面板的行保持标记；页面变窄最不重要的列先消失。
- 手机约 <768px 不与页面并排：抽屉宽 84%、至多 360px，盖压暗页面、露出条可点关；行高 44 避安全区；选链接关菜单；系统返回手势先关它，不加竞争的边缘滑动。底部 Tab 仅当主区确为少数常切换时评估，不默认引入。
- 按人记住收/开，首帧按此绘制无闪无加载动画；窗口变窄自动收、变宽回用户选择；收放快捷键在按钮 Tooltip 标明并先查空闲；侧栏带名 nav 地标，当前页 `aria-current="page"`，收放按钮 `aria-expanded`，收起隐藏的标签对读屏仍可用；抽屉/菜单困焦点、Esc 关闭焦点还按钮；RTL 全部镜像。图标栏每图标 hover 与焦点显示名字（025 标签档），计数变圆点，嵌套组在其旁打开。

### 22.6 AI、聊天与 Agent 专属（012 机制 / 013 准入 / 024 / 030 / 031 / 035）

消息气泡机制见 §22.3（012），本节不重复；聊天面同时守：流式一点点长出来、刷新无缝续流、无「正在恢复」占位（§0、§17）。

**冲击波（013，C 准入）：** 工作台整条禁用——整页弯折与色散破坏文字可读性，药丸输入框与 composer920、工具栏全展开冲突。欢迎页至多品牌瞬间（如首次进入一次、发送首条消息时）只用光环叠加层：单蓝、圆心在页底下650px、半径自 650px 扩张、只亮线条不亮文字图标；整环弯折、色散、边缘斜面依赖页面快照（HTML-in-Canvas 等），默认不做。静止态与无效果版完全一致；重复触发忽略；reduced-motion 归 reduced(120) 淡化。展示页可用完整版。热点站禁用。参数全文见索引 demo，实施时进 `motion.ts`登记。

**生图等待与出图（024，A 收敛版）：** 效果类唯一默认进工作台者，采纳时序骨架与一对图案/揭示，九图案全集、四色辉光、生产调参面板不采纳。

- 时序：请求发出点阵淡入（原值 500ms，工作台归 modal(380) 档实测）→状态行报阶段 → 图像解码后揭示（原值 1400ms、曲线`(.16,1,.3,1)`，工作台以该时长为上限可下调，曲线形态保留不新设 token）。300ms 内就绪跳过点阵直接揭示；失败点阵停下、说明原因、给重试，不让图案永远等下去。多图各有自己的盒与揭示，错峰且不等距。历史图、缩略图等秒到图不走此流程。
- 盒：按将到图像的比例预留（1:1/3:4/16:9，与生图比例口径一致），圆角与容器同心；状态行高 20px，文字扫光窗口约 96px、1.7s 一周期（与 030/031 亮带统一一个周期）；点阵间距 20px，点半径由 0.55px 涨到间距 15%，不透明度 0.1 到 1，边缘晕影淡出。
- 固定一对：点图案取 fBm breath（噪声场呼吸）、揭示取 Halftone（半调网点变细至消失），全产品只此一对，不按图轮换、不给用户选图案。点色中性墨色；浅色无辉光，深色至多低档点辉光；边缘双层弧与冲击波四色辉光（#508CFF→#A06EFF→#FF6EB4→#FFBE8C）工作台不开，单蓝原则守住。揭示的弯折/色散默认关或低档上限（bend 6、色散 30%），真机验收后定。
- 状态行必须对应真实状态：无真实阶段信号只显「生成中」一类诚实文案，不伪造「初稿/精修」阶段；阶段文案守 600ms 最小驻留。完成状态保留到揭示结束。
- 性能：逐点场走纹理不逐点建模，掩码半尺寸预绘；落定即停帧，canvas 只盖图像盒、DPR 至多 2，离屏不画；无 GPU 回退 2D 点阵，保证「等待→揭示」时序不依赖 WebGL。reduced-motion 静态点阵或不用点阵，揭示归 reduced(120) 淡入。
- 不采纳清单：九图案（Ripple/Helix/Grain/Spiral/Warp/Plasma/Light band/Snowflakes 及 fBm breath 外其余）、九揭示全集、浅深两套辉光、生产调参面板（仅开发用且写真实 token）。

**流式文字（030，A）：** 目标：文字像在写而不是在倒；节奏匀速，不随 token到达忽快忽慢。保留节奏与状态语义，彩色解码/柔边渐变不进工作台。

- 缓冲：到达文字进缓冲，按 `target = max(0.4 × speed, backlog / 0.4s)`匀速放行，默认 110 字/秒，显示落后真实约 0.4s；流结束约 0.3s 收尾（不瞬间全倾、不拖尾）。状态事件（工具、错误、阶段）不进缓冲，立即呈现。
- 揭示单位按内容选：代码、数据、Agent 步骤、工具输出按字出现，永不按短语切分（3.14、1,000、a.b 不许断）；聊天按词（中文按字）+模糊入；长文/摘要/翻译按短语且短语整段到齐才显；标题/短回复/推荐按短语+升起；不确定时按字+模糊入。
- 效果工作台只用文字色两种：模糊入（原值 400ms、模糊 1.5px、前 60% 消散）与升起（原值 500ms、升 2px、模糊 1px），登记流式角色时长不散写，与 message(260) 分工：流式字符归流式角色，整条消息入场归 message。柔边染色（边宽 18 字、染色85%、色相跨 140°）、解码（尾 7 字、55ms 换替身）、像素拖尾默认不进工作台（展示面可选）。
- 等待图形不替换月相：首个 chunk 前等待图形约标签字号 1.5 倍（13px 标签旁约 20px）、约 280ms 淡入、首 chunk 到达约200ms 淡出，300ms 内到达跳过；亮带扫过状态标签，周期与 024/031 统一（原值 1.6s/2.2s/1.7s 三值收敛一个）。玫瑰曲线图形不采纳，行为参数保留。
- 排版稳定：出生 key 按答案内位置，重渲染不重启已出现动画；落定后换行永不因揭示改变；整词 nowrap 单元。半写 Markdown标记隐藏（`**` 不露星号），代码块首行完整才显，表格表头完整才显，未闭合围栏与链接语法不闪现。只在用户位于底部时跟随；用户上滚停留并显「跳到最新」，永不强拉。
- 发送↔停止与运行判定同源（账本 run 非终态派生，见 §17），不以流式状态另判。复制/重试在流结束时淡入；全页一个 rAF 驱动，落定停帧、离屏不画。`aria-busy` 标忙碌，结束礼貌播报一次，不逐 token 播报。reduced-motion 文字直接出现或归reduced(120)。

**Agent 状态加载器（031，A 只借状态语义与节奏）：** 五状态 Thinking/Working/Waiting/Done/Error 与事件一一映射，同状态每次同貌；单步工具失败先显 Error再回 Thinking，不假装没失败。非月相 loader 家族（玫瑰、螺旋、方块等十一家）不进，月相为唯一运行图形（§17）；Moon 家族参数（Thinking 相位 0.5/s、Working 相位 0.95+光向 2.4rad/s、Waiting 相位 0.27±0.1 @1.7rad/s）作登记参考，须与现有 MoonLoader 五状态对表后才吸收，不另起图形。

- 时长映射：状态 morph 原值 520ms 登记 intro(500)/morph(820) 档，淡出 240、标记书写 420、离开 160 按刻度就近取档；步骤打印行开高原值 300ms 归 message(260)；审批卡升起 320 = panel(320)、离开 220 = dropdown(220)。速度/自转/拖尾/导轨原参数（Thinking 60/0/28%/100%、Working 96/0.9/22%/100%、Waiting 26/0/42%/60%）只作 Moon 对表参考。
- 结构：唯一 live 状态图形 + 步骤打印行（无图标，步名+实时耗时同数字原地更新）+ 完成结尾总时长。借「同一数字、打印行无图标、并行共享一个状态」，不借去掉工具图标——工具专属图标、状态勾/点/叉、右侧耗时保留（§17）。
- 审批卡人话计划非代码、与输入框同宽；审批期间不许插话、保持原审批界面。排队入口仅 Working 阶段可用，审批期关闭（§22.0第 7 条）。
- 只用墨色，不按状态上色（错误标签红色除外，属状态色）；尺寸约标签 1.5 倍；reduced-motion 静止、勾叉直显；`role="status"`、`aria-live="polite"`；离屏与落定停画，终态画完退出调度。

**数字变化（035，B）：** 按谁改变、方向是否已知、格式复杂度选效果；不该动时不动：每秒多次变化、大表格密集列表、首渲染（Count up 除外）只用 `tabular-nums` 静默更新。

- 六效果分工：Odometer（滚轮位）低频仪表；Count up（从旧数到新）里程碑大数；Slide（整行上/下滑）方向明确的计数；Pop （计数+图标轻弹）点赞式计数；Blur morph（模糊交叉）格式复杂或方向不定；Flip（翻牌）时钟式。原时长 Pop 420/Slide380/Odometer 700/Count up 1200/Blur morph 460/Flip 560ms，全部约 1.2s 内落定；工作台 Slide/Pop/Blur 压到digit(300)，Odometer/Count up 只用于欢迎页/报告低频大数字并在 `motion.ts` 登记长数字角色，Flip 工作台不用。
- 通则：数字用 Intl 格式化不手拼（千分位、小数、货币、紧凑记法）；只动变化部分，货币符/分隔符/小数/单位静止；盒宽缓动、邻居滑开不跳（028 同口径）；中途来新值从当前显示续向最新，不重启不排队；首渲染与回视口静止；页面隐藏直接定终值；读屏只听终值，复制得纯数值。
- 涨跌色按大陆习惯红涨绿跌，但与成功/失败状态色易混，优先不用颜色表涨跌；要用须同时给方向符号。cute 落点：耗时秒数与ContextMeter 角标只`tabular-nums` 静更（§17）；Token/用量计数可用 digit(300) 简化版或换值+宽度缓动；Pop 在工作台克制（原值图标 1.3 倍、描边扩 2.1 倍偏娱乐），至多计数轻弹。

### 22.7 效果类准入清单

效果类共 12 条（001/003/006/010/012/013/014/018/019/021/024/034）。总闸门：工作台与热点站默认禁用，024 收敛版为唯一例外；配色一律收敛单蓝（原 tip 多彩色板只取蓝阶或中性）；同屏持续运动独占 §22.2 两组预算，离屏/隐藏/结束停帧，静止零GPU；reduced-motion 统一 reduced(120) 淡化或静态；参数进 `motion.ts` 登记，shader 常量具名并注来源；调参面板仅开发环境且写真实 token，生产不留。欢迎页与 AnimatedOrb 二选一或明确分工，不同屏叠加；展示页（§19）储备不构成启用理由，启用须单独拍板；热点站信息密度优先，后台同工作台口径。

| Tip | 工作台 | 欢迎页 | 展示页 | 热点站 |
| --- | --- | --- | --- | --- |
| 001 拟物按钮 | 禁用材质，只借按压机制（§22.3） | 次级按钮可试点 | 可用 | 禁用材质 |
| 003 ASCII/抖色 | 禁用 | 条件可用：单张指定图、蓝灰、优先静态预渲染 | 可用 | 禁用 |
| 006 翻书卡 | 禁用，只借静止占位/预模糊影/focus 同 hover | 可用：能力/模板/文档卡，subtle(24°) 起步 | 可用 | 禁用 |
| 010 液态玻璃 | 结构面禁用；真浮层借高光提亮、压媒体面受限可用 | 条件可用 | 可用 | 结构面禁用 |
| 012 消息气泡 | 禁用材质，只借机制（§22.3） | 不适用 | 可用 | 不适用 |
| 013 冲击波 | 整条禁用（含药丸输入） | 条件可用：品牌瞬间只光环层、单蓝、低频 | 可用 | 禁用 |
| 014 卡片删除 | 禁用四法，只取删除骨架：立即删、首帧无跳、合缝、Undo、焦点移下一项 | 条件可用 | 可用，全产品只选一种 | 禁用，只取骨架 |
| 018 镭射卡 | 禁用 | 条件可用：一张、Prism 蓝或 Pearl、Quiet 档、关/减摇摆 | 可用，每屏一张 | 禁用 |
| 019 滚动卡片 | 禁用 | 至多借一种、不钉整页 | 可用（主力） | 禁用 |
| 021 环形景深卡 | 禁用 | 原则不用 | 可用 | 禁用 |
| 024 生图等待 | 采纳收敛版（§22.6） | 随工作台 | 可用完整版 | 不适用 |
| 034 波形光 Bento | 默认禁用 | 条件可用：一张 hero、单蓝收敛、关/减彗星、reach 收小 | 可用 | 禁用 |

各效果参数要点（实施时以 demo 与原文为准，数值进 `motion.ts` 登记）：

- **003 ASCII/抖色：** 单张指定图/视频原地转字符或 Bayer 抖色，尺寸位置圆角叠加层不动。取样长边约 480、每帧约 12000 样本，亮度 8/92 百分位归一、权重 0.299/0.587/0.114；ASCII 17 级、字 7–24px、网格横 8–24 纵 9–26 且不小于字形 1.08/1.12倍；抖色 Bayer 4×4、块 2–9px、量化 8→2。调色板 cute 只用 blue/mono。canvas 同尺寸同圆角、DPR 至多 1.6；视频仅播放且在屏时逐帧。禁内容图、全站批量、遮罩弱成噪声、离屏不停。
- **006 翻书卡：** 静止与普通卡一致，hover/focus 才翻开，占位布局不变；强度 subtle 24°/book 42°/dramatic 60°，层角`A×0.7^n`、延迟 28ms×n（与全局 stagger 共用）、约 0.3s 落稳、关闭反序；预模糊影交叉淡化，禁动画 box-shadow；命中用静止占位、移动层 `pointer-events: none`；书页 `aria-hidden`，触屏首点激活，reduced-motion 无旋转只淡化。
- **014 卡片删除：** Burn 2s/Plume 1.4s/Blocks 1.5s/Peel 1.2s 四法选一；数据立即删、效果不阻塞、撤销中途停效果、至多 3并发超出淡出；首帧快照与真元素严丝合缝（状态变更前拍快照）；空缺合缝归message(260)–panel(320)（原值 520ms 不照搬）；reduced-motion 归 reduced(120)。工作台只取骨架，邻居反应与热浪不进。
- **018 镭射卡：** 每屏一张身份卡；倾斜 ±12°、透视 1600；六饰面 cute 取 Prism 蓝或 Pearl，体感 Quiet 档（6°、摇摆减半）；图层序底→箔→印刷→眩光→1.5px 边缘环→可选印章，文字永不压箔下；翻面约 0.8s。禁多张列表、重要信息只角度可见、陀螺默认开、touch-action 劫持滚动、背景流体默认不加。
- **019 滚动卡片：** 五种（层叠/卡组/吸顶画廊/封面轮播/图片展开）进度 p 函数驱动、回滚反演、不劫持滚动、sticky 钉住、只动 transform/opacity/clip-path/filter，进度用细条或圆点不用标签。100svh 不用 100vh/dvh，视口矮于 560px 不钉，忽略120px 内高度 resize，手机画廊/轮播降原生横排吸附，距离乘 `clamp(0.7, 视口高/896, 1.2)`。曲线 `(.45,0,.25,1)` 不新引入，展示页登记或以 `--ease-spring` 近似。
- **021 环形景深卡：** Inside/Outside 双视角，22 卡 180×300、间隙 18、步距 198、半径约 693；Inside 同屏 5 张，Outside整环；卡面超椭圆指数 4、半径 32，无影无倒影不压暗；流体 fBm 3 倍频、六色板收敛蓝阶；Inside 玻璃缘守 `0.4×2.4<1` 不折叠；Outside 模糊逐像素禁 backdrop。禁密集列表、无 GPU 硬上、当通用轮播；reduced-motion 退静态列表。
- **034 波形光 Bento：** hover 多层光（污渍/亮斑/彗星/白边/像素/卡外点场），内容实心或亚克力、光在下；hover 进 160ms出320ms 时间常数，时钟 33.6s 整数 turn 闭合；六配色收敛单蓝同阶；内容护栏 `data-keep` 光降 `(1-Text guard)`；shader轮廓与 UI 圆角同曲线、同心（卡 32、padding 8、内片 24）；深浅两版、浅版像素 3.5px 门槛更高、无彩影。禁整网格、密集扫读、reach 侵邻、离屏续画；reduced-motion 不冻结帧点亮，只静态边框底色。

### 22.8 审查清单

用本节审查界面时逐项核对，只报告不改代码；每条命中给位置、症状、对应 tip与改法方向。审查输出至多 8 行要点时按影响排序，完整审查不受此限。

**浮层与反馈：**

- [ ] 每个浮层种类选对（009）：小删除不用 Dialog、Tooltip 无可点操作、能撤销的不事前确认、Drawer 不做确认。
- [ ] 层级顺序唯一：审批模态 > 通知中心 > Toast > Tooltip/悬停卡；审批期 Toast 排队、hover 不遮审批（009/016/025）。
- [ ] Toast/通知分流正确：用户刚做→Toast，他人/系统/长任务→通知，字段错误在字段旁，必须修复留条目（016）。
- [ ] 浮层避让：活动空间内缩 16、触发器偏移 8、先翻后平移、限高内滚、portal 渲染、滚动/resize/尺寸变都重定位（026）。
- [ ] 级联菜单四延时 220/360/420/80+1200、安全三角、状态驱动高亮、子菜单重叠 8 首行对齐（002）。
- [ ] hover 三档计时 500/700/900 与宽限、组内立即、Esc 关闭、触屏可点达（025）。

**状态与加载：**

- [ ] 加载选型合阈值：<300 无指示、300ms 后出现至少 500ms、骨架同构、进度说清做什么、一次等待一指示（017）。
- [ ] 骨架例外：刷新/续流/有缓存首帧即已渲染，无骨架闪现无「正在恢复」。
- [ ] 空状态分清五类+收起类；无结果保留筛选；失败只在失败处；无裸「暂无数据」、无图库图、无奶蛙进工作台（022）。
- [ ] 乐观更新只用于易逆小事，失败回滚+Retry+保留输入（017）。

**组件与表面：**

- [ ] 选择控件配对正确：开关立即生效/复选提交、Select 持值/菜单持动作、数量分档、当前值可见、默认值安全（020）。
- [ ] 圆角同心 `inner=max(6,outer-padding)`、同层同值、阶梯取值、superellipse 只套卡片/面板/按钮层（004）。
- [ ] 玻璃只在真浮层与压媒体面，结构面实色，reduced-transparency 回退（010）。
- [ ] 按钮按压有下沉/影塌/内凹且无跳变，pill 体系未被拟物面替换（001）。
- [ ] 滚动条藏原生条自绘细条、内容右 padding≥16、菜单 10px 道、forced-colors 恢复原生（032）。
- [ ] 长列表选型有据：分页/折叠/按钮/滚动一种续法、返回恢复、决策信息永不折、页脚可达（037）。
- [ ] 移动规则：关点按高亮+保留 :active、hover 进媒体查询、hover-only 操作可点达（023）。

**排版与布局：**

- [ ] 中文标题字距 0、变化数字 tabular、按钮 nowrap、flex min-width 0、中文两端对齐只限长文（007）。
- [ ] 布局偏移：媒体预留比例、标签变宽缓动、消息常留一行、Dialog 锁滚动不横移、CLS<0.1 且主流程目检无闪（028）。
- [ ] 溢出：同前缀中间截保尾、编码整组删、Tooltip 只真截、让步顺序定死、数字永不截（029）。
- [ ] 拥挤布局：一种分隔、固定四角、短事实成块、一个主动作、无框中框（033）。
- [ ] 侧栏纪律：图标不跳位、收放同一元素、首帧记忆状态、第二面板 560px 下限（036）；文档面才用 Wiki 布局（008）。

**动效与 Agent：**

- [ ] 曲线只用现有三件套、时长只用 DURATION 刻度、长时长已登记；overshoot 只 ≤64px 小确认（011/027）。
- [ ] 入场 origin 锚触发器、回弹按尺寸、内容晚 20–30ms、stagger 约 30ms、快速开关不卡半途（027/015）。
- [ ] 同屏同时运动 ≤2 组、优先级与降级顺序合 §22.2；只动 transform/opacity。
- [ ] 拖拽抬起离平面、落点线、涟漪 `A×0.7^n`、Esc 取消、键盘可排序（005）。
- [ ] 流式缓冲匀速、单位按内容、半写 Markdown 不闪、上滚不强拉、发送↔停止同源（030）。
- [ ] Agent 五状态映射固定、月相唯一、打印行无图标、排队仅 Working、审批期关队列（031）。
- [ ] 生图收敛版：比例预留盒、固定一对、中性点、状态行不伪造、落定停帧（024）。
- [ ] 数字效果选型有据、工作台压 digit(300)、Intl 格式化、只动变化部分（035）。

**效果与无障碍：**

- [ ] 效果准入合 §22.7 表：工作台/热点无禁用效果、单蓝收敛、离屏停帧、静止零 GPU。
- [ ] reduced-motion 三层齐全；循环停或静态；spinner/骨架降级正确。
- [ ] 焦点可见且去向明确、读屏播报克制、对比度 AA、热区达标。
- [ ] token 漂移：裸 hex、近重复值、绕开 token/组件的屏、同职组件并存（设计系统笔记）。

### 22.9 Tip 索引（39 条全表）

类型：rule = 规则类，默认采纳其判断；effect = 效果类，按 §22.7 准入。适用级别：A 默认采纳（工作台）/ B 按需采纳（有此组件才用）/C 仅展示面（欢迎/展示/热点公开面按表）/ D 只借机制（材质或形态不进）。原文与 demo 在 kubai-design-tipsSkill （`~/.vibedesign-skills`），本节只沉淀裁决与数值，冲突时本节裁决优先于原文建议。

| 编号 | 中文名 | 类型 | 级别 | demo / 来源 |
| --- | --- | --- | --- | --- |
| 001 | 有按压反馈的拟物按钮 | effect | D | https://vibedesign.tips/001-skeuomorphic-buttons/ |
| 002 | 级联菜单的安全区域与延时 | rule | A | https://vibedesign.tips/002-cascade-menu/ |
| 003 | ASCII 与像素抖色 | effect | C | https://vibedesign.tips/003-ascii-dither/ |
| 004 | 递进式圆角与连续曲率圆角 | rule | A | https://vibedesign.tips/004-continuous-corners/ |
| 005 | 带避让动效的拖拽排序 | rule | B | https://vibedesign.tips/005-drag-ripple/ |
| 006 | 悬停时像书一样翻开的卡片 | effect | C | https://vibedesign.tips/006-book-cards/ |
| 007 | 中英文排版的 CSS 设置 | rule | A | https://vibedesign.tips/007-type-switches/ |
| 008 | Wiki 布局 | rule | B | https://vibedesign.tips/008-wiki-layout/ |
| 009 | 浮层组件的选择规则 | rule | A | https://vibedesign.tips/009-overlays/ |
| 010 | 液态玻璃材质 | effect | D | https://vibedesign.tips/010-liquid-glass/ |
| 011 | 按场景选择缓动曲线 | rule | A | https://vibedesign.tips/011-easing-curves/ |
| 012 | 消息气泡的材质与动效 | effect | D | https://vibedesign.tips/012-message-bubbles/ |
| 013 | 冲击波光环 | effect | C | https://vibedesign.tips/013-shockwave-glow/ |
| 014 | 卡片删除的四种消失效果 | effect | C* | https://vibedesign.tips/014-card-delete/ |
| 015 | 界面连续性诊断与改造 | rule | A | https://vibedesign.tips/015-ui-continuity/ |
| 016 | Toast 与通知的选择与改造 | rule | A | https://vibedesign.tips/016-toast-or-notification/ |
| 017 | 加载状态的诊断与改造 | rule | A | https://vibedesign.tips/017-loading-states/ |
| 018 | 镭射全息卡 | effect | C | https://vibedesign.tips/018-holo-card/ |
| 019 | 滚动驱动的五种卡片交互 | effect | C | https://vibedesign.tips/019-scroll-cards/ |
| 020 | 选择控件的诊断与改造 | rule | A | https://vibedesign.tips/020-choice-controls/ |
| 021 | 景深环形卡片与流体渐变 | effect | C | https://vibedesign.tips/021-ring-cards/ |
| 022 | 空状态的诊断与改造 | rule | A | https://vibedesign.tips/022-empty-states/ |
| 023 | 让网页在手机上更好用 | rule | B | https://vibedesign.tips/023-mobile-web/ |
| 024 | 生图点阵等待与出图 | effect | A（收敛版） | https://vibedesign.tips/024-image-loading/ |
| 025 | 悬停浮层的时间规则 | rule | A | https://vibedesign.tips/025-hover-timing/ |
| 026 | 浮层避让的定位规则 | rule | A | https://vibedesign.tips/026-overlay-avoidance/ |
| 027 | 让元素的入场更精致 | rule | A | https://vibedesign.tips/027-elastic-entrances/ |
| 028 | 消除界面里的布局偏移 | rule | A | https://vibedesign.tips/028-layout-shift/ |
| 029 | 内容放不下时的处理方式 | rule | A | https://vibedesign.tips/029-text-overflow/ |
| 030 | AI 流式文字的出现效果 | rule | A | https://vibedesign.tips/030-streaming-text/ |
| 031 | AI Agent 状态加载动画 | rule | A | https://vibedesign.tips/031-agent-loaders/ |
| 032 | 滚动条的 6 个设计细节 | rule | B | https://vibedesign.tips/032-scrollbars/ |
| 033 | 元素很多时的 4 个布局技巧 | rule | A | https://vibedesign.tips/033-crowded-layouts/ |
| 034 | 分层波形光 Bento 卡 | effect | C | https://vibedesign.tips/034-bento-cards/ |
| 035 | 数字变化的 6 种动效 | rule | B | https://vibedesign.tips/035-number-transitions/ |
| 036 | 侧边栏的 3 种样式改造 | rule | B | https://vibedesign.tips/036-sidebar-styles/ |
| 037 | 长列表与长内容改造 | rule | B | https://vibedesign.tips/037-long-lists/ |
| 笔记 | 去 AI 味的设计系统检查 | rule | A | https://x.com/Kubai087/status/2123266417671958600 ；https://x.com/Kubai087/status/2121615225816494303 ；https://x.com/Kubai087/status/2123279382664077343 |
| 笔记 | 弹出层从触发处展开 | rule | A | https://x.com/Kubai087/status/2123076115464098210 |

注：014 的 C* 表示四种消失效果仅展示面，删除骨架（立即删、邻居让位、Undo、焦点移下一项）为 A 级工作台纪律；024 的 A 仅指 §22.6 收敛版，完整版按 C 级展示面处理。
