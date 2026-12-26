#!/usr/bin/env node
/**
 * Apple-grade 门禁：禁止语义 token 之外的硬编码颜色与散写动效。
 *
 * 规则（对应 ui/CLAUDE.md「当前常驻目标」底线 ① 与 ②）：
 *   - Tailwind 调色板直写：`text-slate-500`、`bg-rose-50`、`border-amber-300` …
 *   - 裸 hex：`#fff`、`#1783ff`
 *   - 散写动效：`duration-[160ms]`、`duration-200`、`ease-[cubic-bezier(...)]`、
 *     `transition={{ duration: 0.18 }}` —— 时长真相源是 `src/lib/motion.ts`
 *     的 DURATION，CSS 侧只许引用 global.css 的 `--duration-*` 镜像 token
 *
 * 例外（显式白名单，新增条目必须写清理由）：
 *   - 品牌色映射表（如欢迎页推荐问题的平台品牌色）
 *   - 测试文件与 global.css 本身（token 定义处）
 *
 * 用法：node scripts/check-design-tokens.mjs
 * 退出码 1 表示存在违规，可直接接 CI / pre-commit。
 */
import { readdir, readFile } from "node:fs/promises";
import path from "node:path";

const ROOT = path.resolve(import.meta.dirname, "..", "src");
const EXT = new Set([".ts", ".tsx", ".css"]);

/** 调色板类名前缀 + 色名 + 数字档位。 */
const PALETTE_RE =
  /(?:text|bg|border|from|to|via|ring|fill|stroke|divide|placeholder|shadow|outline|decoration|accent|caret)-(?:slate|gray|zinc|neutral|stone|red|orange|amber|yellow|lime|green|emerald|teal|cyan|sky|blue|indigo|violet|purple|fuchsia|pink|rose)-\d{2,3}\b/g;

/** 裸 hex；允许 3/4/6/8 位。 */
const HEX_RE = /#[0-9a-fA-F]{3,8}\b/g;

/**
 * 动效散写：时长真相源是 `src/lib/motion.ts` 的 DURATION（2026-12-22
 * 口径收敛），CSS 侧 global.css 的 --duration-* 是逐值镜像。
 *
 *   - `duration-[160ms]` / `duration-[0.3s]`：绕过 token 的硬编码时长
 *   - `duration-200` 等 Tailwind 内置档位：数值不在 DURATION 刻度上，
 *     同样绕过真相源，改用 `duration-[var(--duration-base)]`
 *   - `ease-[cubic-bezier(...)]`：绕过 --ease-* 的硬编码曲线
 *   - `transition={{ duration: 0.18 }}`：组件内联非预设值
 */
