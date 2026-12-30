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

import AttachmentList from "./index";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const FRESH = "/api/agent/workspace/s1/content?path=workspace%2Fchart.png&ticket=new";

function chartFile(previewUrl: string): CHAT.TFile {
  return {
    name: "chart.png",
    url: previewUrl,
    previewUrl,
    type: "png",
    size: 4096,
    homePath: "workspace/chart.png",
    relativePath: "workspace/chart.png",
    originFileName: "workspace/chart.png",
  };
}

describe("交付卡缩略图 stat 换新票", () => {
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

  it("无票缩略图 stat 后渲染新票图片，不停在通用图标", async () => {
    const file = chartFile("/api/agent/workspace/s1/content?path=workspace%2Fchart.png");
    await act(async () => {
      root!.render(<AttachmentList files={[file]} preview sessionId="s1" />);
    });
    await act(async () => { await Promise.resolve(); });
    expect(resolveFresh).toHaveBeenCalledWith("s1", "workspace/chart.png");
    expect(container.querySelector("img")?.getAttribute("src")).toBe(FRESH);
  });

  it("旧票缩略图加载失败后 stat 换新票", async () => {
    const file = chartFile("/api/agent/workspace/s1/content?path=workspace%2Fchart.png&ticket=old");
    await act(async () => {
      root!.render(<AttachmentList files={[file]} preview sessionId="s1" />);
    });
    const img = container.querySelector("img");
    expect(img).not.toBeNull();
    await act(async () => {
      img!.dispatchEvent(new Event("error", { bubbles: true }));
    });
    await act(async () => { await Promise.resolve(); });
    expect(container.querySelector("img")?.getAttribute("src")).toBe(FRESH);
  });

  it("无预览地址但有 homePath 时 stat 拿缩略图", async () => {
    const file = chartFile("");
    await act(async () => {
      root!.render(<AttachmentList files={[file]} preview sessionId="s1" />);
    });
    await act(async () => { await Promise.resolve(); });
    expect(container.querySelector("img")?.getAttribute("src")).toBe(FRESH);
  });
});
