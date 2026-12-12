import { describe, expect, it } from "vitest";
import {
  mergeHtmlPreviewIntoToolCall,
  resolveTaskFields,
  resolveTaskToolCallId,
  resolveTaskToolResult,
  resolveTaskToolResultText,
} from "./toolCalls";

describe("tool result resolution", () => {
  it("reads a tool result from resultMap", () => {
    const task = {
      messageType: "tool_result",
      toolResult: {
        toolName: "workspace_grep",
        toolCallId: "child-call-1",
        toolParam: { pattern: "Controller" },
        toolResult: "2 matches",
      },
    } as unknown as CHAT.Task;

    expect(resolveTaskToolResult(task)).toEqual({
      toolName: "workspace_grep",
      toolCallId: "child-call-1",
      toolParam: { pattern: "Controller" },
      toolResult: "2 matches",
    });
    expect(resolveTaskToolResultText(task)).toBe("2 matches");
    expect(resolveTaskToolCallId(task)).toBe("child-call-1");
    expect(resolveTaskFields(task).messageType).toBe("tool_result");
  });

  it("keeps structured result objects readable as JSON text", () => {
    const task = {
      messageType: "tool_result",
      toolResult: {
          toolName: "workspace_read",
          toolResult: {
            content: "hello",
            lines: 1,
          },
        },
    } as unknown as CHAT.Task;

    expect(resolveTaskToolResultText(task)).toBe(
      JSON.stringify({
        content: "hello",
        lines: 1,
      })
    );
  });

  it("falls back to result fields when a tool result wrapper is absent", () => {
    const task = {
      messageType: "tool_result",
      toolName: "workspace_read",
        data: "file contents",
    } as unknown as CHAT.Task;

    expect(resolveTaskToolResultText(task)).toBe("file contents");
  });

  // 回归：调用方同时需要 resolveTaskToolResult 时，传入已解析结果应等价，
  // 避免对象型 toolResult 在流式每帧重复 JSON.stringify。
  it("传入已解析结果时与内部自行解析等价", () => {
    const task = {
      messageType: "tool_result",
      toolResult: {
        toolName: "workspace_grep",
        toolResult: { matches: ["a", "b"] },
      },
    } as unknown as CHAT.Task;

    expect(resolveTaskToolResultText(task, resolveTaskToolResult(task))).toBe(
      resolveTaskToolResultText(task)
    );
  });

  it("空 task / 非对象 toolResult 不抛异常", () => {
    expect(resolveTaskToolResultText(undefined)).toBe("");
    expect(
      resolveTaskToolResultText({ toolResult: 42 } as unknown as CHAT.Task)
    ).toBe("");
  });
});

describe("mergeHtmlPreviewIntoToolCall", () => {
  it("copies html fileInfo onto the original canvas_publish tool card", () => {
    const toolTask = {
      messageType: "tool_call",
      messageId: "call-1",
      toolName: "canvas_publish",
      toolCallId: "call-1",
      status: "running",
    } as unknown as MESSAGE.Task;
    const htmlTask = {
      messageType: "html",
      messageId: "call-1",
      toolCallId: "call-1",
      fileInfo: [
        {
          fileName: "page.html",
          relativePath: "page.html",
          domainUrl: "http://x/preview/page.html",
          ossUrl: "http://x/download/page.html",
        },
      ],
    } as unknown as MESSAGE.Task;

    const merged = mergeHtmlPreviewIntoToolCall(toolTask, htmlTask);

    expect(merged.messageType).toBe("tool_call");
    expect(merged.toolName).toBe("canvas_publish");
    expect(merged.fileInfo?.[0]?.fileName).toBe("page.html");
    expect(merged.fileInfo?.[0]?.domainUrl).toBe(
      "http://x/preview/page.html"
    );
  });
});

describe("resolveTaskFields 语义", () => {
  it("直接返回任务顶层字段", () => {
    expect(resolveTaskFields(undefined)).toEqual({});
    expect(
      resolveTaskFields({ messageType: "tool_result" } as unknown as CHAT.Task)
        .messageType
    ).toBe("tool_result");
  });
});
