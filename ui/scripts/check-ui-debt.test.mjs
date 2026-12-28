import { describe, expect, it } from "vitest";

import {
  BASELINES,
  ROUNDED_3XL_EXEMPT_PREFIXES,
  countHalfSpacingDelta,
  countMetricsInText,
  findDeadKeyframes,
} from "./check-ui-debt.mjs";

describe("check-ui-debt 计数口径", () => {
  it("数 ring/transition-all/毛玻璃/26圆角/半档间距", () => {
    const counts = countMetricsInText(
      [
        'className="ring-1 ring-chat-border transition-all backdrop-blur-xl"',
        'className="rounded-3xl p-3.5 gap-1.5 mt-2.5"',
      ].join("\n")
    );
    expect(counts.ringAll).toBe(2);
    expect(counts.transitionAll).toBe(1);
    expect(counts.backdropBlur).toBe(1);
    expect(counts.rounded3xl).toBe(1);
    expect(counts.halfSpacing).toBe(3);
  });

  it("任意值圆角只数阶梯外的值，注释不计数", () => {
    const counts = countMetricsInText(
      [
        'className="rounded-[20px] rounded-t-[18px] rounded-[22px] rounded-[10px] rounded-[3px]"',
        "// ring-1 backdrop-blur-xl 注释里引用不算存量",
        "/* rounded-3xl transition-all */",
      ].join("\n")
    );
    // 新阶梯 {4,8,12,16,20,24,28}：20 在阶梯内，18/22/10/3 在外，
    // rounded-t-[18px] 单边变体也计数（此前漏数藏住了 card 头图 18）
    expect(counts.arbitraryRoundedOffLadder).toBe(4);
    expect(counts.ringAll).toBe(0);
    expect(counts.backdropBlur).toBe(0);
    expect(counts.rounded3xl).toBe(0);
    expect(counts.transitionAll).toBe(0);
  });

  it("死 keyframes：只有定义无引用才算", () => {
    const css = [
      "@keyframes used { from { opacity: 0; } }",
      "@keyframes dead { from { opacity: 0; } }",
      ".a { animation: used 1s; }",
    ].join("\n");
    expect(findDeadKeyframes([css], [css])).toEqual(["dead"]);
  });

  it("绝对基线六项齐全，halfSpacing 不再查绝对存量", () => {
    expect(Object.keys(BASELINES).sort()).toEqual(
      [
        "arbitraryRoundedOffLadder",
        "backdropBlur",
        "deadKeyframes",
        "ringAll",
        "rounded3xl",
        "transitionAll",
      ].sort()
    );
    expect(BASELINES.transitionAll).toBe(0);
    // 2026-12-24 清回旧基线后冻结：只许改小，禁止重置调大
    expect(BASELINES.ringAll).toBeLessThanOrEqual(62);
    expect(BASELINES.backdropBlur).toBeLessThanOrEqual(12);
    expect(BASELINES.rounded3xl).toBeLessThanOrEqual(2);
    expect(BASELINES.arbitraryRoundedOffLadder).toBe(0);
  });

  it("Hotspot 阅读站不再豁免大圆角债务", () => {
    expect(ROUNDED_3XL_EXEMPT_PREFIXES).toEqual([]);
  });

  it("半档间距只查增量：净增才算回潮，搬移等量不误报", () => {
    const diff = [
      "+++ b/ui/src/a.tsx",
      "--- a/ui/src/a.tsx",
      '+className="p-1.5 gap-2.5"',
      '-className="mt-0.5"',
      " context p-3.5 不计数",
    ].join("\n");
    expect(countHalfSpacingDelta(diff)).toEqual({
      added: 2,
      removed: 1,
      net: 1,
    });
    const move = ['+className="p-1.5"', '-className="p-1.5"'].join("\n");
    expect(countHalfSpacingDelta(move).net).toBe(0);
  });
});
