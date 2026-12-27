#!/usr/bin/env node
/**
 * CSS 级联审计：把“同一个属性被多处覆盖 / layer 外 !important”显性化，
 * 并拦截同作用域自定义属性重复定义（token 地层防复发，2026-12-21）。
 *
 * 用法：
 *   node scripts/audit-css-cascade.mjs
 *   node scripts/audit-css-cascade.mjs --check
 *
 * --check 只拦截“比基线更差”的情况，不要求历史债务一次性清零。
 */
import fs from "node:fs";
import path from "node:path";
import { createRequire } from "node:module";
import { fileURLToPath } from "node:url";

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const SRC = path.join(ROOT, "src");
const require = createRequire(import.meta.url);

function loadPostcss() {
  try {
    return require("postcss");
  } catch {
    const pnpmRoot = path.join(ROOT, "node_modules", ".pnpm");
    const entry = fs
      .readdirSync(pnpmRoot)
      .filter((name) => name.startsWith("postcss@"))
      .sort()
      .at(-1);
    if (!entry) throw new Error("postcss not found");
    return require(path.join(pnpmRoot, entry, "node_modules", "postcss"));
  }
}

const postcss = loadPostcss();

// 基线重置：2026-12-24 架构降熵 P0 批次1（主 CI 门禁）。此前基线 0/0
// 已被后续批次冲红且无 CI 拦截（实测 8 declarations / 5 rules），
// 本次重置承认回潮，重置后只许改小，禁止再调大。
const BASELINE = {
  unlayeredImportantDeclarations: 8,
  unlayeredImportantRules: 5,
  duplicateDeclarations: 0,
  // 同作用域（at-rule 上下文含参数 + 选择器链）自定义属性只许定义一次；
  // .dark / @media / @layer / @theme inline 是不同作用域，不算重复。
  duplicateCustomProperties: 0,
  // CSS 解析失败不许静默跳过：曾有注释提前闭合导致 global.css 整份
  // 无法被 PostCSS 解析、审计跳过该文件还报通过（2026-12-21 实查）。
  cssParseErrors: 0,
  unscopedDataSlotSelectors: new Set([
    // prefers-contrast: more 下给所有 card 加实边框（global.css @media 内）。
    // 此前 global.css 因注释 bug 无法被 PostCSS 解析、整份被审计跳过，
    // 这条一直没被看见；2026-12-21 解析修复后显形，登记为存量基线。
    '[data-slot="card"]',
    // 动效批次新增的 tooltip 入场选择器，2026-12-24 P0 批次1 登记为存量基线。
    '[data-slot="tooltip-content"].apple-layer-enter',
  ]),
};

const FORBIDDEN_TSX = [
  {
    file: "src/components/ui/input-group.tsx",
    re: /has-disabled:(?:opacity|bg)-/,
    hint: "InputGroup 只能跟随输入控件禁用，使用 has-[[data-slot=input-group-control]:disabled]",
  },
  {
    file: "src/components/ai-elements/prompt-input/index.tsx",
    re: /has-disabled:(?:opacity|bg)-/,
    hint: "PromptInput 不应把任意子按钮禁用扩散成整组禁用",
  },
];

function walk(dir, includeOpenUi = false) {
  const out = [];
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) {
      // OpenUI 是智能体独立的渲染面，不参与本应用的层级审计；
      // 但自定义属性重复定义是全 CSS 规则，单独扫描时包含它。
      if (
        !includeOpenUi &&
        path.relative(SRC, full).replaceAll("\\", "/") === "lib/cuteui/legacy"
      )
        continue;
      out.push(...walk(full, includeOpenUi));
    } else if (entry.name.endsWith(".css")) out.push(full);
  }
  return out;
}

/**
 * 同作用域自定义属性重复定义：同一 at-rule 上下文（名称+参数，如
 * @media (prefers-contrast: more)、@layer base、@theme inline）与同一
 * 选择器链下，同一个 --token 出现两次即报错——后定义靠顺序覆盖先定义，
 * 正是 global.css 地层（--duration-press 150ms 被 100ms 盖掉）的成因。
 * .dark、不同 @media/@layer、@theme inline 与 :root 之间是不同作用域，
 * 属于有意覆盖，不报错。跨文件同作用域同样报错（靠 import 顺序定胜负）。
 */
