/**
 * UI 存量债务计数门禁（2026-12-23 ⑤批门禁扩围）。
 *
 * 与 check-design-tokens.mjs 的计数门禁同一口径：存量只降不升，
 * 基线是落地当天实测值；清掉存量后把基线一并改小，禁止调大。
 * 指标选可静态计数、且残留报告点名的项：
 *   - ringAll：ring- 出现次数（④批 TaskReview 药丸墙清掉后 164→77；
 *     focus ring 等语义例外也在内，靠只降不升防回涨）
 *   - transitionAll：transition-all（已清零，防新增）
 *   - backdropBlur：backdrop-blur 毛玻璃（浮层材质例外在内，防扩散到卡片）
 *   - rounded3xl：rounded-3xl，圆角阶梯 dialog22/卡片18/菜单14/
 *     输入11/chip8 之外，串档使用。例外登记（2026-12-24 王批准）：
 *     Hotspot 阅读站（pages/Hotspot/Public/）是阅读型页面，
 *     超大卡片/整页容器用大圆角，登记为正式例外不计数；
 *     例外外新增仍计数。
 *   - halfSpacing：p-3.5 / gap-1.5 等半档间距。不查绝对存量
 *     （2026-12-24 王批准改查增量：半档是 Tailwind 正常刻度，
 *     绝对计数惩罚项目长大）；只查本次变更相对基线 ref 的净增量，
 *     净增 > 0 才红。基线 ref 由 UI_DEBT_BASE_REF / --base= 指定，
 *     缺省 HEAD（查未提交变更）；CI 传 PR base / push before。
 *   - arbitraryRoundedOffLadder：rounded-[Npx] 且 N 不在阶梯
 *     {5,8,11,14,18,22,26} 内
 *   - deadKeyframes：@keyframes 定义了但全 src 无引用
 *
 * 计数口径与 check-design-tokens 一致：跳过测试文件、global.css
 * （token 定义处）与非 UI 皮肤目录，剥块注释、跳注释行。
 * deadKeyframes 例外：定义与引用都扫全 src（含 global.css），
 * 否则 token 层定义的动画会被误判。
 *
 * 用法：node scripts/check-ui-debt.mjs [--print]
 * 无 shebang：本文件被 check-ui-debt.test.mjs 直接 import 测计数口径，
 * vitest transform 不剥 shebang 会 SyntaxError；调用恒经 node 执行，
 * shebang 本就用不上，勿加回。
 *   --print 只打印当前计数（调基线前实测用），不做门禁判定。
 * 退出码 1 表示某指标超过基线。
 */
import { execFile } from "node:child_process";
import { readdir, readFile } from "node:fs/promises";
import { promisify } from "node:util";
import path from "node:path";
import { pathToFileURL } from "node:url";

const ROOT = path.resolve(import.meta.dirname, "..", "src");
const EXT = new Set([".ts", ".tsx", ".css"]);

const SKIP_PATH = [
  "assets/styles/github-markdown.css",
  "lib/openui/",
  "components/DataChat/",
  "components/genui/GenUiModel3D.tsx",
  "lib/webElementPicker/",
  "lib/promptContexts/",
  // 热点阅读站 1:1 复刻 AIHOT（2026-12-26 王要求）：作用域隔离的独立设计
  // 系统，ring/backdrop-blur/半档间距是原版形态的一部分，不计入主界面债务。
  "styles/hotspot.css",
  "pages/Hotspot/",
];

/**
 * 基线：2026-12-24 按王批准清回 2026-12-23 ⑤批旧基线，
 * 不再重置承认回潮（架构降熵 P0 的重置值 ring66/backdrop14/
 * rounded3xl12/arb10 已撤销）：
 *   - ringAll 66→59（删 3 处无操作 ring-0，ReadingControls
 *     焦点环改走 --focus-ring token，低于旧基线 62）
 *   - backdropBlur 14→12（删 backdrop-blur-none 与 /98 底色上
 *     无意义的 blur，回到旧基线 12）
 *   - rounded3xl 12→2（Hotspot 阅读站 10 处登记例外，
 *     例外外存量 2 回到旧基线 2）
 *   - arbitraryRoundedOffLadder 10→5（5 处 rounded-[10px]
 *     收敛到阶梯 11px，回到旧基线 5）
 *   - halfSpacing 绝对基线 629 撤销，改查增量（见文件头）
 * 清掉存量后把基线一并改小，禁止调大。
 */
export const BASELINES = {
  ringAll: 57,
  transitionAll: 0,
  backdropBlur: 11,
  rounded3xl: 2,
  arbitraryRoundedOffLadder: 5,
  deadKeyframes: 0,
};

