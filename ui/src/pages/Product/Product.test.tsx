import { renderToStaticMarkup } from "react-dom/server";
import { MemoryRouter } from "react-router-dom";
import { afterEach, describe, expect, it } from "vitest";

import { useAuthStore } from "@/stores/auth";
import { buildProductEntry } from "./entry";
import Product from "./index";

function renderProduct() {
  return renderToStaticMarkup(
    <MemoryRouter>
      <Product />
    </MemoryRouter>
  );
}

describe("Product landing page", () => {
  afterEach(() => {
    useAuthStore.setState({ status: "anonymous", accessToken: null, user: null });
  });

  it("展示首屏、产品演示、智能体协作、作品类型与真实案例入口", () => {
    const html = renderProduct();
    expect(html).toContain("让想法，成为结果。");
    expect(html).toContain("从一句话，到一份提案。");
    expect(html).toContain("多个智能体协作");
    expect(html).toContain("看看 Cute 能做什么。");
    expect(html).toContain('href="/featured-conversations"');
    expect(html).toContain("阅读访谈");
    expect(html).toContain("提炼需求");
    expect(html).toContain("生成提案");
    expect(html).toContain("图像创作");
    expect(html).toContain("数据分析");
    expect(html).toContain("深度研究");
    expect(html).toContain("办公创作");
  });

  it("未登录访客的入口进入登录页并返回工作台", () => {
    expect(renderProduct()).toContain('href="/login?returnUrl=%2F"');
  });

  it("已登录用户的入口直达工作台", () => {
    expect(buildProductEntry(true)).toBe("/");
    expect(buildProductEntry(false)).toBe("/login?returnUrl=%2F");
  });
});
