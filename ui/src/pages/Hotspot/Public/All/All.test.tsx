// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { renderToStaticMarkup } from "react-dom/server";
import { MemoryRouter } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";
import All, { PoolResults } from "./index";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
import { pool } from "../fixtures";

describe("Hotspot PoolResults", () => {
  it("按日分组渲染条目与阅读组", () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <PoolResults data={pool()} />
      </MemoryRouter>
    );
    expect(html).toContain("OpenAI 发布 GPT-5.2");
    expect(html).toContain("/hotspot/items/item-1");
  });
});

describe("Hotspot All 类别筛选与刷新", () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;

  afterEach(async () => {
    if (root) {
      await act(async () => root?.unmount());
    }
    container?.remove();
    root = null;
    container = null;
    vi.unstubAllGlobals();
  });

  it("点「模型」按 category=ai-models 重新拉取，hotspot:refresh 带 refresh=1", async () => {
    const urls: string[] = [];
    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input);
        urls.push(url);
        const category = new URL(url, "http://localhost").searchParams.get("category");
        const data = pool();
        data.filters = {
          channel: "all",
          category,
          tag: null,
          q: null,
          tab: "time",
        };
        data.total = category === "ai-models" ? 12 : 45;
        data.pageCount = 1;
        return { ok: true, json: async () => data };
      })
    );

    container = document.createElement("div");
    document.body.appendChild(container);
    root = createRoot(container);
    await act(async () => {
      root?.render(
        <MemoryRouter initialEntries={["/hotspot/all"]}>
          <All />
        </MemoryRouter>
      );
    });
    await act(async () => undefined);
    expect(container.textContent).toContain("全部动态");

    const modelLink = [...container.querySelectorAll("a")].find(
      (a) => a.textContent === "模型"
    );
    expect(modelLink).toBeTruthy();
    await act(async () => {
      modelLink?.click();
    });
    await act(async () => undefined);
    expect(urls.at(-1)).toContain("category=ai-models");

    await act(async () => {
      window.dispatchEvent(new CustomEvent("hotspot:refresh"));
    });
    await act(async () => undefined);
    expect(urls.at(-1)).toContain("category=ai-models");
    expect(urls.at(-1)).toContain("refresh=1");
  }, 15000);
});
