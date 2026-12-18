import { describe, expect, it } from "vitest";

import { buildSubmitPayload } from "./inputMode";

describe("inputMode", () => {
  it("深度研究模式不再透传输出格式，仅打开 isClusterMode", () => {
    expect(
      buildSubmitPayload({
        question: "帮我调研竞品",
        collaborationMode: "cluster",
        uploadedFiles: [],
      })
    ).toMatchObject({
      collaborationMode: "cluster",
    });
    expect(
      buildSubmitPayload({
        question: "帮我调研竞品",
        collaborationMode: "cluster",
        uploadedFiles: [],
      })
    ).not.toHaveProperty("outputStyle");
  });

  it("本轮计划开关只在显式打开时透传 forcePlanMode", () => {
    expect(
      buildSubmitPayload({
        question: "重新规划",
        collaborationMode: "cluster",
        uploadedFiles: [],
        forcePlanMode: true,
      })
    ).toMatchObject({
      collaborationMode: "cluster",
      forcePlanMode: true,
    });
    expect(
      buildSubmitPayload({
        question: "继续执行",
        collaborationMode: "cluster",
        uploadedFiles: [],
      })
    ).not.toHaveProperty("forcePlanMode");
  });

  it("标准任务不透传 outputStyle", () => {
    expect(
      buildSubmitPayload({
        question: "先帮我分析这个问题",
        collaborationMode: "normal",
        uploadedFiles: [],
      })
    ).toMatchObject({
      collaborationMode: "normal",
    });
    expect(
      buildSubmitPayload({
        question: "先帮我分析这个问题",
        collaborationMode: "normal",
        uploadedFiles: [],
      })
    ).not.toHaveProperty("outputStyle");
  });

  it("思考开启但未指定强度时默认使用高", () => {
    expect(
      buildSubmitPayload({
        question: "分析这个问题",
        collaborationMode: "normal",
        uploadedFiles: [],
        thinking: true,
      })
    ).toMatchObject({
      thinking: true,
      thinkingEffort: "high",
    });
  });

  it("思考强度只有空白字符时同样回落到默认高", () => {
    expect(
      buildSubmitPayload({
        question: "分析这个问题",
        collaborationMode: "normal",
        uploadedFiles: [],
        thinking: true,
        thinkingEffort: "  ",
      })
    ).toMatchObject({
      thinking: true,
      thinkingEffort: "high",
    });
  });

  it("提交载荷保留带 slot 的附件绑定", () => {
    const payload = buildSubmitPayload({
      question: "首页 [Image #1] 改成苹果风",
      collaborationMode: "normal",
      uploadedFiles: [
        {
          name: "home.png",
          url: "https://example.com/home.png",
          type: "png",
          size: 12,
          slot: 1,
          assetKind: "image",
          relativePath: "attachments/a/home.png",
        },
      ],
    });

    expect(payload.files).toEqual([
      expect.objectContaining({
        slot: 1,
        assetKind: "image",
        relativePath: "attachments/a/home.png",
      }),
    ]);
  });
});
