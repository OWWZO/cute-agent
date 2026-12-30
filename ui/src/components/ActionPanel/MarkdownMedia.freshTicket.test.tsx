// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const resolveFresh = vi.hoisted(() => vi.fn());
vi.mock("@/services/agentWorkspace", () => ({
  resolveFreshPreviewUrl: (...args: unknown[]) => resolveFresh(...args),
}));
vi.mock("@/components/ui/tooltip", () => ({
  SimpleTooltip: ({ children }: { children: React.ReactNode }) => <>{children}</>,
}));

import { MarkdownImagePreview } from "./MarkdownMedia";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const FRESH = "/api/agent/workspace/s1/content?path=workspace%2Fchart.png&ticket=new";
const TICKETLESS = "/api/agent/workspace/s1/content?path=workspace%2Fchart.png";
const EXPIRED = "/api/agent/workspace/s1/content?path=workspace%2Fchart.png&ticket=old-long-signed";

describe("MarkdownImagePreview stat 换新票", () => {
  let root: Root | undefined;
  let container: HTMLDivElement;
  beforeEach(() => {
    resolveFresh.mockReset();
    resolveFresh.mockResolvedValue(FRESH);
    container = document.createElement("div");
    document.body.appendChild(container);
    root = createRoot(container);
  });
  afterEach(async () => {
    await act(async () => root?.unmount());
    container.remove();
  });

  it("无票嵌图 stat 后渲染新票图片，不停在占位", async () => {
    await act(async () => {
      root!.render(<MarkdownImagePreview src={TICKETLESS} alt="" sessionId="s1" />);
    });
    await act(async () => { await Promise.resolve(); });
    const img = container.querySelector("img");
    expect(resolveFresh).toHaveBeenCalledWith("s1", "workspace/chart.png");
    expect(img?.getAttribute("src")).toBe(FRESH);
  });

  it("旧票嵌图加载失败后 stat 换新票，不降级为签名 URL 链接文本", async () => {
    await act(async () => {
      root!.render(<MarkdownImagePreview src={EXPIRED} alt="" sessionId="s1" />);
    });
    const img = container.querySelector("img");
    expect(img?.getAttribute("src")).toBe(EXPIRED);
    await act(async () => {
      img!.dispatchEvent(new Event("error", { bubbles: true }));
    });
    await act(async () => { await Promise.resolve(); });
    expect(resolveFresh).toHaveBeenCalledWith("s1", "workspace/chart.png");
    expect(container.querySelector("img")?.getAttribute("src")).toBe(FRESH);
    expect(container.textContent).not.toContain("ticket=old-long-signed");
  });

  it("stat 也失败时降级链接只显示文件名，不显示签名 URL 长串", async () => {
    resolveFresh.mockResolvedValue("");
    await act(async () => {
      root!.render(<MarkdownImagePreview src={EXPIRED} alt="" sessionId="s1" />);
    });
    await act(async () => {
      container.querySelector("img")!.dispatchEvent(new Event("error", { bubbles: true }));
    });
    await act(async () => { await Promise.resolve(); });
    const link = container.querySelector("a");
    expect(link?.textContent).toBe("chart.png");
    expect(container.textContent).not.toContain("ticket=");
  });
});

import MarkdownRenderer from "./MarkdownRenderer";

describe("MarkdownRenderer 嵌图身份不丢", () => {
  it("清单 previewUrl 是无 path 身份的旧签名直连时，失败后按原相对路径 stat 换新票", async () => {
    resolveFresh.mockReset();
    resolveFresh.mockResolvedValue(FRESH);
    const container = document.createElement("div");
    document.body.appendChild(container);
    const root = createRoot(container);
    const file: CHAT.TFile = {
      name: "chart.png",
      url: "http://127.0.0.1:1601/v1/home/transfer/preview?ticket=old-long-signed",
      previewUrl: "http://127.0.0.1:1601/v1/home/transfer/preview?ticket=old-long-signed",
      type: "png",
      size: 4096,
      homePath: "workspace/chart.png",
      relativePath: "workspace/chart.png",
    };
    await act(async () => {
      root.render(
        <MarkdownRenderer
          markDownContent="![chart](workspace/chart.png)"
          artifactFiles={[file]}
          sessionId="s1"
        />
      );
    });
    const img = container.querySelector("img");
    expect(img?.getAttribute("src")).toContain("ticket=old-long-signed");
    await act(async () => {
      img!.dispatchEvent(new Event("error", { bubbles: true }));
    });
    await act(async () => { await Promise.resolve(); });
    expect(resolveFresh).toHaveBeenCalledWith("s1", "workspace/chart.png");
    expect(container.querySelector("img")?.getAttribute("src")).toBe(FRESH);
    expect(container.textContent).not.toContain("ticket=old-long-signed");
    await act(async () => root.unmount());
    container.remove();
  });
});

describe("MarkdownImagePreview 占位与加载优先级（B组）", () => {
  it("换票中是定尺寸骨架占位不是空白，换票后 eager/high 加载", async () => {
    let release!: (v: string) => void;
    resolveFresh.mockReset();
    resolveFresh.mockImplementation(() => new Promise<string>((r) => { release = r; }));
    const container = document.createElement("div");
    document.body.appendChild(container);
    const root = createRoot(container);
    await act(async () => {
      root.render(<MarkdownImagePreview src={TICKETLESS} alt="chart" sessionId="s1" />);
    });
    const pending = container.querySelector('[data-testid="markdown-image-pending"]');
    expect(pending).not.toBeNull();
    expect(pending?.className).toContain("cute-skeleton");
    expect((pending as HTMLElement)?.style.aspectRatio).toBe("4 / 3");
    await act(async () => { release(FRESH); await Promise.resolve(); });
    const img = container.querySelector("img");
    expect(img?.getAttribute("loading")).toBe("eager");
    expect(img?.getAttribute("fetchpriority")).toBe("high");
    await act(async () => root.unmount());
    container.remove();
  });
});
