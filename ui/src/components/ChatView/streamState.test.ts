import { describe, expect, it } from "vitest";
import type { WorkspaceItem } from "@/conversation/render/workspaceItem";
import { isPlanTask, isWorkspacePreviewableTask } from "./streamState";

function item(overrides: Partial<WorkspaceItem> = {}): WorkspaceItem {
  return {
    key: "row-1",
    toolCallId: "call-1",
    toolName: "mcp__weather__forecast",
    status: "ok",
    inputText: "",
    outputText: "",
    output: [],
    display: {
      kind: "mcp",
      serverName: "天气",
      toolName: "forecast",
      result: '{"city":"北京市"}',
    },
    errorMessage: "",
    truncated: false,
    kind: "mcp",
    files: [],
    ...overrides,
  };
}

describe("isWorkspacePreviewableTask", () => {
  it("MCP 与纯文本工具不会自动打开右侧面板", () => {
    expect(isWorkspacePreviewableTask(item())).toBe(false);
    expect(
      isWorkspacePreviewableTask(
        item({
          toolName: "exec_command",
          display: { kind: "exec_command", command: "ls", output: "a.txt" },
          kind: "exec_command",
        })
      )
    ).toBe(false);
    expect(
      isWorkspacePreviewableTask(
        item({
          toolName: "agent_list",
          display: { kind: "text", text: "子智能体列表" },
          kind: "generic",
        })
      )
    ).toBe(false);
  });

  it("有文件产物、问数结果或专用预览面板时才自动跟随", () => {
    expect(
      isWorkspacePreviewableTask(
        item({
          toolName: "image_generation",
          display: {
            kind: "artifacts",
            files: [{ name: "index.html", path: "images/index.html" }],
          },
          kind: "generic",
          files: [{ name: "index.html", path: "images/index.html" }],
        })
      )
    ).toBe(true);
    expect(
      isWorkspacePreviewableTask(
        item({
          toolName: "run_sql",
          display: { kind: "text", text: "CSV written" },
          kind: "generic",
        })
      )
    ).toBe(true);
    expect(
      isWorkspacePreviewableTask(
        item({
          toolName: "run_sql",
          status: "running",
          display: { kind: "text", text: "执行中" },
          kind: "generic",
        })
      )
    ).toBe(false);
    expect(
      isWorkspacePreviewableTask(
        item({
          toolName: "deep_search",
          display: { kind: "deep_search", query: "React 19" },
          kind: "deep_search",
        })
      )
    ).toBe(true);
  });

  it("browser 只有带真实页面信息时才自动打开右侧预览", () => {
    expect(
      isWorkspacePreviewableTask(
        item({
          toolName: "browser",
          display: { kind: "browser", summary: "浏览器操作完成" },
          kind: "browser",
        })
      )
    ).toBe(false);
    expect(
      isWorkspacePreviewableTask(
        item({
          toolName: "browser",
          display: {
            kind: "browser",
            url: "https://example.com",
            title: "示例页",
          },
          kind: "browser",
        })
      )
    ).toBe(true);
  });
});

describe("isPlanTask", () => {
  it("识别 exit_plan_mode 与计划展示行", () => {
    expect(
      isPlanTask(
        item({
          toolName: "exit_plan_mode",
          display: { kind: "plan", markdown: "1. 步骤" },
          kind: "plan",
        })
      )
    ).toBe(true);
    expect(
      isPlanTask(
        item({
          toolName: "exit_plan_mode",
          display: { kind: "text", text: "已退出计划模式" },
          kind: "generic",
        })
      )
    ).toBe(true);
    expect(isPlanTask(item())).toBe(false);
  });
});
