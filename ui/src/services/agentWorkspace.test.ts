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
  it("keeps relative content previewUrl same-origin", () => {
    const file = toChatWorkspaceFile({
      relativePath: "workspace/report.md",
      name: "report.md",
      directory: false,
      size: 10,
      modifiedAt: 1,
      previewUrl: "/api/agent/workspace/session-1/content?path=workspace%2Freport.md&ticket=t",
      downloadUrl: "/api/agent/workspace/session-1/content?path=workspace%2Freport.md&ticket=t&download=1",
    });
    // Absolutizing to the API origin makes fetch cross-origin; the 302 to
    // Python then taints Origin and the preview fetch is CORS-blocked.
    expect(file.url).toBe(
      "/api/agent/workspace/session-1/content?path=workspace%2Freport.md&ticket=t"
    );
  });
});