const MOTION_HARDCODED = [
  {
    re: /\bduration-\[\s*\d+(?:\.\d+)?m?s\s*\]/g,
    hint: "duration-[160ms] → duration-[var(--duration-base)]",
  },
  {
    // 批次 E 扩围：私造曲线全形态（CSS/WAAPI/内联字符串/Tailwind 任意值），
    // 唯一真相源 motion.ts 的 EASE_* 与 global.css --ease-*（ALLOW 登记）。
    re: /cubic-bezier\(/g,
    hint: "私造 cubic-bezier → var(--ease-out)/var(--ease-spring) 或 motion.ts EASE_OUT_CSS/EASE_SPRING_CSS",
  },
  {
    // 批次 E 扩围：字符串/模板字面量里的裸时长（如 `transform 160ms …`、
    // "160ms"）。数据驱动的 ${delayMs}ms / ${DURATION.base}s 不含字面数字，不拦。
    re: /["'`][^"'`\n]*?(?<![\w.-])\d+(?:\.\d+)?m?s\b/g,
    hint: "字符串模板裸时长 → var(--duration-*) 或 motion.ts DURATION 派生",
  },
  {
    // 批次 E 扩围：模板交错步进字面量（如 `${i * 40}ms`）。
    re: /\*\s*\d+(?:\.\d+)?\s*\}\s*m?s\b/g,
    hint: "模板交错步进字面量 → motion.ts staggerDelay() 或 --stagger-step token",
  },
  {
    re: /\bduration-\d+\b/g,
    hint: "duration-200 → duration-[var(--duration-base)]（时长真相源 lib/motion.ts DURATION）",
  },
  {
    re: /\btransition=\{\{\s*duration:\s*\d/g,
    hint: "transition={{ duration: 0.18 }} → 从 @/lib/motion 引用 DURATION_QUICK / SPRING_*",
  },
];

/**
 * 排版硬编码：字号必须走 `text-ui-*` 刻度或 `--content-font-size`。
 *
 * 允许的任意值：Display 轨标题（≥20px），它们不属于界面字号刻度（见 DESIGN.md §1.1）。
 * 禁止的：
 *   - 界面字号区间的任意值（10–19px）→ 用 text-ui-xs/sm/caption/base/lg
 *   - `tracking-tight`（-0.025em）/ `tracking-[-0.02em]` /
 *     `letter-spacing: -0.02em` → 中文标题字距归零（2026-12-23：
 *     -0.02em 是拉丁/SF Pro 收紧量，套雅黑中文粘连重叠）；纯拉丁
 *     Logo/数字才可保留并在 ALLOW 登记，小标题 -0.01em 不受影响
 */
const TYPO_HARDCODED = [
  {
    // 10–19px 的任意字号值；20px 以上属于 Display 轨，放行
    re: /\btext-\[1[0-9](?:\.\d+)?px\]/g,
    hint: "任意字号 → text-ui-xs(10) / text-ui-sm(12) / text-ui-caption(13) / text-ui-base(14) / text-ui-lg(16) / text-ui-xl(18)；15px 用 text-[length:var(--content-font-size)]",
  },
  {
    // 标题字号：≥20px 的任意值应走 display 刻度
    // 例外：图标尺寸（如 LoadingSpinner 的 text-[32px]）用 text- 控制 svg 大小，
    // 这类行通常不含 h1/h2/h3 且带 size-*/h-*/w-* 上下文，这里不强行区分，
    // 改为在 ALLOW 中按文件+行登记。
    re: /\btext-\[(?:[2-9][0-9]|[1-9][0-9]{2})px\]/g,
    hint: "标题任意字号 → text-display-sm(22) / -md(32) / -lg(36) / -xl(40) / -2xl(42) / -3xl(44) / -4xl(48)",
  },
  {
    re: /\btracking-tight\b/g,
    hint: "tracking-tight(-0.025em) → 中文标题字距归零（删掉负 tracking）；纯拉丁/数字例外在 ALLOW 登记",
  },
  {
    re: /\btracking-\[-0\.(?:02|025|03|04|05)em\]/g,
    hint: "tracking-[-0.02em] → 中文标题字距归零（删掉负 tracking，见 DESIGN.md §1.1）；纯拉丁 Logo/数字例外在 ALLOW 登记",
  },
  {
    re: /letter-spacing:\s*-0\.(?:02|025|03|04|05)em/g,
    hint: "letter-spacing:-0.02em → 中文标题字距归零（见 DESIGN.md §1.1）；纯拉丁/数字例外在 ALLOW 登记",
  },
];

/**
 * 只允许一套 className 合并实现：`@/lib/utils` 的 cn（clsx + tailwind-merge）。
 * npm 包 `cn` 是另一套预编译合并表，不认识 `text-ui-*` / `text-display-*` 等自定义刻度。
 */
const CN_IMPORT = {
  re: /from\s+["']cn["']/g,
  hint: '改用 import { cn } from "@/lib/utils"',
};

/**
 * 豁免路径：这些目录的用色**不是 UI 皮肤**，不受 token 规则约束。
 * 每一条都要能说出「为什么它不该跟着主题走」。
 */
const SKIP_PATH = [
  // GitHub 官方 markdown 主题，整份是第三方色板
  "assets/styles/github-markdown.css",
  // OpenUI 组件自带的渲染主题与地图底图
  "lib/openui/",
  // 数据可视化：图表色板、地图底图属于「数据编码」，不是界面语义
  "components/DataChat/",
  // 3D 模型查看器的场景底色
  "components/genui/GenUiModel3D.tsx",
  // 注入到宿主页面的选择器脚本（跑在别人的 DOM 里，不能依赖本应用 token）
  "lib/webElementPicker/",
  // 发往 LLM 的提示词上下文
  "lib/promptContexts/",
  // 热点阅读站（2026-12-26 王要求 1:1 复刻 AIHOT 前端）：整站是作用域隔离的
  // 独立设计系统，token 真相源在 styles/hotspot.css（.hotspot-scope 内），
  // 不跟主聊天 Apple 风 token 走；hex/时长/曲线只允许出现在该作用域内，
  // 主界面文件仍全量受检。
  "styles/hotspot.css",
  "pages/Hotspot/",
];

/**
 * 白名单：按「文件 + 该行必须匹配的片段」精确豁免，避免整文件豁免。
 * 品牌色是设计资产的一部分，不是随手硬编码。
 */
const ALLOW = [
  {
    file: "lib/motion.ts",
    reason: "动效曲线真相源：EASE_OUT_CSS/EASE_SPRING_CSS 定义处，组件只许引用",
    match: /cubic-bezier\(/,
  },
  {
    file: "components/chat/chat-shell.css",
    reason: "AnimatedOrb 品牌球循环（hue/orbit/breathe 各周期错相），品牌特殊状态登记",
    match: /animation: orb-(?:hue-rotate|orbit-\d|breathe) /,
  },
  {
    file: "styles/hotspot.css",
    reason: "reduced-motion 熔断：0.01ms 是近瞬时停动画的通行写法，不是时长角色",
    match: /0\.01ms/,
  },
  {
    file: "pages/Home/ConversationSidebar.tsx",
    reason: "侧栏「Cute」是纯拉丁 Logo，保留 -0.02em 收紧；同文件中文标题不得借道",
    match: /tracking-\[-0\.02em\]/,
  },
  {
    file: "lib/appleTokens.ts",
    reason: "canvas/chart 代码读 --apple-* token 的非 DOM 回退值，与 global.css 明色 token 同值",
    match: /#[0-9a-fA-F]{6}/,
  },
  {
    file: "components/ActionPanel/Loading.tsx",
    reason: "text-[32px] 控制的是 spinner 图标的字号（svg 继承 currentFontSize），不是文字排版",
    match: /LoadingSpinner|text-\[32px\]/,
  },
  {
    file: "pages/Home/WelcomeView.tsx",
    reason: "推荐问题图标使用各平台官方品牌色（YouTube 红、TikTok 黑等），属于品牌资产",
    match: /SUGGESTION_ICON_CLASS|(?:text|bg)-\[#[0-9a-fA-F]{6}\]/,
  },
  {
    file: "components/chat/AnimatedOrb.tsx",
    reason: "品牌球体的渐变色序列，本身就是视觉标识而非界面语义色",
    match: /#[0-9a-fA-F]{6}/,
  },
  {
    file: "components/GeneralInput/ContextRing.tsx",
    reason: "上下文用量环用 iOS 系统色（红/橙/绿）表达阈值，属于语义化状态色",
    match: /#[0-9a-fA-F]{6}/,
  },
  {
    file: "pages/Auth/liquid-glass/LiquidGlassAuth.tsx",
    reason: "液态玻璃登录页的深蓝品牌背景渐变，是该页独有的视觉资产",
    match: /#[0-9a-fA-F]{6}/,
  },
  {
    file: "components/Dialogue/TurnNavigatorMarks.tsx",
    reason: "轮次导航标记沿用聊天主色，深色模式下需固定亮度",
    match: /#[0-9a-fA-F]{6}/,
  },
  {
    file: "components/ActionPanel/FilePreviewSwitch.tsx",
    reason: "预览容器底色，与 PDF/Office 渲染器画布保持一致的固定白场",
    match: /#[0-9a-fA-F]{6}/,
  },
  {
    file: "components/ActionPanel/FileRenderer.tsx",
    reason: "同上：预览画布固定底色",
    match: /#[0-9a-fA-F]{6}/,
  },
  {
    file: "utils/constants.ts",
    reason: "推荐问题的品牌主色常量",
    match: /#[0-9a-fA-F]{6}/,
  },
  {
    file: "pages/WorkspaceImageGeneration/utils.ts",
    reason: "图像生成结果的色值解析，处理的是用户数据不是界面色",
    match: /#[0-9a-fA-F]{6}/,
  },
  {
    file: "components/ActionPanel/codeViewer/utils.ts",
    reason: "代码高亮主题色映射",
    match: /#[0-9a-fA-F]{6}/,
  },
  {
    file: "components/ChatView/TimelineDebugPanel.tsx",
    reason:
      "开发者时间线诊断浮层是固定深色终端皮肤（仅在 debug 开关下渲染），不跟随主题",
    match: /(?:text|bg|border)-(?:amber|zinc)-/,
  },
];

const walk = async (dir) => {
  const out = [];
  for (const entry of await readdir(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) {
      out.push(...(await walk(full)));
    } else if (EXT.has(path.extname(entry.name))) {
      out.push(full);
    }
  }
  return out;
};

const rel = (p) => path.relative(ROOT, p).replaceAll("\\", "/");

const isSkipped = (file) => SKIP_PATH.some((prefix) => file.startsWith(prefix));

const isAllowed = (file, line) =>
  ALLOW.some((rule) => rule.file === file && rule.match.test(line));

const scanFile = async (file) => {
  const name = rel(file);
  if (name.endsWith(".test.ts") || name.endsWith(".test.tsx")) return null;
  if (name === "global.css") return null; // token 定义处
  if (isSkipped(name)) return null;

  const violations = [];
  const rawText = await readFile(file, "utf8");
  // CSS 块注释里引用时长（如「900ms 闪烁」说明）不是声明：剥注释保行号，
  // 否则批次 E 的 CSS 裸毫秒规则会误伤文档。TS 侧不剥（字符串里可能含 /*）。
  const text = name.endsWith(".css")
    ? rawText.replace(/\/\*[\s\S]*?\*\//g, (m) => m.replace(/[^\n]/g, " "))
    : rawText;
  const lines = text.split("\n");
  lines.forEach((line, i) => {
    if (isAllowed(name, line)) return;
    // 注释里常引用第三方库源码片段（如 `background-color:#0000`），
    // 那是文档证据，不是本项目的样式声明。
    const code = line.trim();
    if (code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")) {
      return;
    }
    const collect = (re, hint = "") => {
      for (const hit of line.matchAll(re)) {
        violations.push({ file: name, line: i + 1, text: hit[0], hint });
      }
    };
    collect(PALETTE_RE);
    collect(HEX_RE);
    collect(CN_IMPORT.re, CN_IMPORT.hint);
    for (const rule of MOTION_HARDCODED) collect(rule.re, rule.hint);
    // 批次 E 扩围：CSS 裸毫秒/秒（transition/animation/delay/calc 步进全形态）。
    // 0s/0ms 是 visibility 切换的通行写法放行；token 定义在 global.css（已跳过）。
    if (name.endsWith(".css")) {
      for (const hit of line.matchAll(/(?<![\w.-])(\d+(?:\.\d+)?)(ms|s)\b/g)) {
        if (Number(hit[1]) === 0) continue;
        violations.push({
          file: name,
          line: i + 1,
          text: hit[0],
          hint: "CSS 裸时长 → var(--duration-*) / var(--stagger-step) / var(--loop-*)（时长真相源 lib/motion.ts）",
        });
      }
    }
    for (const rule of TYPO_HARDCODED) collect(rule.re, rule.hint);
    // 字阶批（2026-12-22）：ui 原语禁止 Tailwind 原生字号档，它们不随
    // --ui-font-size 旋钮缩放；一律换 text-ui-*（xs=10 仅徽章/快捷键）。
    if (name.startsWith("components/ui/") && name.endsWith(".tsx")) {
      collect(
        /(?<![\w-])text-(?:xs|sm|base|lg|xl)\b/g,
        "ui 原语原生字号 → text-ui-sm(12) / text-ui-caption(13) / text-ui-base(14) / text-ui-lg(16)，快捷键用 text-ui-xs(10)"
      );
    }
    collect(/text-\[0\.8rem\]/g, "text-[0.8rem](12.8px 阶梯外) → text-ui-caption(13)");
    // 阶段1：业务代码禁止任意值直引 chat/color/status 变量，必须用语义工具类
    // （text-chat-text / bg-danger-soft / text-action …，注册在 global.css @theme inline）。
    // 登录页按产品决策不改造，豁免。
    if (name.endsWith(".tsx") && !name.startsWith("pages/Auth/")) {
      collect(
        /-\[var\(--(?:chat|color|status)-(?!sidebar-width)[a-z0-9-]+\)\]/g,
        "任意值直引变量 → 语义工具类（text-chat-text / bg-chat-surface / text-action 等）"
      );
    }
  });
  return violations;
};

/**
 * 计数门禁（2026-12-22 表单治理批）：四类存量只降不升。
 * 基线是落地当天的实测值；改小了就把基线一并改小，禁止调大。
 * 例外：2026-12-24 架构降熵 P0 批次1（主 CI 门禁）曾把 nativeTitle
 * 126→155 重置到当日实测值承认回潮；同日动效批次 E 已清到 110，
 * 合并基线取更低的 110，此后只许改小，禁止再调大。
 * - fontMedium：font-medium 类 + CSS font-weight:500（防绕过类名计数）
 * - xsLabel3：text-ui-xs(10px) 与 label-3 弱色同行（DESIGN §16 明文禁止新增）
 * - rounded2xl：rounded-2xl(22px dialog 档) 串档使用
 * - maxWOffLadder：容器阶梯（760/920/1180/1400 或 --container-*）外的 max-w
 * - nativeTitle：JSX title= 属性（原生 title 与组件 title prop 混计，
 *   2026-12-22 对称降噪批从 171 降到 126 后冻结，2026-12-24 动效
 *   批次 E 换 SimpleTooltip/删冗余从 155 降到 110；新增提示走
 *   SimpleTooltip，组件 prop 的 title 也计入以防借道回涨）
 */
const COUNT_BASELINES = {
  fontMedium: 21,
  xsLabel3: 0,
  rounded2xl: 1,
  maxWOffLadder: 77,
  nativeTitle: 110,
};

const countDebt = async (files) => {
  const counts = { fontMedium: 0, xsLabel3: 0, rounded2xl: 0, maxWOffLadder: 0, nativeTitle: 0 };
  for (const file of files) {
    const name = rel(file);
    if (name.endsWith(".test.ts") || name.endsWith(".test.tsx")) continue;
    if (name === "global.css" || isSkipped(name)) continue;
    // 先剥块注释：注释里引用类名（如 composer 例外说明）不算存量。
    const text = (await readFile(file, "utf8")).replace(/\/\*[\s\S]*?\*\//g, "");
    const lines = text.split("\n");
    for (const line of lines) {
      const code = line.trim();
      if (code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")) {
        continue;
      }
      counts.fontMedium += [...line.matchAll(/\bfont-medium\b/g)].length;
      counts.fontMedium += [...line.matchAll(/font-weight:\s*500\b/g)].length;
      if (
        line.includes("text-ui-xs") &&
        /text-chat-text-muted|text-foreground-subtlest|text-text-faint|label-3|apple-label-3/.test(line)
      ) {
        counts.xsLabel3 += 1;
      }
      counts.rounded2xl += [...line.matchAll(/\brounded-2xl\b/g)].length;
      for (const hit of line.matchAll(/max-w-\[([^\]]+)\]/g)) {
        const value = hit[1];
        if (value.includes("var(--container")) continue;
        const px = value.match(/^(\d+)px$/);
        if (px && ["760", "920", "1180", "1400"].includes(px[1])) continue;
        counts.maxWOffLadder += 1;
      }
      counts.maxWOffLadder += [
        ...line.matchAll(/\bmax-w-(?:xs|sm|md|lg|xl|2xl|3xl|4xl|5xl|6xl|7xl)\b/g),
      ].length;
      if (name.endsWith(".tsx")) {
        counts.nativeTitle += [...line.matchAll(/\stitle=(?:\{|")/g)].length;
      }
    }
  }
  return counts;
};

const main = async () => {
  const files = await walk(ROOT);
  const violations = [];
  let scanned = 0;

  // Keep bounded concurrency while preserving file and line order in diagnostics.
  const scanConcurrency = 16;
  for (let offset = 0; offset < files.length; offset += scanConcurrency) {
    const chunk = files.slice(offset, offset + scanConcurrency);
    const results = await Promise.all(chunk.map(scanFile));
    for (const fileViolations of results) {
      if (fileViolations === null) continue;
      scanned++;
      violations.push(...fileViolations);
    }
  }

  // Tailwind 的 JS 配置在 src 之外，不会被 walk 扫到；单独守住
  // 「主题色只来自 CSS token」这条底线，避免再长出第二套主色。
  const configPath = path.resolve(import.meta.dirname, "..", "tailwind.config.js");
  const configLines = (await readFile(configPath, "utf8")).split("\n");
  configLines.forEach((line, i) => {
    const code = line.trim();
    if (code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")) {
      return;
    }
    for (const hit of line.matchAll(HEX_RE)) {
      violations.push({
        file: "../tailwind.config.js",
        line: i + 1,
        text: hit[0],
        hint: "主题色请定义在 global.css 的 @theme / :root，不要在 JS 配置里硬编码颜色",
      });
    }
  });

  const counts = await countDebt(files);
  for (const [key, baseline] of Object.entries(COUNT_BASELINES)) {
    if (counts[key] > baseline) {
      violations.push({
        file: "(计数门禁)",
        line: 0,
        text: `${key} ${counts[key]} > 基线 ${baseline}`,
        hint: "存量只降不升：改掉新增处，或先清存量再把基线改小（禁止调大基线）",
      });
    }
  }

  if (violations.length === 0) {
    console.log(
      `✓ design tokens: 0 violations (${scanned} files scanned; ` +
        `counts fontMedium=${counts.fontMedium}/${COUNT_BASELINES.fontMedium} ` +
        `xsLabel3=${counts.xsLabel3}/${COUNT_BASELINES.xsLabel3} ` +
        `rounded2xl=${counts.rounded2xl}/${COUNT_BASELINES.rounded2xl} ` +
        `maxWOffLadder=${counts.maxWOffLadder}/${COUNT_BASELINES.maxWOffLadder} ` +
        `nativeTitle=${counts.nativeTitle}/${COUNT_BASELINES.nativeTitle})`
    );
    return;
  }

  console.error(`✗ design tokens: ${violations.length} violation(s)\n`);
  for (const v of violations) {
    console.error(
      `  ${v.file}:${v.line}  ${v.text}${v.hint ? `\n      → ${v.hint}` : ""}`
    );
  }
  console.error(
    "\n修复：改用语义 token（如 var(--chat-text-soft) / text-foreground-subtle），" +
      "\n或在 scripts/check-design-tokens.mjs 的 ALLOW 中登记品牌色例外并写明理由。"
  );
  process.exit(1);
};

main().catch((error) => {
  console.error(error);
  process.exit(1);
});
