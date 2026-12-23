import { describe, expect, it } from "vitest";

import {
  BASELINES,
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
        'className="rounded-[18px] rounded-[22px] rounded-[10px] rounded-[3px]"',
        "// ring-1 backdrop-blur-xl 注释里引用不算存量",
        "/* rounded-3xl transition-all */",
      ].join("\n")
    );
    expect(counts.arbitraryRoundedOffLadder).toBe(2);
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

  it("基线七项齐全且 transitionAll 已清零冻结", () => {
    expect(Object.keys(BASELINES).sort()).toEqual(
      [
        "arbitraryRoundedOffLadder",
        "backdropBlur",
        "deadKeyframes",
        "halfSpacing",
        "ringAll",
        "rounded3xl",
        "transitionAll",
      ].sort()
    );
    expect(BASELINES.transitionAll).toBe(0);
  });
});