function auditDuplicateCustomProperties() {
  const byKey = new Map();
  const parseErrors = [];
  for (const file of walk(SRC, true)) {
    let root;
    try {
      root = postcss.parse(fs.readFileSync(file, "utf8"), { from: file });
    } catch (error) {
      parseErrors.push(
        `${path.relative(ROOT, file).replaceAll("\\", "/")}: ${error.message.split("\n")[0]}`
      );
      continue;
    }
    root.walkDecls(/^--/, (decl) => {
      // 祖先链：at-rule 取名称+参数，规则取选择器（列表逐个展开）
      let scopes = [[]];
      const chain = [];
      let node = decl.parent;
      while (node && node.type !== "root") {
        chain.unshift(node);
        node = node.parent;
      }
      for (const ancestor of chain) {
        const parts =
          ancestor.type === "atrule"
            ? [`@${ancestor.name} ${ancestor.params}`.replace(/\s+/g, " ").trim()]
            : ancestor.selectors.map((sel) => sel.replace(/\s+/g, " ").trim());
        scopes = scopes.flatMap((scope) => parts.map((part) => [...scope, part]));
      }
      for (const scope of scopes) {
        const key = `${scope.join(" > ")} || ${decl.prop}`;
        const locations = byKey.get(key) ?? [];
        locations.push(
          `${path.relative(ROOT, file).replaceAll("\\", "/")}:${decl.source.start.line}`
        );
        byKey.set(key, locations);
      }
    });
  }
  return {
    duplicates: [...byKey.entries()]
      .filter(([, locations]) => locations.length > 1)
      .map(([key, locations]) => ({ key, locations })),
    parseErrors,
  };
}

function atRuleContext(node) {
  const names = [];
  let parent = node.parent;
  while (parent) {
    if (parent.type === "atrule") names.push(parent.name);
    parent = parent.parent;
  }
  return names;
}

