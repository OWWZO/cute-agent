import { readdirSync, readFileSync } from "node:fs";
import { resolve } from "node:path";
import { describe, expect, it } from "vitest";

/**
 * TaskReview 去孤岛锁（2026-12-23 ④批）：圆角走阶梯
 * （卡片 rounded-xl=18 / dialog 22 / 内层 rounded-lg=14 / chip 8），
 * 分隔用 hairline border 不用 ring 药丸墙，不再毛玻璃。
 */
const dirs = [
  resolve(import.meta.dirname),
  resolve(import.meta.dirname, "../../pages/TaskReview"),
];

const sources = dirs.flatMap((dir) =>
  readdirSync(dir)
    .filter((name) => name.endsWith(".tsx") && !name.endsWith(".test.tsx"))
    .map((name) => ({
      name,
      text: readFileSync(resolve(dir, name), "utf8"),
    }))
);

describe("TaskReview 皮肤收敛到 Apple token", () => {
  it("无 ring 药丸墙、无毛玻璃、无 26px 圆角串档", () => {
    for (const { name, text } of sources) {
      expect(text, name).not.toMatch(/\bring-/);
      expect(text, name).not.toContain("backdrop-blur");
      expect(text, name).not.toContain("rounded-3xl");
    }
  });

  it("卡片 18px、证据 dialog 22px、内层盒 14px", () => {
    const all = sources.map((s) => s.text).join("\n");
    expect(all).toContain("rounded-xl");
    expect(all).toContain("rounded-[22px]");
    expect(all).toContain("rounded-lg");
  });
});
