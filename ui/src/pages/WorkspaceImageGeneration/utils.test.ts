import { describe, expect, it, vi } from "vitest";

import {
  findImageInText,
  hasCanvasDrawing,
  imageHistorySectionState,
  mergeResultImagesByRecency,
  parseImageCreatedAt,
  ratioForSize,
} from "./utils";

describe("hasCanvasDrawing", () => {
  it("零尺寸画布返回 false，不读取像素", () => {
    const getContext = vi.fn();
    const canvas = {
      width: 0,
      height: 10,
      getContext,
    } as unknown as HTMLCanvasElement;

    expect(hasCanvasDrawing(canvas)).toBe(false);
    expect(getContext).not.toHaveBeenCalled();
  });

  it("普通画布扫描 alpha 并识别绘制内容", () => {
    const data = new Uint8ClampedArray(3 * 2 * 4);
    data[3] = 255;
    const getImageData = vi.fn(() => ({ data }));
    const canvas = {
      width: 3,
      height: 2,
      getContext: () => ({ getImageData }),
    } as unknown as HTMLCanvasElement;

    expect(hasCanvasDrawing(canvas)).toBe(true);
    expect(getImageData).toHaveBeenCalledWith(0, 0, 3, 2);
  });

  it("大画布按行和列步长采样", () => {
    const getImageData = vi.fn((_x: number, y: number, width: number) => {
      const data = new Uint8ClampedArray(width * 4);
      if (y === 4) data[4 * 4 + 3] = 255;
      return { data };
    });
    const canvas = {
      width: 1001,
      height: 1000,
      getContext: () => ({ getImageData }),
    } as unknown as HTMLCanvasElement;

    expect(hasCanvasDrawing(canvas)).toBe(true);
    expect(getImageData).toHaveBeenCalledTimes(2);
    expect(getImageData).toHaveBeenNthCalledWith(2, 0, 4, 1001, 1);
  });

  it("tainted canvas 读取失败时安全返回 false", () => {
    const getImageData = vi.fn(() => {
      throw new DOMException("tainted", "SecurityError");
    });
    const canvas = {
      width: 2,
      height: 2,
      getContext: () => ({ getImageData }),
    } as unknown as HTMLCanvasElement;
    const warning = vi.spyOn(console, "warn").mockImplementation(() => {});

    expect(hasCanvasDrawing(canvas)).toBe(false);
    expect(warning).toHaveBeenCalledOnce();
    warning.mockRestore();
  });
});

describe("findImageInText", () => {
  it("不再把任意长 base64 字母串误判为图片", () => {
    expect(findImageInText("A".repeat(300))).toBeNull();
  });

  it("识别图片 magic prefix 后只截取连续 base64 字符", () => {
    const base64 = `iVBOR${"A".repeat(300)}`;

    expect(findImageInText(`${base64}","summary":"not-image-data`)).toMatchObject({
      dataUrl: `data:image/png;base64,${base64}`,
    });
  });

  it("Data URL 在首个非 base64 字符处停止，不吞掉后续 JSON 字段", () => {
    const base64 = `R0lGOD${"B".repeat(300)}`;
    const result = findImageInText(
      `data:image/gif;base64,${base64}","next":"secret`
    );

    expect(result).toEqual({ dataUrl: `data:image/gif;base64,${base64}` });
  });
});

describe("parseImageCreatedAt", () => {
  it("毫秒数原样，秒级数字与纯数字字符串补成毫秒", () => {
    expect(parseImageCreatedAt(1_766_000_000_000)).toBe(1_766_000_000_000);
    expect(parseImageCreatedAt(1_766_000_000)).toBe(1_766_000_000_000);
    expect(parseImageCreatedAt("1766000000")).toBe(1_766_000_000_000);
  });

  it("解析后端 LocalDateTime 字符串（空格分隔也认）", () => {
    expect(parseImageCreatedAt("2026-12-22T10:00:00Z")).toBe(
      Date.UTC(2026, 11, 22, 10, 0, 0)
    );
    expect(parseImageCreatedAt("2026-12-22 10:00:00")).toBe(
      new Date(2026, 11, 22, 10, 0, 0).getTime()
    );
  });

  it("缺失或非法时间返回 null", () => {
    expect(parseImageCreatedAt(null)).toBeNull();
    expect(parseImageCreatedAt(undefined)).toBeNull();
    expect(parseImageCreatedAt("")).toBeNull();
    expect(parseImageCreatedAt("not-a-date")).toBeNull();
    expect(parseImageCreatedAt(Number.NaN)).toBeNull();
  });
});

