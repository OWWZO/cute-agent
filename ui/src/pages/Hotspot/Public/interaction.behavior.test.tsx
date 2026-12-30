// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter, Route, Routes, useNavigate } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import Home from "./Home";
import PublicLayout from "./PublicLayout";
import { timeline } from "./fixtures";
import { PullToRefresh } from "./shell/shell";
import { HotspotShellProvider } from "./shell/context";
import { SearchOverlay, openSearch } from "./shell/SearchOverlay";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let root: Root | null = null;
let container: HTMLDivElement | null = null;

async function render(node: React.ReactNode) {
  container = document.createElement("div");
  document.body.appendChild(container);
  root = createRoot(container);
  await act(async () => root?.render(node));
  await act(async () => undefined);
  return container;
}

const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));

beforeEach(() => {
  vi.stubGlobal(
    "matchMedia",
    vi.fn((query: string) => ({
      matches: false,
      media: query,
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
    }))
  );
});

afterEach(async () => {
  if (root) await act(async () => root?.unmount());
  container?.remove();
  root = null;
  container = null;
  document.body.innerHTML = "";
  document.body.style.overflow = "";
  vi.unstubAllGlobals();
});

function titled(title: string) {
  const data = timeline();
  data.cards[0].item = { ...data.cards[0].item, title };
  data.hot = [];
  return data;
}

describe("精选刷新保留旧卡与竞态", () => {
  it("同条件刷新失败仍显示旧卡；慢的旧刷新不能覆盖新结果", async () => {
    let mode: "ok" | "fail" | "defer" = "ok";
    let resolveDeferred: ((v: unknown) => void) | null = null;
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => {
        if (mode === "fail") throw new Error("boom");
        if (mode === "defer") {
          return {
            ok: true,
            json: () =>
              new Promise((resolve) => {
                resolveDeferred = resolve;
              }),
          };
        }
        return { ok: true, json: async () => titled("第一版标题") };
      })
    );
    const el = await render(
      <MemoryRouter initialEntries={["/hotspot"]}>
        <Home />
      </MemoryRouter>
    );
    expect(el.textContent).toContain("第一版标题");

    mode = "fail";
    await act(async () => {
      window.dispatchEvent(new CustomEvent("hotspot:refresh"));
    });
    await act(async () => undefined);
    expect(el.textContent).toContain("第一版标题");
    expect(el.textContent).toContain("刷新失败");

    // 旧刷新慢、新刷新快：旧结果后到不得覆盖。
    mode = "defer";
    await act(async () => {
      window.dispatchEvent(new CustomEvent("hotspot:refresh"));
    });
    mode = "ok";
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => ({ ok: true, json: async () => titled("新版标题") }))
    );
    await act(async () => {
      window.dispatchEvent(new CustomEvent("hotspot:refresh"));
    });
    await act(async () => undefined);
    expect(el.textContent).toContain("新版标题");
    await act(async () => {
      resolveDeferred?.(titled("过期标题"));
    });
    await act(async () => undefined);
    expect(el.textContent).toContain("新版标题");
    expect(el.textContent).not.toContain("过期标题");
  }, 15000);

  it("日期折叠可反向：收起后 aria-expanded=false，再点展开内容回来", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => ({ ok: true, json: async () => titled("折叠标题") }))
    );
    const el = await render(
      <MemoryRouter initialEntries={["/hotspot"]}>
        <Home />
      </MemoryRouter>
    );
    const header = el.querySelector<HTMLButtonElement>('button[aria-expanded="true"]');
    expect(header).toBeTruthy();
    await act(async () => header?.click());
    expect(el.querySelector('button[aria-expanded="false"]')).toBeTruthy();
    const collapsed = el.querySelector<HTMLButtonElement>('button[aria-expanded="false"]');
    await act(async () => collapsed?.click());
    await act(async () => sleep(30));
    expect(el.querySelector('button[aria-expanded="true"]')).toBeTruthy();
    expect(el.textContent).toContain("折叠标题");
  }, 15000);
});

