import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { Switch } from "./switch";

/**
 * 几何以边框盒为准：轨道含 1px 边框，内宽 = 轨道宽 - 2。
 * default 42×24 / 圆点 22 → 行程 40-22=18；按压拉长到 28 →
 * 选中端右缘固定时行程 40-28=12。sm 24×14 / 圆点 12 → 行程
 * 22-12=10；按压拉长到 16 → 行程 22-16=6。
 * 坐标只走独立 translate 属性一处：motion-utilities.css 按压时
 * 只改 width 拉长，不再写 transform 与 translate 相加。
 */
describe("Switch 几何单坐标", () => {
  it("default：行程 18px，按压选中行程回收到 12px", () => {
    const html = renderToStaticMarkup(<Switch checked aria-label="开关" />);
    expect(html).toContain(
      "group-data-[size=default]/switch:data-[state=checked]:translate-x-[18px]"
    );
    expect(html).toContain(
      "group-data-[size=default]/switch:group-active/switch:data-[state=checked]:translate-x-[12px]"
    );
    expect(html).toContain("data-[state=unchecked]:translate-x-0");
    expect(html).not.toContain("[transform:none]!");
    expect(html).toContain("transition-[translate,width]");
    expect(html).not.toContain("translate-x-[calc(100%-2px)]");
    expect(html).not.toContain("transition-[transform,width]");
  });

  it("sm：行程 10px，按压选中行程回收到 6px", () => {
    const html = renderToStaticMarkup(
      <Switch checked size="sm" aria-label="开关" />
    );
    expect(html).toContain(
      "group-data-[size=sm]/switch:data-[state=checked]:translate-x-[10px]"
    );
    expect(html).toContain(
      "group-data-[size=sm]/switch:group-active/switch:data-[state=checked]:translate-x-[6px]"
    );
  });

  it("reduced 按压不拉长，行程保持未按压值", () => {
    const html = renderToStaticMarkup(<Switch checked aria-label="开关" />);
    expect(html).toContain(
      "motion-reduce:group-data-[size=default]/switch:group-active/switch:data-[state=checked]:translate-x-[18px]"
    );
    expect(html).toContain(
      "motion-reduce:group-data-[size=sm]/switch:group-active/switch:data-[state=checked]:translate-x-[10px]"
    );
    expect(html).toContain("motion-reduce:transition-none");
  });
});
