import { describe, expect, it } from "vitest";

import { toChatWorkspaceFile } from "./agentWorkspace";

describe("toChatWorkspaceFile", () => {
  it("keeps the workspace version and modified time on the UI file model", () => {
    const file = toChatWorkspaceFile({
      relativePath: "reports/report.pdf",
      name: "report.pdf",
      directory: false,
      size: 128,
      modifiedAt: 1_700_000_000_000,
      version: "18bcfe56800-80-1",
      contentType: "application/pdf",
      previewUrl: "https://files.test/content?path=reports%2Freport.pdf&v=18bcfe56800-80-1",
      downloadUrl: "https://files.test/content?path=reports%2Freport.pdf&v=18bcfe56800-80-1&download=1",
    });

    expect(file.version).toBe("18bcfe56800-80-1");
    expect(file.modifiedAt).toBe(1_700_000_000_000);
    expect(file.relativePath).toBe("reports/report.pdf");
    expect(file.resourceKey).toBe("reports/report.pdf");
    expect(file.url).toContain("v=18bcfe56800-80-1");
  });
});
