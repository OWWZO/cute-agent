import { afterEach, describe, expect, it, vi } from "vitest";

import {
  normalizeToolBaseUrl,
  parseResponseBody,
  postToolJson,
  resolveResponseMessage,
  toRecord,
} from "./toolHttp";

const originalFetch = globalThis.fetch;

afterEach(() => {
  vi.restoreAllMocks();
  globalThis.fetch = originalFetch;
});

describe("toolHttp", () => {
  it("toRecord 只接受对象，其余归一为空对象", () => {
    expect(toRecord({ a: 1 })).toEqual({ a: 1 });
    expect(toRecord(null)).toEqual({});
    expect(toRecord("text")).toEqual({});
  });

  it("resolveResponseMessage 依次读取 message / detail / msg / info", () => {
    expect(resolveResponseMessage("  原始错误  ", "兜底")).toBe("  原始错误  ");
    expect(resolveResponseMessage({ message: "m" }, "兜底")).toBe("m");
    expect(resolveResponseMessage({ detail: "d" }, "兜底")).toBe("d");
    expect(resolveResponseMessage({ msg: "g" }, "兜底")).toBe("g");
    expect(resolveResponseMessage({ info: "i" }, "兜底")).toBe("i");
    expect(resolveResponseMessage({}, "兜底")).toBe("兜底");
  });

  it("parseResponseBody 区分 JSON、纯文本与空 body", async () => {
    await expect(parseResponseBody(new Response('{"code":200}'))).resolves.toEqual({
      code: 200,
    });
    await expect(parseResponseBody(new Response("plain error"))).resolves.toBe(
      "plain error"
    );
    await expect(parseResponseBody(new Response(""))).resolves.toBe("");
  });

  it("normalizeToolBaseUrl 去掉末尾斜杠", () => {
    expect(normalizeToolBaseUrl("https://example.com/api/")).toBe(
      "https://example.com/api"
    );
  });

  it("postToolJson 统一 POST JSON 并返回原始响应", async () => {
    const fetchMock = vi.fn(
      async (_input: RequestInfo | URL, _init?: RequestInit) =>
        new Response('{"code":200,"data":{"ok":true}}')
    );
    globalThis.fetch = fetchMock as unknown as typeof fetch;

    const result = await postToolJson("https://example.com/api", "/v1/demo", {
      a: 1,
    });

    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toBe("https://example.com/api/v1/demo");
    expect(init).toMatchObject({
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Accept: "application/json",
      },
      body: JSON.stringify({ a: 1 }),
    });
    expect(result.response.ok).toBe(true);
    expect(result.raw).toEqual({ code: 200, data: { ok: true } });
  });
});
