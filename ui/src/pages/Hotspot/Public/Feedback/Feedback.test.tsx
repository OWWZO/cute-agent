import { renderToStaticMarkup } from "react-dom/server";
import { MemoryRouter } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";
import Feedback, {
  describeFeedbackFailure,
  validateFeedbackForm,
  validateScreenshot,
} from "./index";
import { hotspotPublicApi, PublicApiError } from "@/services/hotspot/publicApi";

afterEach(() => {
  vi.unstubAllGlobals();
});

function fakeFile(type: string, size: number, name = "shot.png"): File {
  return { type, size, name } as File;
}

describe("Feedback form validation", () => {
  it("校验反馈内容与邮箱", () => {
    expect(validateFeedbackForm({ content: " ", email: "", pageUrl: "" })).toBe("请写下反馈内容。");
    expect(
      validateFeedbackForm({ content: "a".repeat(5001), email: "", pageUrl: "" })
    ).toBe("反馈内容最多 5000 字。");
    expect(
      validateFeedbackForm({ content: "页面打不开", email: "not-an-email", pageUrl: "" })
    ).toBe("邮箱格式不正确。");
    expect(
      validateFeedbackForm({
        content: "页面打不开",
        email: "reader@example.com",
        pageUrl: "/hotspot/all",
      })
    ).toBeNull();
  });

  it("校验截图类型和大小", () => {
    expect(validateScreenshot(null)).toBeNull();
    expect(validateScreenshot(fakeFile("image/svg+xml", 100))).toContain("PNG、JPG、WebP 或 GIF");
    expect(validateScreenshot(fakeFile("image/png", 8 * 1024 * 1024 + 1))).toBe("截图最大 8MB。");
    expect(validateScreenshot(fakeFile("image/webp", 1024))).toBeNull();
  });
});

describe("Feedback submission and errors", () => {
  it("提交 multipart 并在成功时返回反馈编号", async () => {
    const fetcher = vi.fn(async () =>
      new Response(JSON.stringify({ id: 42 }), {
        status: 201,
        headers: { "Content-Type": "application/json" },
      })
    ) as unknown as typeof fetch;

    const result = await hotspotPublicApi.submitFeedback(
      { content: "页面很快", email: "reader@example.com", pageUrl: "/hotspot" },
      fetcher
    );
    expect(result).toEqual({ id: 42 });
    expect(fetcher).toHaveBeenCalledOnce();
    const [, init] = (fetcher as unknown as ReturnType<typeof vi.fn>).mock.calls[0];
    expect((init as RequestInit).method).toBe("POST");
    expect((init as RequestInit).body).toBeInstanceOf(FormData);
  });

  it("429 保留重试秒数，403 和网络错误给出可读提示", async () => {
    const limited = vi.fn(async () =>
      new Response(JSON.stringify({ code: "rate_limited", detail: "反馈提交过于频繁" }), {
        status: 429,
        headers: { "Content-Type": "application/problem+json", "Retry-After": "3600" },
      })
    ) as unknown as typeof fetch;
    let error: unknown;
    try {
      await hotspotPublicApi.submitFeedback({ content: "测试内容" }, limited);
    } catch (caught) {
      error = caught;
    }
    expect(error).toBeInstanceOf(PublicApiError);
    expect((error as PublicApiError).status).toBe(429);
    expect((error as PublicApiError).retryAfter).toBe(3600);
    expect(describeFeedbackFailure(error)).toContain("60 分钟后再试");

    const forbidden = vi.fn(async () =>
      new Response(JSON.stringify({ code: "forbidden", detail: "暂时无法提交反馈。" }), {
        status: 403,
        headers: { "Content-Type": "application/problem+json" },
      })
    ) as unknown as typeof fetch;
    await expect(
      hotspotPublicApi.submitFeedback({ content: "测试内容" }, forbidden)
    ).rejects.toMatchObject({ status: 403, code: "forbidden" });

    expect(describeFeedbackFailure(new TypeError("fetch failed"))).toContain("草稿已保存在本机");
  });

  it("页面渲染反馈表单和草稿说明", () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <Feedback />
      </MemoryRouter>
    );
    expect(html).toContain("反馈内容");
    expect(html).toContain("联系邮箱（可选）");
    expect(html).toContain("添加一张问题截图");
    expect(html).toContain("发送反馈");
    expect(html).toContain("草稿只保存在当前浏览器");
  });

  it("反馈草稿保存后刷新可恢复，提交成功后清除", async () => {
    const data = new Map<string, string>();
    vi.stubGlobal("window", {
      localStorage: {
        getItem: (key: string) => data.get(key) ?? null,
        setItem: (key: string, value: string) => data.set(key, value),
        removeItem: (key: string) => data.delete(key),
      },
    });
    vi.resetModules();
    const { useHotspotReadingStore } = await import("../readingStore");
    useHotspotReadingStore.getState().saveFeedbackDraft({
      content: "页面打开很慢",
      email: "reader@example.com",
      pageUrl: "/hotspot/all",
    });
    vi.resetModules();
    const reloaded = await import("../readingStore");
    const draft = reloaded.useHotspotReadingStore.getState().feedbackDraft;
    expect(draft).toMatchObject({
      content: "页面打开很慢",
      email: "reader@example.com",
      pageUrl: "/hotspot/all",
    });
    expect(validateFeedbackForm(draft!)).toBeNull();

    reloaded.useHotspotReadingStore.getState().clearFeedbackDraft();
    expect(data.has("hotspot:feedback-draft")).toBe(false);
  });
});
