import { readFileSync, readdirSync } from "node:fs";
import { resolve } from "node:path";
import { describe, expect, it } from "vitest";

import { DURATION, EASE_OUT, enterTransition, staggerDelay } from "./motion";

const read = (rel: string) =>
  readFileSync(resolve(import.meta.dirname, rel), "utf8");

const globalCss = read("../global.css");
const appSource = read("../App.tsx");
const designMd = readFileSync(
  resolve(import.meta.dirname, "../../../docs/product/DESIGN.md"),
  "utf8"
);

/** DURATION 键 → global.css 镜像 token 名。 */
const MIRROR: Record<keyof typeof DURATION, string> = {
  press: "duration-press",
  feedback: "duration-feedback",
  tooltip: "duration-tooltip",
  dropdown: "duration-dropdown",
  layerExit: "duration-layer-exit",
  panel: "duration-panel",
  panelClose: "duration-panel-close",
  modal: "duration-modal",
  message: "duration-message",
  fast: "duration-fast",
  base: "duration-base",
  slow: "duration-slow",
  quick: "duration-quick",
  intro: "duration-intro",
  reduced: "duration-reduced",
  theme: "duration-theme",
  digit: "duration-digit",
  imageReveal: "duration-image-reveal",
  morph: "duration-morph",
  sidebar: "duration-sidebar",
};

function cssDurationMs(name: string): number {
  const match = globalCss.match(new RegExp(`--${name}:\\s*(\\d+)ms`));
  if (!match) throw new Error(`global.css missing --${name}`);
  return Number(match[1]);
}

describe("动效时长单一来源（motion.ts 真相源 ↔ CSS 镜像）", () => {
  it("DURATION 每一档与 global.css --duration-* 逐值相等", () => {
    for (const [key, token] of Object.entries(MIRROR)) {
      const seconds = DURATION[key as keyof typeof DURATION];
      expect(cssDurationMs(token), `--${token}`).toBe(
        Math.round(seconds * 1000)
      );
    }
  });

  it("EASE_OUT 与 --ease-out-quart 同值", () => {
    const match = globalCss.match(
      /--ease-out-quart:\s*cubic-bezier\(([^)]+)\)/
    );
    expect(match).not.toBeNull();
    const css = match![1].split(",").map((part) => Number(part.trim()));
    expect(css).toEqual([...EASE_OUT]);
  });

  it("reduced 只有一档：120ms，且全局反馈层只用它", () => {
    expect(DURATION.reduced).toBe(0.12);
    expect(cssDurationMs("duration-reduced")).toBe(120);
    expect(globalCss).not.toContain("opacity 200ms");
    expect(globalCss).toContain(
      "transition: opacity var(--duration-reduced) ease;"
    );
  });

  it("enterTransition：reduced 退化为 120ms 纯淡入且延迟归零", () => {
    expect(enterTransition(true, undefined, 0.24)).toEqual({
      duration: DURATION.reduced,
      ease: EASE_OUT,
    });
    expect(enterTransition(false, undefined, 0.24)).toMatchObject({
      duration: DURATION.message,
      delay: 0.24,
    });
    expect(staggerDelay(100)).toBe(0.24);
    expect(staggerDelay(2, 0.06, 0.36)).toBe(0.12);
  });

  it("根部 MotionConfig reducedMotion=user 兜底 JS 位移动效", () => {
    expect(appSource).toContain('<MotionConfig reducedMotion="user">');
  });
});

