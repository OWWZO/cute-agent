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
  it("展示总数、今日数量、搜索条件和分页", () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <PoolResults data={pool()} />
      </MemoryRouter>
    );
    expect(html).toContain("共 45 条");
    expect(html).toContain("今天 7 条");
    expect(html).toContain("搜索：OpenAI");
    expect(html).toContain("OpenAI 发布 GPT-5.2");
    expect(html).toContain("1 / 2");
    expect(html).toContain("上一页");
    expect(html).toContain("下一页");
  });

  it("结果头标出当前分类，让筛选是否生效一眼可见", () => {
    const data = pool();
    data.filters = { ...data.filters, channel: "news", q: null };
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <PoolResults data={data} />
      </MemoryRouter>
    );
    expect(html).toContain("新闻");
  });
});

describe("Hotspot All 分类切换与刷新", () => {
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

  it("点「新闻」按 channel=news 重新拉取且条数随之变化，点刷新带 refresh=1", async () => {
    const urls: string[] = [];
    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input);
        urls.push(url);
        const channel = new URL(url, "http://localhost").searchParams.get(
          "channel"
        );
        const data = pool();
        data.filters = {
          channel: (channel ?? "all") as typeof data.filters.channel,
          category: null,
          tag: null,
          q: null,
          tab: "time",
        };
        data.total = channel === "news" ? 12 : 45;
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
    expect(container.textContent).toContain("共 45 条");

    const newsButton = [...container.querySelectorAll("button")].find(
      (button) => button.textContent === "新闻"
    );
    expect(newsButton).toBeTruthy();
    await act(async () => {
      newsButton?.click();
    });
    await act(async () => undefined);
    expect(urls.at(-1)).toContain("channel=news");
    expect(container.textContent).toContain("共 12 条");
    expect(newsButton?.getAttribute("aria-pressed")).toBe("true");

    const refreshButton = [...container.querySelectorAll("button")].find(
      (button) => button.textContent?.includes("刷新")
    );
    expect(refreshButton).toBeTruthy();
    await act(async () => {
      refreshButton?.click();
    });
    await act(async () => undefined);
    expect(urls.at(-1)).toContain("channel=news");
    expect(urls.at(-1)).toContain("refresh=1");
  });
});