/** rounded-3xl 登记例外前缀（相对 src/）：Hotspot 阅读站大圆角。 */
export const ROUNDED_3XL_EXEMPT_PREFIXES = ["pages/Hotspot/Public/"];

const HINTS = {
  ringAll: "分隔改 hairline border，状态色改 border-*/bg tint；focus ring 走 --focus-ring token",
  transitionAll: "改 transition-colors / transition-transform 等具名过渡",
  backdropBlur: "毛玻璃只留浮层材质；卡片/区块改实色面 + hairline（open canvas）",
  rounded3xl: "圆角阶梯 dialog22(rounded-[22px]) / 卡片18(rounded-xl) / 菜单14(rounded-lg) / 输入11(rounded-md) / chip8(rounded-sm)",
  halfSpacing: "本次变更半档间距净增：新代码用整档（p-3/p-4、gap-1/gap-2），或在同变更里清掉等量存量半档",
  arbitraryRoundedOffLadder: "任意值圆角改阶梯档位 {5,8,11,14,18,22,26}px 对应的 rounded-* 类",
  deadKeyframes: "删掉无引用的 @keyframes，或把引用接回去",
};

const RADIUS_LADDER = new Set([5, 8, 11, 14, 18, 22, 26]);

const HALF_SPACING_RE =
  /\b(?:p|m|gap|space-[xy]|inset|top|bottom|left|right)[trblxy]?-(?:0\.5|1\.5|2\.5|3\.5)\b/g;

const countHalfSpacing = (line) => [...line.matchAll(HALF_SPACING_RE)].length;

/**
 * 半档间距增量：解析 git diff 文本，新增行计数减删除行计数。
 * 净增 > 0 才算回潮；搬移代码（增删等量）不误报。纯函数供单测。
 */
export function countHalfSpacingDelta(diffText) {
  let added = 0;
  let removed = 0;
  for (const line of diffText.split("\n")) {
    if (line.startsWith("+++") || line.startsWith("---")) continue;
    if (line.startsWith("+")) added += countHalfSpacing(line.slice(1));
    else if (line.startsWith("-")) removed += countHalfSpacing(line.slice(1));
  }
  return { added, removed, net: added - removed };
}