describe("SearchOverlay 焦点触发点", () => {
  it("Esc 关闭后焦点回到真实触发按钮", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => ({ ok: true, json: async () => ({ topics: [], hot: [] }) }))
    );
    const el = await render(
      <MemoryRouter initialEntries={["/hotspot"]}>
        <button
          type="button"
          data-hotspot-search-trigger=""
          onClick={(e) => openSearch("", e.currentTarget)}
        >
          打开搜索
        </button>
        <SearchOverlay />
      </MemoryRouter>
    );
    const trigger = el.querySelector<HTMLButtonElement>("button")!;
    trigger.focus();
    await act(async () => trigger.click());
    await act(async () => sleep(30));
    const input = document.querySelector<HTMLInputElement>('input[type="search"]');
    expect(input).toBeTruthy();
    expect(document.activeElement).toBe(input);
    await act(async () => {
      window.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape" }));
    });
    await act(async () => sleep(30));
    expect(document.activeElement).toBe(trigger);
  }, 15000);
});

function fireTouch(type: string, x: number, y: number) {
  const event = new Event(type) as Event & { touches: unknown };
  event.touches = [{ clientX: x, clientY: y }];
  window.dispatchEvent(event);
}

describe("下拉刷新", () => {
  it("touchcancel 不刷新；越线松手只刷新一次", async () => {
    const onRefresh = vi.fn();
    window.addEventListener("hotspot:refresh", onRefresh);
    await render(
      <MemoryRouter initialEntries={["/hotspot"]}>
        <HotspotShellProvider>
          <PullToRefresh />
        </HotspotShellProvider>
      </MemoryRouter>
    );
    await act(async () => {
      fireTouch("touchstart", 100, 100);
      fireTouch("touchmove", 100, 320);
    });
    await act(async () => sleep(30));
    expect(document.querySelector("[data-hotspot-pull-indicator]")).toBeTruthy();
    await act(async () => fireTouch("touchcancel", 100, 320));
    await act(async () => sleep(30));
    expect(onRefresh).not.toHaveBeenCalled();
    expect(document.querySelector("[data-hotspot-pull-indicator]")).toBeFalsy();

    await act(async () => {
      fireTouch("touchstart", 100, 100);
      fireTouch("touchmove", 100, 320);
      fireTouch("touchend", 100, 320);
      fireTouch("touchend", 100, 320);
    });
    expect(onRefresh).toHaveBeenCalledTimes(1);
    window.removeEventListener("hotspot:refresh", onRefresh);
  }, 15000);
});

describe("返回恢复位置", () => {
  it("主动进入回顶，历史返回恢复原滚动位置", async () => {
    const scrollTo = vi.fn();
    vi.stubGlobal("scrollTo", scrollTo);
    Object.defineProperty(window, "scrollTo", { value: scrollTo, configurable: true });
    let scrollY = 0;
    Object.defineProperty(window, "scrollY", { get: () => scrollY, configurable: true });

    function ListPage() {
      const navigate = useNavigate();
      return (
        <button type="button" onClick={() => navigate("/hotspot/items/item-1")}>
          打开文章
        </button>
      );
    }
    function DetailPage() {
      const navigate = useNavigate();
      return (
        <button type="button" onClick={() => navigate(-1)}>
          返回列表
        </button>
      );
    }
    const el = await render(
      <MemoryRouter initialEntries={["/hotspot"]}>
        <Routes>
          <Route path="/hotspot" element={<PublicLayout />}>
            <Route index element={<ListPage />} />
            <Route path="items/:id" element={<DetailPage />} />
          </Route>
        </Routes>
      </MemoryRouter>
    );
    scrollY = 800;
    await act(async () => window.dispatchEvent(new Event("scroll")));
    await act(async () => sleep(30));
    const openBtn = [...el.querySelectorAll("button")].find((b) => b.textContent === "打开文章")!;
    await act(async () => openBtn.click());
    expect(scrollTo).toHaveBeenCalledWith({ top: 0 });
    scrollY = 0;
    scrollTo.mockClear();
    const backBtn = [...el.querySelectorAll("button")].find((b) => b.textContent === "返回列表")!;
    await act(async () => backBtn.click());
    await act(async () => sleep(50));
    expect(scrollTo).toHaveBeenCalledWith({ top: 800 });
  }, 15000);
});
