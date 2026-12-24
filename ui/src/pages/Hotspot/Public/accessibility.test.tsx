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

  it("提供跳转链接、语义地标、键盘可操作的菜单按钮和主题字体控件", () => {
    const html = renderLayout();
    expect(html).toContain('href="#hotspot-main"');
    expect(html).toContain('id="hotspot-main"');
    expect(html).toContain('aria-label="主导航"');
    expect(html).toContain('aria-label="移动端底部导航"');
    expect(html).toContain('aria-label="打开导航"');
    expect(html).toContain('aria-expanded="false"');
    expect(html).toContain('aria-controls="hotspot-mobile-menu"');
    expect(html).toContain('aria-label="切换深浅色主题"');
    expect(html).toContain('aria-label="切换阅读字体"');
    expect(html).toContain("跳到主要内容");
  });

  it("包含移动端底部导航与断点样式", () => {
    const html = renderLayout();
    expect(html).toContain("移动端底部导航");
    expect(html).toContain("fixed inset-x-0 bottom-0");
    expect(html).toContain("lg:hidden");
    expect(html).toContain("pb-16");
    expect(html).toContain("首页");
    expect(html).toContain("收藏");
  });

  it("深色主题和衬线字体只作用在热点作用域内", async () => {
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
    expect(html).toContain(" dark");
    expect(html).toContain('data-hotspot-theme="dark"');
    expect(html).toContain('data-hotspot-font="serif"');
  });
});
