import { describe, expect, it } from "vitest";

import { mergeFileTabWithCatalog } from "./fileTabFreshness";
import type { WorkspaceFileItem } from "./workspaceFiles";

function file(overrides: Partial<WorkspaceFileItem>): WorkspaceFileItem {
  return {
    name: "report.pdf",
    type: "pdf",
    url: "",
    size: 0,
    task: { messageType: "file" } as WorkspaceFileItem["task"],
    ...overrides,
  };
}

describe("mergeFileTabWithCatalog", () => {
  it("catalog 命中时用当前版本 URL 覆盖工具卡旧快照", () => {
    const merged = mergeFileTabWithCatalog(
      file({
        url: "https://files.test/tool/preview/old.pdf",
        previewUrl: "https://files.test/tool/preview/old.pdf",
      }),
      file({
        url: "https://files.test/content?path=report.pdf&v=v2",
        previewUrl: "https://files.test/content?path=report.pdf&v=v2",
        size: 2048,
        version: "v2",
        modifiedAt: 200,
      })
    );

    expect(merged.url).toContain("v=v2");
    expect(merged.previewUrl).toContain("v=v2");
    expect(merged.version).toBe("v2");
    expect(merged.modifiedAt).toBe(200);
    expect(merged.size).toBe(2048);
  });

  it("catalog 没有命中时保留 tab 自己的兜底 URL", () => {
    const tab = file({
      url: "https://files.test/tool/preview/old.pdf",
      previewUrl: "https://files.test/tool/preview/old.pdf",
      version: "v1",
    });

    expect(mergeFileTabWithCatalog(tab)).toBe(tab);
  });
});
