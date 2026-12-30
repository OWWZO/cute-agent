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

  it("根按压不叠独立 scale，对勾 transition 覆盖真实 scale 属性", () => {
    const html = renderToStaticMarkup(<Checkbox checked aria-label="同意" />);
    // 根是原生 button，全局 transform scale(0.97) 已是唯一按压反馈；
    // 再写 active:scale-95 会相乘且 transition 的 transform 覆盖不到。
    expect(html).not.toContain("active:scale-");
    // 对勾用 scale-*（独立 scale 属性），过渡必须列 scale 而非 transform。
    expect(html).toContain("transition-[opacity,scale]");
    expect(html).toContain("data-[state=unchecked]:scale-50");
    expect(html).toContain("data-[state=checked]:scale-100");
  });
});