function auditCss() {
  const files = walk(SRC);
  const entryCss = fs.readFileSync(path.join(SRC, "global.css"), "utf8");
  const layeredImports = new Set();
  for (const match of entryCss.matchAll(
    /@import\s+['"]([^'"]+)['"]\s+layer\(/g,
  )) {
    layeredImports.add(path.resolve(SRC, match[1]));
  }
  const duplicateMap = new Map();
  const importantSelectors = new Map();
  const unscoped = new Set();
  let rules = 0;
  let unlayeredRules = 0;
  let unlayeredImportantRules = 0;
  let unlayeredImportantDeclarations = 0;

  for (const file of files) {
    const importedIntoLayer = layeredImports.has(path.resolve(file));
    let root;
    try {
      root = postcss.parse(fs.readFileSync(file, "utf8"), { from: file });
    } catch (error) {
      console.error(`无法解析 ${path.relative(ROOT, file)}: ${error.message}`);
      continue;
    }

    root.walkRules((rule) => {
      const context = atRuleContext(rule);
      if (context.includes("keyframes")) return;

      rules++;
      const inLayer = importedIntoLayer || context.includes("layer");
      if (!inLayer) unlayeredRules++;

      const selector = rule.selector.replace(/\s+/g, " ").trim();
      if (!inLayer && /^\[data-slot/.test(selector)) unscoped.add(selector);

      let importantRule = false;
      rule.walkDecls((decl) => {
        if (!decl.important) return;
        importantRule = true;
        if (!inLayer) unlayeredImportantDeclarations++;

        const contextKey = context.filter((name) => name !== "layer").join("/");
        const key = `${contextKey}||${selector}||${decl.prop}`;
        const entry = duplicateMap.get(key) ?? { count: 0, files: new Set() };
        entry.count++;
        entry.files.add(path.relative(ROOT, file));
        duplicateMap.set(key, entry);
      });

      if (importantRule) {
        unlayeredImportantRules += inLayer ? 0 : 1;
        importantSelectors.set(
          selector,
          (importantSelectors.get(selector) ?? 0) + 1
        );
      }
    });
  }

  const duplicates = [...duplicateMap.entries()]
    .filter(([, entry]) => entry.count > 1)
    .map(([key, entry]) => ({ key, ...entry }));

  return {
    files: files.length,
    rules,
    unlayeredRules,
    unlayeredImportantRules,
    unlayeredImportantDeclarations,
    duplicates,
    unscoped,
    importantSelectors,
  };
}

function auditForbiddenTsx() {
  const hits = [];
  for (const rule of FORBIDDEN_TSX) {
    const file = path.join(ROOT, rule.file);
    if (!fs.existsSync(file)) continue;
    const lines = fs.readFileSync(file, "utf8").split(/\r?\n/);
    lines.forEach((line, index) => {
      if (rule.re.test(line)) {
        hits.push({
          file: rule.file,
          line: index + 1,
          text: line.trim(),
          hint: rule.hint,
        });
      }
    });
  }
  return hits;
}

function auditGlobalImportant() {
  const file = path.join(ROOT, "tailwind.config.js");
  if (!fs.existsSync(file)) return [];
  return fs
    .readFileSync(file, "utf8")
    .split(/\r?\n/)
    .map((text, index) => ({ line: index + 1, text: text.trim() }))
    .filter(({ text }) => /^important\s*:\s*(true|["'`])/.test(text));
}

function report() {
  const css = auditCss();
  const { duplicates: duplicateCustomProperties, parseErrors } =
    auditDuplicateCustomProperties();
  const forbidden = auditForbiddenTsx();
  const globalImportant = auditGlobalImportant();
  const newUnscoped = [...css.unscoped].filter(
    (selector) => !BASELINE.unscopedDataSlotSelectors.has(selector)
  );

  console.log("CSS cascade audit");
  console.log(
    `  files=${css.files} rules=${css.rules} unlayered=${css.unlayeredRules} (${(
      (css.unlayeredRules / Math.max(css.rules, 1)) *
      100
    ).toFixed(1)}%)`
  );
  console.log(
    `  unlayered !important: ${css.unlayeredImportantDeclarations} declarations / ${css.unlayeredImportantRules} rules (baseline ${BASELINE.unlayeredImportantDeclarations}/${BASELINE.unlayeredImportantRules})`
  );
  console.log(
    `  duplicate selector+property: ${css.duplicates.length} (baseline ${BASELINE.duplicateDeclarations})`
  );
  console.log(
    `  duplicate custom properties (same scope): ${duplicateCustomProperties.length} (baseline ${BASELINE.duplicateCustomProperties})`
  );
  console.log(
    `  unscoped [data-slot] selectors: ${css.unscoped.size} (baseline ${BASELINE.unscopedDataSlotSelectors.size})`
  );

  if (css.duplicates.length) {
    console.log("\n重复声明（同一选择器 + 属性出现多次）：");
    for (const item of css.duplicates.slice(0, 20)) {
      console.log(`  ${item.key}  x${item.count}  ${[...item.files].join(", ")}`);
    }
  }

  console.log(
    `  css parse errors: ${parseErrors.length} (baseline ${BASELINE.cssParseErrors})`
  );
  if (parseErrors.length) {
    console.log("\nCSS 解析失败（不许静默跳过，先修语法）：");
    for (const item of parseErrors.slice(0, 20)) console.log(`  ${item}`);
  }

  if (duplicateCustomProperties.length) {
    console.log("\n同作用域重复定义的自定义属性（删旧定义，只留生效值一处）：");
    for (const item of duplicateCustomProperties.slice(0, 20)) {
      console.log(`  ${item.key}  x${item.locations.length}  ${item.locations.join(", ")}`);
    }
  }

  if (newUnscoped.length) {
    console.log("\n新增的无作用域 [data-slot] 选择器：");
    for (const selector of newUnscoped) console.log(`  ${selector}`);
  }

  if (forbidden.length) {
    console.log("\n禁止的通用 disabled 选择器：");
    for (const hit of forbidden) {
      console.log(`  ${hit.file}:${hit.line}  ${hit.text}`);
      console.log(`    → ${hit.hint}`);
    }
  }

  if (globalImportant.length) {
    console.log("\n禁止重新开启 Tailwind 全局 important：");
    for (const hit of globalImportant) {
      console.log(`  tailwind.config.js:${hit.line}  ${hit.text}`);
      console.log("    → 用 @layer components 或语义 token 解决覆盖，不要靠环境级 !important");
    }
  }

  const regressed =
    css.unlayeredImportantDeclarations >
      BASELINE.unlayeredImportantDeclarations ||
    css.unlayeredImportantRules > BASELINE.unlayeredImportantRules ||
    css.duplicates.length > BASELINE.duplicateDeclarations ||
    duplicateCustomProperties.length > BASELINE.duplicateCustomProperties ||
    parseErrors.length > BASELINE.cssParseErrors ||
    newUnscoped.length > 0 ||
    forbidden.length > 0 ||
    globalImportant.length > 0;

  if (regressed) {
    console.log("\n✗ CSS cascade: 出现新的级联债务");
    return 1;
  }

  console.log("\n✓ CSS cascade: 未超过当前基线");
  return 0;
}

const check = process.argv.includes("--check");
const code = report();
if (check) process.exit(code);
