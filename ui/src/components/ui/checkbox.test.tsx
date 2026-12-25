import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { Checkbox } from "./checkbox";

describe("Checkbox", () => {
  it("选中态样式挂在 Radix 实际输出的 data-state 上", () => {
    const html = renderToStaticMarkup(<Checkbox checked aria-label="同意" />);
    // Radix Root 输出 data-state="checked" / aria-checked，不输出 data-checked 属性；
    // 样式若写 data-checked: 变体将永远不生效（与 switch 同类问题）。
    expect(html).toContain('data-state="checked"');
    expect(html).toContain('aria-checked="true"');
    expect(html).toContain("data-[state=checked]:bg-primary");
    expect(html).toContain("data-[state=checked]:text-primary-foreground");
    expect(html).not.toContain("data-checked:");
  });

  it("未选中时 data-state 为 unchecked", () => {
    const html = renderToStaticMarkup(<Checkbox aria-label="同意" />);
    expect(html).toContain('data-state="unchecked"');
    expect(html).toContain('aria-checked="false"');
  });
});
