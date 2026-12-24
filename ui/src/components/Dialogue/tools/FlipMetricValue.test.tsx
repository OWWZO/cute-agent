import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import { FlipMetricValue, flipSlotKey } from "./FlipMetricValue";

describe("FlipMetricValue 右对齐槽位（动效批6）", () => {
  it("槽位键按距右端位置算，位数增长时个位槽不变", () => {
    expect(flipSlotKey(0, 1)).toBe(-1);
    expect(flipSlotKey(1, 2)).toBe(-1);
    expect(flipSlotKey(0, 2)).toBe(-2);
    expect(flipSlotKey(2, 3)).toBe(-1);
  });

  it("容器右对齐，数值以 aria-label 暴露", () => {
    const html = renderToStaticMarkup(<FlipMetricValue value="42" />);
    expect(html).toContain("justify-end");
    expect(html).toContain('aria-label="42"');
  });
});
