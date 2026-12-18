import { describe, expect, it } from "vitest";

import {
  buildAgentStreamRequest,
  mapSessionFiles,
} from "./agentRequest";

describe("agentRequest", () => {
  it("会把当前轮上传附件映射为后端可消费的 sessionFiles", () => {
    const files: CHAT.TFile[] = [
      {
        name: "source-image.png",
        url: "https://file.example.com/preview/source-image.png",
        previewUrl: "https://file.example.com/preview/source-image.png",
        downloadUrl: "https://file.example.com/download/source-image.png",
        type: "png",
        size: 1024,
        resourceKey: "session-1:source-image.png:hash",
        mimeType: "image/png",
        originFileName: "原图.png",
        slot: 1,
        assetKind: "image",
        relativePath: "source/source-image.png",
      },
    ];

    expect(mapSessionFiles(files)).toEqual([
      {
        fileName: "source-image.png",
        slot: 1,
        kind: "image",
        ossUrl: "https://file.example.com/download/source-image.png",
        domainUrl: "https://file.example.com/preview/source-image.png",
        fileSize: 1024,
        fileType: "png",
        resourceKey: "session-1:source-image.png:hash",
        mimeType: "image/png",
        originFileName: "原图.png",
        relativePath: "source/source-image.png",
      },
    ]);
  });

  it("会携带 sessionFiles 且不会透传旧角色字段", () => {
    const request = buildAgentStreamRequest({
      sessionId: "session-1",
      requestId: "req-1",
      message: "基于这张图改成赛博朋克风",
      collaborationMode: "normal",
      files: [
        {
          name: "source-image.png",
          url: "https://file.example.com/preview/source-image.png",
          previewUrl: "https://file.example.com/preview/source-image.png",
          downloadUrl: "https://file.example.com/download/source-image.png",
          type: "png",
          size: 1024,
          slot: 1,
          assetKind: "image",
          relativePath: "attachments/home.png",
        },
      ],
    });

    expect(request).toMatchObject({
      sessionId: "session-1",
      requestId: "req-1",
      query: "基于这张图改成赛博朋克风",
      collaborationMode: "normal",
      sessionFiles: [
        {
          fileName: "source-image.png",
          slot: 1,
          kind: "image",
          relativePath: "attachments/home.png",
        },
      ],
    });
    expect(request).not.toHaveProperty("aiAgentId");
  });

  it("forcePlanMode 为真时写入请求体", () => {
    const request = buildAgentStreamRequest({
      sessionId: "session-2",
      requestId: "req-2",
      message: "重新规划",
      collaborationMode: "cluster",
      forcePlanMode: true,
    });

    expect(request).toMatchObject({
      collaborationMode: "cluster",
      forcePlanMode: true,
    });
  });
});
