import { describe, expect, it } from "vitest";

import {
  claimPreviewFailureRetry,
  clearPreviewFailureRetries,
  mergeFileTabWithCatalog,
} from "./fileTabFreshness";
import type { WorkspaceFileItem } from "./workspaceFiles";

function file(overrides: Partial<WorkspaceFileItem>): WorkspaceFileItem {
  return {
    name: "report.pdf",
    type: "pdf",
    url: "",
    size: 0,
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

describe("旧失败缓存失效", () => {
  it("catalog 健康命中时清掉 tab 的旧 missing 失败态", () => {
    const merged = mergeFileTabWithCatalog(
      file({
        name: "old.md",
        type: "md",
        url: "",
        missing: true,
        missingReason: "引用资源不存在或已失效",
      }),
      file({
        name: "old.md",
        type: "md",
        url: "/api/agent/workspace/s1/content?path=workspace%2Fold.md&v=v2",
        previewUrl:
          "/api/agent/workspace/s1/content?path=workspace%2Fold.md&v=v2",
        version: "v2",
      })
    );

    expect(merged.missing).toBeFalsy();
    expect(merged.missingReason).toBeFalsy();
    expect(merged.previewUrl).toContain("v=v2");
  });

  it("catalog 明确标记 missing 时保留缺失态与原因", () => {
    const merged = mergeFileTabWithCatalog(
      file({ url: "https://files.test/old.md" }),
      file({ url: "", missing: true, missingReason: "文件不存在" })
    );

    expect(merged.missing).toBe(true);
    expect(merged.missingReason).toBe("文件不存在");
  });

  it("catalog 只有身份没有可用 URL 时不冒充健康事实", () => {
    const merged = mergeFileTabWithCatalog(
      file({
        url: "",
        missing: true,
        missingReason: "引用资源不存在或已失效",
      }),
      file({ url: "" })
    );

    expect(merged.missing).toBe(true);
    expect(merged.missingReason).toBe("引用资源不存在或已失效");
  });
});

describe("预览失败自动重验守卫", () => {
  it("同一文件一次打开周期只自动重试一次，防新票 URL 循环", () => {
    const attempted = new Set<string>();

    expect(claimPreviewFailureRetry(attempted, "workspace/old.md")).toBe(true);
    expect(claimPreviewFailureRetry(attempted, "workspace/old.md")).toBe(false);
    expect(claimPreviewFailureRetry(attempted, "")).toBe(false);
  });

  it("显式重新打开清掉该文件的失败记录，下次失败可再自动重试", () => {
    const attempted = new Set<string>();
    claimPreviewFailureRetry(attempted, "workspace/old.md");
    claimPreviewFailureRetry(attempted, "workspace/other.md");

    clearPreviewFailureRetries(attempted, "workspace/old.md");

    expect(claimPreviewFailureRetry(attempted, "workspace/old.md")).toBe(true);
    expect(claimPreviewFailureRetry(attempted, "workspace/other.md")).toBe(false);
  });
});