/** 单文件文本（已剥块注释、逐行去注释行后）的指标计数，纯函数供单测。 */
export function countMetricsInText(text) {
  const counts = {
    ringAll: 0,
    transitionAll: 0,
    backdropBlur: 0,
    rounded3xl: 0,
    halfSpacing: 0,
    arbitraryRoundedOffLadder: 0,
  };
  const stripped = text.replace(/\/\*[\s\S]*?\*\//g, "");
  for (const line of stripped.split("\n")) {
    const code = line.trim();
    if (code.startsWith("//") || code.startsWith("*")) continue;
    counts.ringAll += [...line.matchAll(/ring-/g)].length;
    counts.transitionAll += [...line.matchAll(/\btransition-all\b/g)].length;
    counts.backdropBlur += [...line.matchAll(/backdrop-blur/g)].length;
    counts.rounded3xl += [...line.matchAll(/\brounded-3xl\b/g)].length;
    counts.halfSpacing += countHalfSpacing(line);
    for (const hit of line.matchAll(/rounded-\[(\d+)px\]/g)) {
      if (!RADIUS_LADDER.has(Number(hit[1]))) {
        counts.arbitraryRoundedOffLadder += 1;
      }
    }
  }
  return counts;
}

/** 定义了但无引用的 keyframes 名单，纯函数供单测。 */
export function findDeadKeyframes(cssTexts, allTexts) {
  const defined = new Set();
  for (const text of cssTexts) {
    for (const hit of text.matchAll(/@keyframes\s+([\w-]+)/g)) {
      defined.add(hit[1]);
    }
  }
  const haystack = allTexts.join("\n");
  return [...defined].filter((name) => {
    const refs = [...haystack.matchAll(new RegExp(`\\b${name}\\b`, "g"))].length;
    // 定义处本身算 1 次；只有定义、无引用即死动画
    return refs <= 1;
  });
}

const walk = async (dir) => {
  const out = [];
  for (const entry of await readdir(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) out.push(...(await walk(full)));
    else if (EXT.has(path.extname(entry.name))) out.push(full);
  }
  return out;
};

const rel = (p) => path.relative(ROOT, p).replaceAll("\\", "/");

export async function collectCounts() {
  const files = await walk(ROOT);
  const totals = {
    ringAll: 0,
    transitionAll: 0,
    backdropBlur: 0,
    rounded3xl: 0,
    halfSpacing: 0,
    arbitraryRoundedOffLadder: 0,
    deadKeyframes: 0,
    rounded3xlExempt: 0,
  };
  const cssTexts = [];
  const allTexts = [];
  for (const file of files) {
    const name = rel(file);
    const text = await readFile(file, "utf8");
    allTexts.push(text);
    if (name.endsWith(".css")) cssTexts.push(text);
    if (name.endsWith(".test.ts") || name.endsWith(".test.tsx")) continue;
    if (name === "global.css") continue;
    if (SKIP_PATH.some((prefix) => name.startsWith(prefix))) continue;
    const counts = countMetricsInText(text);
    const roundedExempt = ROUNDED_3XL_EXEMPT_PREFIXES.some((prefix) =>
      name.startsWith(prefix)
    );
    for (const key of Object.keys(counts)) {
      if (key === "rounded3xl" && roundedExempt) {
        totals.rounded3xlExempt += counts[key];
      } else {
        totals[key] += counts[key];
      }
    }
  }
  totals.deadKeyframes = findDeadKeyframes(cssTexts, allTexts).length;
  return totals;
}

const execFileAsync = promisify(execFile);

/**
 * 半档间距增量实测：git diff <base> -- src 的增删行 + 未跟踪新文件
 * 全量计入新增。base 无效（如 push 首提交 before 全零）回退 HEAD；
 * 不在 git 仓库时返回 null 跳过增量检查（绝对指标照常查）。
 */
export async function collectHalfSpacingDelta() {
  const uiRoot = path.resolve(import.meta.dirname, "..");
  const argBase = process.argv
    .find((arg) => arg.startsWith("--base="))
    ?.slice("--base=".length);
  let base = argBase || process.env.UI_DEBT_BASE_REF || "HEAD";
  const git = (args) =>
    execFileAsync("git", args, { cwd: uiRoot, maxBuffer: 64 * 1024 * 1024 });
  try {
    await git(["rev-parse", "--verify", "--quiet", `${base}^{commit}`]);
  } catch {
    base = "HEAD";
  }
  try {
    const { stdout: diff } = await git([
      "diff",
      "--unified=0",
      base,
      "--",
      "src",
      ":(exclude)src/pages/Hotspot",
      ":(exclude)src/styles/hotspot.css",
    ]);
    const delta = countHalfSpacingDelta(diff);
    const { stdout: untracked } = await git([
      "ls-files",
      "--others",
      "--exclude-standard",
      "--",
      "src",
    ]);
    for (const file of untracked.split("\n").filter(Boolean)) {
      if (!EXT.has(path.extname(file))) continue;
      if (file.endsWith(".test.ts") || file.endsWith(".test.tsx")) continue;
      if (file.startsWith("src/pages/Hotspot/") || file === "src/styles/hotspot.css") continue;
      const text = await readFile(path.join(uiRoot, file), "utf8");
      delta.added += countMetricsInText(text).halfSpacing;
    }
    delta.net = delta.added - delta.removed;
    return { ...delta, base };
  } catch {
    return null;
  }
}

const main = async () => {
  const counts = await collectCounts();
  const halfDelta = await collectHalfSpacingDelta();
  if (process.argv.includes("--print")) {
    console.log(JSON.stringify({ ...counts, halfSpacingDelta: halfDelta }, null, 2));
    return;
  }
  const over = Object.entries(BASELINES).filter(
    ([key, baseline]) => counts[key] > baseline
  );
  const halfOver = halfDelta !== null && halfDelta.net > 0;
  if (over.length === 0 && !halfOver) {
    console.log(
      "✓ ui debt: counts " +
        Object.entries(BASELINES)
          .map(([key, baseline]) => `${key}=${counts[key]}/${baseline}`)
          .join(" ") +
        ` rounded3xlExempt=${counts.rounded3xlExempt}` +
        (halfDelta
          ? ` halfSpacingDelta=${halfDelta.net} (base=${halfDelta.base})`
          : " halfSpacingDelta=skipped")
    );
    return;
  }
  console.error(`✗ ui debt: ${over.length} 项指标超过基线${halfOver ? " + 半档间距增量回潮" : ""}（存量只降不升）\n`);
  for (const [key, baseline] of over) {
    console.error(`  ${key} ${counts[key]} > 基线 ${baseline}\n      → ${HINTS[key]}`);
  }
  if (halfOver) {
    console.error(
      `  halfSpacing 本次变更净增 ${halfDelta.net}（新增 ${halfDelta.added} - 删除 ${halfDelta.removed}，base=${halfDelta.base}）\n      → ${HINTS.halfSpacing}`
    );
  }
  console.error(
    "\n修复：改掉新增处；若是清存量后计数变小，把 scripts/check-ui-debt.mjs 的基线改小（禁止调大）。"
  );
  process.exit(1);
};

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main().catch((error) => {
    console.error(error);
    process.exit(1);
  });
}
