import { describe, expect, it } from "vitest";

import { normalizeSessionArtifactFiles } from "./taskArtifacts";
import {
  selectFinalReplyFirstPreviewFile,
  shouldAutoOpenFinalPreview,
} from "./workspacePreview";

function file(
  name: string,
  relativePath = name,
  missing = false
): CHAT.TFile {
  return {
    name,
    relativePath,
    url: `https://files.test/${relativePath}`,
    type: name.split(".").pop() || "txt",
    size: 100,
    missing,
  };
}

describe("selectFinalReplyFirstPreviewFile", () => {
  it("会话文件保留 run 与 artifact 角色", () => {
    const [normalized] = normalizeSessionArtifactFiles([
      {
        requestId: "run-2",
        artifactRole: "output",
        displayName: "report.html",
        relativePath: "reports/report.html",
        previewUrl: "https://files.test/report.html",
      },
    ], "session-1");

    expect(normalized).toMatchObject({
      requestId: "run-2",
      artifactRole: "output",
    });
  });

  it("展开最终回复文件块的第一个文件，不按文件清单顺序", () => {
    const files = [
      file("notes.md", "output/notes.md"),
      file("report.html", "output/report.html"),
      file("chart.png", "output/chart.png"),
    ];
    const finalText =
      "已完成。$$$ output/report.html, output/notes.md";

    expect(
      selectFinalReplyFirstPreviewFile(finalText, files)?.name
    ).toBe("report.html");
  });

  it("最终回复没有文件块时不展开，不回退工具产物", () => {
    const files = [file("tool-output.html", "output/tool-output.html")];

    expect(
      selectFinalReplyFirstPreviewFile("已完成，没有交付文件。", files)
    ).toBeUndefined();
    expect(selectFinalReplyFirstPreviewFile(undefined, files)).toBeUndefined();
    expect(selectFinalReplyFirstPreviewFile("", files)).toBeUndefined();
  });

  it("文件块首个文件缺失时取块内下一个可预览文件", () => {
    const files = [
      file("gone.html", "output/gone.html", true),
      file("report.html", "output/report.html"),
      file("outside.html", "output/outside.html"),
    ];
    const finalText = "已完成。$$$ output/gone.html, output/report.html";

    expect(
      selectFinalReplyFirstPreviewFile(finalText, files)?.name
    ).toBe("report.html");
  });

  it("文件块文件不在清单时不拿清单里其他文件顶替", () => {
    const files = [file("other.html", "output/other.html")];
    const finalText = "已完成。$$$ output/report.html";

    expect(
      selectFinalReplyFirstPreviewFile(finalText, files)
    ).toBeUndefined();
  });
});

describe("终态定位本次交付（accept-1230 回归）", () => {
  const finalText =
    "已完成。$$$ workspace/accept-1230/report.md, workspace/accept-1230/chart.png";
  const oldReport = {
    ...file("report.md", "workspace/e2e-flow/report.md"),
    homePath: "workspace/e2e-flow/report.md",
  };

  it("清单只有旧同名文件时不展开旧文件", () => {
    expect(selectFinalReplyFirstPreviewFile(finalText, [oldReport])).toBeUndefined();
  });

  it("清单刷新含本次交付后展开本次首文件", () => {
    const newReport = {
      ...file("report.md", "workspace/accept-1230/report.md"),
      homePath: "workspace/accept-1230/report.md",
    };
    expect(
      selectFinalReplyFirstPreviewFile(finalText, [oldReport, newReport])
        ?.homePath
    ).toBe("workspace/accept-1230/report.md");
  });
});

describe("shouldAutoOpenFinalPreview", () => {
  it("本轮刚完成时即使右侧停着旧标签也定位本次交付", () => {
    expect(
      shouldAutoOpenFinalPreview({
        streamLoading: false,
        hasTabs: true,
        userClosedWorkspace: false,
        justFinishedPending: true,
      })
    ).toBe(true);
  });

  it("历史进入即使停着存档旧标签也定位该会话交付", () => {
    expect(
      shouldAutoOpenFinalPreview({
        streamLoading: false,
        hasTabs: true,
        userClosedWorkspace: false,
        justFinishedPending: false,
      })
    ).toBe(true);
    expect(
      shouldAutoOpenFinalPreview({
        streamLoading: false,
        hasTabs: false,
        userClosedWorkspace: false,
        justFinishedPending: false,
      })
    ).toBe(true);
  });

  it("流式中或用户手动关过工作区时不弹回", () => {
    expect(
      shouldAutoOpenFinalPreview({
        streamLoading: true,
        hasTabs: false,
        userClosedWorkspace: false,
        justFinishedPending: true,
      })
    ).toBe(false);
    expect(
      shouldAutoOpenFinalPreview({
        streamLoading: false,
        hasTabs: false,
        userClosedWorkspace: true,
        justFinishedPending: true,
      })
    ).toBe(false);
  });
});
