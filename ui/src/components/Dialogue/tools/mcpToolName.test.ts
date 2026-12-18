import { describe, expect, it } from "vitest";
import {
  formatMcpServerLabel,
  formatMcpToolLabel,
  isCompactMcpResult,
  looksLikeJson,
} from "./mcpToolName";

describe("mcpToolName", () => {
  it("判定紧凑结果与 JSON 结果", () => {
    expect(isCompactMcpResult("ok")).toBe(true);
    expect(isCompactMcpResult("line one\nline two")).toBe(false);
    expect(isCompactMcpResult('{"a":1}')).toBe(false);
    expect(isCompactMcpResult("x".repeat(200))).toBe(false);
    expect(looksLikeJson('{"a":1}')).toBe(true);
    expect(looksLikeJson("[1,2]")).toBe(true);
    expect(looksLikeJson("plain text")).toBe(false);
  });

  it("格式化 server 标签并剥离插件命名空间", () => {
    expect(formatMcpServerLabel("filesystem")).toBe("Filesystem");
    expect(formatMcpServerLabel("plugin:my-plugin:github")).toBe("Github");
  });

  it("工具名去重 server 前缀", () => {
    expect(formatMcpToolLabel("read_file", "Filesystem")).toBe("Read file");
    expect(formatMcpToolLabel("github_list_issues", "Github")).toBe(
      "List issues"
    );
  });
});
