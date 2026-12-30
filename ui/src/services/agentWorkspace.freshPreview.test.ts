// @vitest-environment jsdom
import { describe, expect, it, vi } from "vitest";

const get = vi.hoisted(() => vi.fn());
vi.mock("@/utils/request", () => ({ default: { get } }));
vi.mock("@/utils/origin", () => ({
  resolveServiceBaseUrl: (value: string) => value,
}));

import { resolveFreshPreviewUrl } from "./agentWorkspace";

describe("resolveFreshPreviewUrl 换票去重（B组）", () => {
  it("同一文件并发+重复挂载只 stat 一次，嵌图与缩略图共享新票", async () => {
    get.mockReset();
    get.mockResolvedValue({
      relativePath: "workspace/chart-b.png",
      name: "chart-b.png",
      directory: false,
      size: 1,
      modifiedAt: 0,
      previewUrl: "/api/agent/workspace/s-b/content?path=workspace%2Fchart-b.png&ticket=new",
    });
    const [a, b] = await Promise.all([
      resolveFreshPreviewUrl("s-b", "workspace/chart-b.png"),
      resolveFreshPreviewUrl("s-b", "workspace/chart-b.png"),
    ]);
    const c = await resolveFreshPreviewUrl("s-b", "workspace/chart-b.png");
    expect(a).toContain("ticket=new");
    expect(b).toBe(a);
    expect(c).toBe(a);
    expect(get).toHaveBeenCalledTimes(1);
  });
});
