import { describe, expect, it } from "vitest";
import { resolveToolMotionKind } from "./ToolRow";

describe("resolveToolMotionKind", () => {
  it("maps tool labels to semantic motion kinds", () => {
    expect(resolveToolMotionKind("读取")).toBe("read");
    expect(resolveToolMotionKind("搜索")).toBe("search");
    expect(resolveToolMotionKind("编辑")).toBe("edit");
    expect(resolveToolMotionKind("运行终端命令")).toBe("terminal");
    expect(resolveToolMotionKind("子 Agent")).toBe("subagent");
    expect(resolveToolMotionKind("未知工具")).toBe("generic");
  });
});
