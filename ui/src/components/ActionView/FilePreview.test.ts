import { describe, expect, it } from "vitest";
import type { WorkspaceItem } from "@/conversation/render/workspaceItem";
import { resolveFilePreviewPrimaryFile } from "./FilePreview";

function artifactItem(): WorkspaceItem {
  return {
    key: "row-1",
    toolCallId: "call-1",
    toolName: "image_generation_tool",
    status: "ok",
    inputText: '{"prompt":"猫"}',
    outputText: "",
    output: [],
    display: {
      kind: "artifacts",
      summary: "cat_test.png",
      files: [
        {
          name: "cat_test.png",
          path: "tooltest/cat_test.png",
          mime: "image/png",
          size: 2048,
          url: "http://127.0.0.1:1601/v1/file_tool/preview/session/cat_test.png",
        },
      ],
    },
    errorMessage: "",
    truncated: false,
    kind: "artifacts",
    files: [
      {
        name: "cat_test.png",
        path: "tooltest/cat_test.png",
        mime: "image/png",
        size: 2048,
      },
    ],
  };
}

describe("resolveFilePreviewPrimaryFile", () => {
  it("会话文件目录命中时优先使用目录里的真实 URL", () => {
    const item = artifactItem();
    const catalogFile = {
      name: "cat_test.png",
      relativePath: "tooltest/cat_test.png",
      url: "http://catalog.test/cat_test.png",
      type: "png",
      size: 2048,
    } as CHAT.TFile;

    expect(resolveFilePreviewPrimaryFile(item, [catalogFile])).toBe(catalogFile);
  });

  it("目录未命中时回退到工具卡 display 的文件 URL，不再退化成文件名文本", () => {
    const file = resolveFilePreviewPrimaryFile(artifactItem(), []);

    expect(file).toMatchObject({
      name: "cat_test.png",
      type: "png",
      mimeType: "image/png",
      relativePath: "tooltest/cat_test.png",
      url: "http://127.0.0.1:1601/v1/file_tool/preview/session/cat_test.png",
    });
    expect(file?.missing).toBe(false);
  });

  it("非产物卡且目录未命中时保持无主文件", () => {
    const item = {
      ...artifactItem(),
      display: { kind: "text", summary: "说明", text: "纯文本" },
      kind: "generic",
    } as WorkspaceItem;

    expect(resolveFilePreviewPrimaryFile(item, [])).toBeUndefined();
  });
});
