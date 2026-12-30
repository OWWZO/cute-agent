import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { copyToClipboard, downloadFile } from "./utils";
import { toastSuccessOnce } from "@/lib/toastActions";

vi.mock("@/lib/toastActions", () => ({
  toastSuccessOnce: vi.fn(),
}));

/**
 * 这个项目的 vitest 跑在 node 环境（没有 jsdom），而 copyToClipboard 的
 * execCommand 兜底需要 document。这里手工造一个最小 document，
 * 比为了几个测试引入 jsdom 依赖更划算。
 */
type FakeTextarea = {
  value: string;
  focus: () => void;
  select: () => void;
  setAttribute: (name: string, value: string) => void;
  style: { cssText: string };
};

function installFakeDocument(execCommand: () => boolean) {
  const created: FakeTextarea[] = [];
  const removed: FakeTextarea[] = [];
  const fakeDocument = {
    createElement: () => {
      const el: FakeTextarea = {
        value: "",
        focus: () => undefined,
        select: () => undefined,
        setAttribute: () => undefined,
        style: { cssText: "" },
      };
      created.push(el);
      return el;
    },
    body: {
      appendChild: () => undefined,
      removeChild: (el: FakeTextarea) => {
        removed.push(el);
      },
    },
    execCommand,
  };
  (globalThis as { document?: unknown }).document = fakeDocument;
  return {
    created,
    removed,
  };
}

describe("copyToClipboard", () => {
  const originalClipboard = navigator.clipboard;

  const stubClipboard = (
    writeText: ((value: string) => Promise<void>) | undefined
  ) => {
    Object.defineProperty(navigator, "clipboard", {
      value: writeText ? { writeText } : undefined,
      configurable: true,
      writable: true,
    });
  };

  beforeEach(() => {
    stubClipboard(undefined);
  });

  afterEach(() => {
    vi.restoreAllMocks();
    Object.defineProperty(navigator, "clipboard", {
      value: originalClipboard,
      configurable: true,
      writable: true,
    });
    delete (globalThis as { document?: unknown }).document;
  });

  it("Clipboard API 可用时写入并返回 true", async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    stubClipboard(writeText);

    await expect(copyToClipboard("hello")).resolves.toBe(true);
    expect(writeText).toHaveBeenCalledWith("hello");
  });

  it("数字与 undefined 都转成字符串", async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    stubClipboard(writeText);

    await copyToClipboard(42);
    expect(writeText).toHaveBeenLastCalledWith("42");
    await copyToClipboard(undefined);
    expect(writeText).toHaveBeenLastCalledWith("");
  });

  it("writeText 被拒时返回 false，且不偷偷走 execCommand 兜底", async () => {
    // 这是 review 修复的核心语义：API 存在但写入失败时不兜底，
    // 否则调用方分不清「不可用」和「这次失败」，UI 反馈会失真。
    stubClipboard(vi.fn().mockRejectedValue(new Error("denied")));
    const execCommand = vi.fn().mockReturnValue(true);
    installFakeDocument(execCommand);

    await expect(copyToClipboard("x")).resolves.toBe(false);
    expect(execCommand).not.toHaveBeenCalled();
  });

  it("Clipboard API 整体缺失时退到 execCommand", async () => {
    const { created, removed } = installFakeDocument(() => true);

    await expect(copyToClipboard("x")).resolves.toBe(true);
    // textarea 用完必须移除，否则会在 body 里堆积
    expect(created).toHaveLength(1);
    expect(removed).toHaveLength(1);
    expect(created[0].value).toBe("x");
  });

  it("execCommand 返回 false 时如实返回 false", async () => {
    installFakeDocument(() => false);
    await expect(copyToClipboard("x")).resolves.toBe(false);
  });

  it("execCommand 抛错时返回 false，不把异常抛给调用方", async () => {
    const { removed } = installFakeDocument(() => {
      throw new Error("boom");
    });
    const warning = vi.spyOn(console, "warn").mockImplementation(() => {});
    await expect(copyToClipboard("x")).resolves.toBe(false);
    expect(removed).toHaveLength(1);
    expect(warning).toHaveBeenCalledOnce();
  });
});

describe("downloadFile", () => {
  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
    delete (globalThis as { document?: unknown }).document;
  });

  function installAnchor() {
    const anchor = {
      href: "",
      download: "",
      target: "",
      style: { display: "" },
      click: vi.fn(),
    };
    (globalThis as { document?: unknown }).document = {
      createElement: () => anchor,
      body: { appendChild: vi.fn(), removeChild: vi.fn() },
    };
    return anchor;
  }

  it("跨源地址走 fetch→blob 真下载，不开新标签页", async () => {
    // 签名直连地址与页面不同源时 <a download> 被浏览器忽略，
    // 再带 target=_blank 就变成新标签预览而不是下载。
    const anchor = installAnchor();
    const blob = new Blob(["hello"], { type: "text/markdown" });
    const fetchMock = vi.fn().mockResolvedValue({
      ok: true,
      blob: () => Promise.resolve(blob),
    });
    vi.stubGlobal("fetch", fetchMock);
    const createObjectURL = vi.fn(() => "blob:fake");
    const revokeObjectURL = vi.fn();
    vi.stubGlobal("URL", { ...URL, createObjectURL, revokeObjectURL });

    await downloadFile("https://files.example.com/report.md?sig=1", "report.md");

    expect(fetchMock).toHaveBeenCalledWith(
      "https://files.example.com/report.md?sig=1"
    );
    expect(createObjectURL).toHaveBeenCalledWith(blob);
    expect(anchor.href).toBe("blob:fake");
    expect(anchor.download).toBe("report.md");
    expect(anchor.target).toBe("");
    expect(anchor.click).toHaveBeenCalledOnce();
    expect(revokeObjectURL).toHaveBeenCalledWith("blob:fake");
    expect(toastSuccessOnce).toHaveBeenCalledWith(
      "download:report.md",
      "已开始下载 report.md"
    );
  });

  it("fetch 失败时退回同页 a[download]，仍不开新标签页", async () => {
    const anchor = installAnchor();
    vi.stubGlobal("fetch", vi.fn().mockRejectedValue(new Error("cors")));

    await downloadFile("https://files.example.com/report.md", "report.md");

    expect(anchor.href).toBe("https://files.example.com/report.md");
    expect(anchor.download).toBe("report.md");
    expect(anchor.target).toBe("");
    expect(anchor.click).toHaveBeenCalledOnce();
    expect(toastSuccessOnce).toHaveBeenCalledWith(
      "download:report.md",
      "已开始下载 report.md"
    );
  });

  it("地址为空时不下载也不弹提示", async () => {
    vi.mocked(toastSuccessOnce).mockClear();
    await downloadFile(undefined, "report.md");
    expect(toastSuccessOnce).not.toHaveBeenCalled();
  });
});
