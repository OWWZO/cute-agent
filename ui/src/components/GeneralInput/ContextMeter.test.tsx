import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import ContextMeter, { hasSignificantShareChange } from "./ContextMeter";
import { TooltipProvider } from "@/components/ui/tooltip";

describe("ContextMeter 角标（问题 4）", () => {
  it("角标百分比 tabular-nums 瞬换，不逐字翻滚", () => {
    const html = renderToStaticMarkup(
      <TooltipProvider>
        <ContextMeter usage={{ max: 200_000, used: 4_200 }} />
      </TooltipProvider>
    );
    expect(html).toContain("2.1%");
    expect(html).toContain("tabular-nums");
    // 翻滚结构只属于点开后的大面板，角标里不出现。
    expect(html).not.toContain("ctx-roll");
    expect(html).not.toContain("ctx-wheel");
    expect(html).not.toContain("blur");
  });

  it("分段 morph 只认显著占比变化", () => {
    // 小步 token 增长（0.5 个百分点）不算显著，不重播形变。
    expect(hasSignificantShareChange([0.1, 0.05], [0.105, 0.05])).toBe(false);
    // 任一段变化达到 3 个百分点算显著。
    expect(hasSignificantShareChange([0.1, 0.05], [0.13, 0.05])).toBe(true);
    expect(hasSignificantShareChange([], [0.04])).toBe(true);
    expect(hasSignificantShareChange([0.2], [0.2])).toBe(false);
  });
});
