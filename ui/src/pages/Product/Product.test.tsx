import { renderToStaticMarkup } from "react-dom/server";
import { MemoryRouter } from "react-router-dom";
import { afterEach, describe, expect, it } from "vitest";

import { useAuthStore } from "@/stores/auth";
import { buildProductEntry } from "./entry";
import Product from "./index";
import { nextDemoStage } from "./TaskDemo";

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

  it("演示阶段临界点往返有迟滞，不连续重挂预览", () => {
    // 0/1 临界在 progress=0.25：刚越过不切，明显越过才切；回落同理。
    expect(nextDemoStage(0.26, 0)).toBe(0);
    expect(nextDemoStage(0.32, 0)).toBe(1);
    expect(nextDemoStage(0.24, 1)).toBe(1);
    expect(nextDemoStage(0.18, 1)).toBe(0);
    expect(nextDemoStage(1, 0)).toBe(2);
    expect(nextDemoStage(0, 2)).toBe(0);
  });
});
