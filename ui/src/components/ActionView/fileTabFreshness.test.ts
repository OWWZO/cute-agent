import { describe, expect, it } from "vitest";

import {
  bumpReloadGeneration,
  claimPreviewFailureRetry,
  claimPreviewRequest,
  clearPreviewFailureRetries,
  isLatestPreviewRequest,
  mergeFileTabWithCatalog,
  previewContentKey,
  previewEntranceKey,
  reloadGenerationFor,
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

describe("慢加载旧结果不覆盖", () => {
  it("重载代次按文件隔离：A 刷新不让 B 重挂", () => {
    const empty = new Map<string, number>();
    const afterA = bumpReloadGeneration(empty, "a/report.md");
    const afterAA = bumpReloadGeneration(afterA, "a/report.md");
    expect(reloadGenerationFor(afterAA, "a/report.md")).toBe(2);
    expect(reloadGenerationFor(afterAA, "b/report.md")).toBe(0);
    // React state 不可变更新：旧 Map 不被改写。
    expect(empty.size).toBe(0);
    expect(reloadGenerationFor(afterA, "a/report.md")).toBe(1);
  });

  it("同文件旧请求被新请求淘汰，不同文件互不淘汰", () => {
    const inFlight = new Map<string, number>();
    const slowA = claimPreviewRequest(inFlight, "a/report.md");
    const fastB = claimPreviewRequest(inFlight, "b/report.md");
    const newerA = claimPreviewRequest(inFlight, "a/report.md");
    // A 的慢结果回来时已不是最新，必须丢弃；B 不受 A 影响。
    expect(isLatestPreviewRequest(inFlight, "a/report.md", slowA)).toBe(false);
    expect(isLatestPreviewRequest(inFlight, "a/report.md", newerA)).toBe(true);
    expect(isLatestPreviewRequest(inFlight, "b/report.md", fastB)).toBe(true);
  });
});

describe("预览入场与内容重建分离", () => {
  it("刷新同文件只换内容键，不换入场键；换文件才换入场键", () => {
    const entrance = previewEntranceKey("a/report.md");
    expect(previewEntranceKey("a/report.md")).toBe(entrance);
    expect(previewEntranceKey("b/report.md")).not.toBe(entrance);
    const before = previewContentKey("a/report.md", "v1", 0);
    expect(previewContentKey("a/report.md", "v1", 1)).not.toBe(before);
    expect(previewContentKey("a/report.md", "v2", 0)).not.toBe(before);
    expect(previewContentKey("a/report.md", "v1", 0)).toBe(before);
  });
});