describe("mergeResultImagesByRecency", () => {
  it("会话旧→新与历史合并后整体按 createdAt 降序，新图在最前", () => {
    const session = [
      { url: "a.png", createdAt: Date.UTC(2026, 11, 22, 9) },
      { url: "b.png", createdAt: Date.UTC(2026, 11, 22, 11) },
    ];
    const history = [
      { url: "c.png", createdAt: "2026-12-22T10:00:00Z" },
      { url: "d.png", createdAt: "2026-12-22T08:00:00Z" },
    ];

    expect(
      mergeResultImagesByRecency(session, history).map((item) => item.url)
    ).toEqual(["b.png", "c.png", "a.png", "d.png"]);
    // 纯函数：入参顺序不动。
    expect(session.map((item) => item.url)).toEqual(["a.png", "b.png"]);
    expect(history.map((item) => item.url)).toEqual(["c.png", "d.png"]);
  });

  it("同 url 去重保留时间最新的一份，并按该时间排序", () => {
    const session = [
      { url: "same.png", label: "会话版", createdAt: Date.UTC(2026, 11, 22, 9) },
      { url: "mid.png", label: "中间", createdAt: Date.UTC(2026, 11, 22, 10) },
    ];
    const history = [
      { url: "same.png", label: "历史版", createdAt: "2026-12-22T11:00:00Z" },
    ];

    const merged = mergeResultImagesByRecency(session, history);

    expect(merged.map((item) => item.url)).toEqual(["same.png", "mid.png"]);
    expect(merged[0].label).toBe("历史版");
  });

  it("同 url 时间相同保留先传入的（会话优先）", () => {
    const merged = mergeResultImagesByRecency(
      [{ url: "same.png", label: "会话版", createdAt: 1_766_000_000_000 }],
      [{ url: "same.png", label: "历史版", createdAt: "1766000000000" }]
    );

    expect(merged).toHaveLength(1);
    expect(merged[0].label).toBe("会话版");
  });

  it("同时间保持传入顺序，时间缺失或非法的沉底且保持顺序", () => {
    const merged = mergeResultImagesByRecency(
      [
        { url: "batch-1.png", createdAt: "2026-12-22T10:00:00Z" },
        { url: "batch-2.png", createdAt: "2026-12-22T10:00:00Z" },
        { url: "no-time.png", createdAt: null },
      ],
      [{ url: "bad-time.png", createdAt: "not-a-date" }]
    );

    expect(merged.map((item) => item.url)).toEqual([
      "batch-1.png",
      "batch-2.png",
      "no-time.png",
      "bad-time.png",
    ]);
  });
});

describe("ratioForSize", () => {
  it("比例映射的 size 能反查，未知 size 不冒充比例", () => {
    expect(ratioForSize("1024x1024")).toBe("1:1");
    expect(ratioForSize("768x1024")).toBe("3:4");
    expect(ratioForSize("1536x864")).toBe("16:9");
    expect(ratioForSize("512x512")).toBeNull();
  });
});

describe("imageHistorySectionState", () => {
  it("无图时按加载/错误/空态区分，不整块消失", () => {
    expect(imageHistorySectionState({ imageCount: 0, isGenerating: false, historyLoading: true, historyError: "" })).toBe("loading");
    expect(imageHistorySectionState({ imageCount: 0, isGenerating: false, historyLoading: false, historyError: "网络异常" })).toBe("error");
    expect(imageHistorySectionState({ imageCount: 0, isGenerating: false, historyLoading: false, historyError: "" })).toBe("empty");
  });
  it("有图或生成中优先列表，历史刷新错误不吞掉已有图片", () => {
    expect(imageHistorySectionState({ imageCount: 2, isGenerating: false, historyLoading: false, historyError: "刷新失败" })).toBe("list");
    expect(imageHistorySectionState({ imageCount: 0, isGenerating: true, historyLoading: true, historyError: "" })).toBe("list");
  });
});

describe("section9 motion contracts", () => {
  it("生图历史请求有守卫且追加去重，等待卡只保留一处循环", async () => {
    const { readFileSync } = await import("node:fs");
    const { fileURLToPath } = await import("node:url");
    const read = (name: string) => readFileSync(fileURLToPath(new URL(name, import.meta.url)), "utf8");
    expect(read("./useImageGenerationHistory.ts")).toContain("historyRequestSeqRef");
    expect(read("./useImageGenerationHistory.ts")).toContain("seenRequestIds");
    expect(read("./index.tsx")).not.toContain('Sparkles className="h-5 w-5 animate-pulse');
  });
});
