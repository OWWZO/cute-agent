import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import { Input, inputPrimitiveClassName } from "./input";
import { SearchField } from "./search-field";
import { Textarea } from "./textarea";

describe("表单输入原语几何", () => {
  it("唯一几何为 h-10 / rounded-md / px-3.5", () => {
    expect(inputPrimitiveClassName).toBe("h-10 rounded-md px-3.5");
    const html = renderToStaticMarkup(<Input placeholder="名称" />);
    expect(html).toContain("h-10");
    expect(html).toContain("rounded-md");
    expect(html).toContain("px-3.5");
  });

  it("SearchField 同高同圆角，文字起点为图标让位", () => {
    const html = renderToStaticMarkup(
      <SearchField value="" onValueChange={() => {}} placeholder="搜索" />
    );
    expect(html).toContain("h-10");
    expect(html).toContain("rounded-md");
    expect(html).toContain("pl-[2.375rem]");
    expect(html).not.toContain("px-3.5");
    expect(html).not.toContain("h-9");
    expect(html).not.toContain("rounded-lg");
  });

  it("Textarea 同圆角同左内距", () => {
    const html = renderToStaticMarkup(<Textarea placeholder="描述" />);
    expect(html).toContain("rounded-md");
    expect(html).toContain("px-3.5");
    expect(html).not.toContain("rounded-lg");
  });
});
