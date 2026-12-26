import { renderToStaticMarkup } from "react-dom/server";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import PublicLayout from "./PublicLayout";

function renderLayout() {
  return renderToStaticMarkup(
    <MemoryRouter initialEntries={["/hotspot"]}>
      <Routes>
        <Route path="/hotspot" element={<PublicLayout />}>
          <Route index element={<p>首页内容</p>} />
        </Route>
      </Routes>
    </MemoryRouter>
  );
}

describe("Hotspot public layout accessibility", () => {
  beforeEach(() => {
    vi.resetModules();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.resetModules();
  });

  it("提供跳转链接、语义地标与 AIHOT 式侧栏/底栏导航", () => {
    const html = renderLayout();
    expect(html).toContain('href="#hotspot-main"');
    expect(html).toContain('id="hotspot-main"');
    expect(html).toContain('aria-label="主导航"');
    expect(html).toContain("跳到主要内容");
    expect(html).toContain("精选");
    expect(html).toContain("全部动态");
    expect(html).toContain("热点榜");
    expect(html).toContain("收藏");
    expect(html).toContain("我的");
  });

  it("包含手机底部 TabBar 与 Apple 响应式断点样式", () => {
    const html = renderLayout();
    expect(html).toContain("hotspot-material");
    expect(html).toContain("hs-lg:hidden");
    expect(html).toContain("hs-wide:flex");
    expect(html).toContain("w-[224px]");
  });

  it("深浅色跟随全局主题，衬线字体只作用在热点作用域内", async () => {
    const data = new Map<string, string>([
      ["hotspot:theme", "dark"],
      ["hotspot:font", "serif"],
    ]);
    vi.stubGlobal("window", {
      localStorage: {
        getItem: (key: string) => data.get(key) ?? null,
        setItem: (key: string, value: string) => data.set(key, value),
        removeItem: (key: string) => data.delete(key),
      },
      location: { pathname: "/hotspot", search: "", hash: "" },
      matchMedia: () => ({ matches: false, addEventListener: () => undefined, removeEventListener: () => undefined }),
      addEventListener: () => undefined,
      removeEventListener: () => undefined,
      scrollTo: () => undefined,
      scrollY: 0,
    });
    vi.resetModules();
    const { default: ThemedLayout } = await import("./PublicLayout");
    const html = renderToStaticMarkup(
      <MemoryRouter initialEntries={["/hotspot"]}>
        <Routes>
          <Route path="/hotspot" element={<ThemedLayout />}>
            <Route index element={<p>内容</p>} />
          </Route>
        </Routes>
      </MemoryRouter>
    );
    expect(html).toContain("hotspot-scope");
    expect(html).toContain('data-hotspot-font="serif"');
    expect(html).not.toContain("data-hotspot-theme");
  });
});
