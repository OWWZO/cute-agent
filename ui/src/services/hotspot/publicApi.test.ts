import { afterEach, describe, expect, it, vi } from "vitest";
import { hotspotPublicApi } from "./publicApi";

function stubFetch() {
  const fetchMock = vi.fn(async () => ({
    ok: true,
    json: async () => ({}),
  }));
  vi.stubGlobal("fetch", fetchMock);
  return fetchMock;
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("hotspotPublicApi.pool", () => {
  it("分类切换把 channel 带进请求参数", async () => {
    const fetchMock = stubFetch();
    await hotspotPublicApi.pool({ channel: "news", page: 1 });
    const url = String((fetchMock.mock.calls[0] as unknown[])[0]);
    expect(url).toContain("/api/hotspot/site/pool?");
    expect(url).toContain("channel=news");
    expect(url).not.toContain("refresh=");
  });

  it("刷新时带 refresh=1 并绕开浏览器缓存", async () => {
    const fetchMock = stubFetch();
    await hotspotPublicApi.pool({ channel: "news", page: 1 }, undefined, {
      refresh: true,
    });
    const [url, init] = fetchMock.mock.calls[0] as unknown as [
      string,
      RequestInit,
    ];
    expect(url).toContain("channel=news");
    expect(url).toContain("refresh=1");
    expect(init.cache).toBe("no-store");
  });
});
