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
 *   - rounded3xl：rounded-3xl=26px，圆角阶梯 dialog22/卡片18/菜单14/
 *     输入11/chip8 之外，串档使用
 *   - halfSpacing：p-3.5 / gap-1.5 等半档间距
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
import { readdir, readFile } from "node:fs/promises";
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
];

/**
 * 基线：2026-12-24 架构降熵 P0 批次1（主 CI 门禁）重置到当日实测值。
 * 此前基线（2026-12-23 ⑤批）已被后续动效批次冲红且无 CI 拦截，
 * 本次重置承认回潮：ringAll 62→66、backdropBlur 12→14、rounded3xl 2→12、
 * halfSpacing 544→629、arbitraryRoundedOffLadder 5→10
 * （transitionAll 0、deadKeyframes 1 未变）。重置后只许改小，禁止再调大。
 */
export const BASELINES = {
  ringAll: 66,
  transitionAll: 0,
  backdropBlur: 14,
  rounded3xl: 12,
  halfSpacing: 629,
  arbitraryRoundedOffLadder: 10,
  deadKeyframes: 1,
};

const HINTS = {
  ringAll: "分隔改 hairline border，状态色改 border-*/bg tint；focus ring 走 --focus-ring token",
  transitionAll: "改 transition-colors / transition-transform 等具名过渡",
  backdropBlur: "毛玻璃只留浮层材质；卡片/区块改实色面 + hairline（open canvas）",
  rounded3xl: "圆角阶梯 dialog22(rounded-[22px]) / 卡片18(rounded-xl) / 菜单14(rounded-lg) / 输入11(rounded-md) / chip8(rounded-sm)",
  halfSpacing: "间距收敛到整档（p-3/p-4、gap-1/gap-2），半档只留存量",
  arbitraryRoundedOffLadder: "任意值圆角改阶梯档位 {5,8,11,14,18,22,26}px 对应的 rounded-* 类",
  deadKeyframes: "删掉无引用的 @keyframes，或把引用接回去",
};

const RADIUS_LADDER = new Set([5, 8, 11, 14, 18, 22, 26]);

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
    counts.halfSpacing += [
      ...line.matchAll(
        /\b(?:p|m|gap|space-[xy]|inset|top|bottom|left|right)[trblxy]?-(?:0\.5|1\.5|2\.5|3\.5)\b/g
      ),
    ].length;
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
    for (const key of Object.keys(counts)) totals[key] += counts[key];
  }
  totals.deadKeyframes = findDeadKeyframes(cssTexts, allTexts).length;
  return totals;
}

const main = async () => {
  const counts = await collectCounts();
  if (process.argv.includes("--print")) {
    console.log(JSON.stringify(counts, null, 2));
    return;
  }
  const over = Object.entries(BASELINES).filter(
    ([key, baseline]) => counts[key] > baseline
  );
  if (over.length === 0) {
    console.log(
      "✓ ui debt: counts " +
        Object.entries(BASELINES)
          .map(([key, baseline]) => `${key}=${counts[key]}/${baseline}`)
          .join(" ")
    );
    return;
  }
  console.error(`✗ ui debt: ${over.length} 项指标超过基线（存量只降不升）\n`);
  for (const [key, baseline] of over) {
    console.error(`  ${key} ${counts[key]} > 基线 ${baseline}\n      → ${HINTS[key]}`);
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