describe("全局反馈层与焦点环收敛", () => {
  it("按钮过渡/按压缩放/焦点环在 @layer base 内，不压 Tailwind", () => {
    const baseStart = globalCss.indexOf("/* 全局反馈层");
    expect(baseStart).toBeGreaterThan(-1);
    // 反馈层之前的最近一个 @layer 声明必须是 base
    const before = globalCss.slice(0, baseStart);
    expect(before.lastIndexOf("@layer base")).toBeGreaterThan(
      before.lastIndexOf("@layer components")
    );
    const feedback = globalCss.slice(baseStart, baseStart + 4000);
    expect(feedback).toContain("box-shadow: var(--focus-ring);");
    expect(feedback).toContain("transform: scale(0.97);");
    expect(feedback).toContain("@media (pointer: coarse)");
    expect(feedback).toContain("min-height: 44px;");
    expect(feedback).toContain("min-width: 44px;");
  });

  it("焦点环一处定义：别名都指向 --focus-ring", () => {
    expect(globalCss).toContain("--focus-ring: 0 0 0 3px var(--focus-ring-color);");
    expect(globalCss).toContain("--p-focus-ring: var(--focus-ring);");
    expect(globalCss).toContain("--shadow-glow: var(--focus-ring);");
    expect(globalCss).toContain("--apple-ring: var(--focus-ring-color);");
    // 旧的 4px/0.18 独立定义不再存在
    expect(globalCss).not.toContain("0 0 0 4px rgba(0, 122, 255, 0.18)");
  });

  it("组件不再散写 duration 档位与旧焦点环类（危险态/ring-0 除外）", () => {
    const srcRoot = resolve(import.meta.dirname, "..");
    const offenders: string[] = [];
    const walk = (dir: string) => {
      for (const entry of readdirSync(dir, { withFileTypes: true })) {
        const full = resolve(dir, entry.name);
        if (entry.isDirectory()) walk(full);
        else if (entry.name.endsWith(".tsx") && !entry.name.includes(".test.")) {
          const source = readFileSync(full, "utf8");
          if (/\bduration-\d+\b/.test(source)) offenders.push(full);
          if (/focus-visible:ring-(?:2|3|4|\[3px\])\s+focus-visible:ring-(?:action-soft|ring\/)/.test(source))
            offenders.push(full);
        }
      }
    };
    walk(srcRoot);
    expect(offenders).toEqual([]);
  });
});

describe("DESIGN 口径与代码一致", () => {
  it("§9 桌面指针优先 28/32-36 + coarse 44，旧 ≥44 已废止", () => {
    expect(designMd).toContain("桌面指针优先");
    expect(designMd).toContain("pointer: coarse");
    expect(designMd).not.toContain("- **触控目标**：≥ 44×44px");
  });

  it("§8/§18 写明 motion.ts 是时长真相源、CSS 是镜像", () => {
    expect(designMd).toContain("时长数值只有一个真相源");
    expect(designMd).toContain("motionContract.test.ts");
  });

  it("§8 六语义角色/声部分工/月相定位/阶段文案规矩与代码口径一致（批次 E）", () => {
    expect(designMd).toContain("六个语义角色");
    expect(designMd).toContain("运行态声部分工");
    // 2026-12-25 起月相等待位取代旧单点规则：首帧与尾随两分支
    // 互斥、同一时刻只出现一处；2026-12-28 执行界面由 MoonLoader
    // 五状态黑白月球接管（thinking/working/waiting/done/error）。
    // 旧断言期待的「月相单点规则」已是被取代口径，不再作为现状。
    expect(designMd).toContain("月相等待位");
    expect(designMd).toContain("两分支互斥、同一时刻只出现一处");
    expect(designMd).not.toContain("月相单点规则");
    const moonLoader = read("../components/ui/MoonLoader.tsx");
    for (const state of ["thinking", "working", "waiting", "done", "error"]) {
      expect(moonLoader).toContain(`"${state}"`);
    }
    expect(designMd).toContain("600ms 最小驻留");
    expect(designMd).toContain("角标不翻滚");
  });

  it("[role=button]/[role=tab] 带 transition-colors 时按压过渡补回（批次 E）", () => {
    const utilities = read("../styles/motion-utilities.css");
    expect(utilities).toContain('[role="button"][class~="transition-colors"]');
    expect(utilities).toContain('[role="tab"][class~="transition-colors"]');
    expect(utilities).toContain("transform var(--duration-press) ease-out");
  });
});
