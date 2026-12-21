import { describe, expect, it } from "vitest";
import { mergeWorkspaceItems, type WorkspaceItem } from "./workspaceItem";

function item(key: string, answer: string): WorkspaceItem {
  return {
    key,
    toolCallId: key,
    toolName: "deep_search",
    status: "ok",
    inputText: "",
    outputText: "",
    output: [],
    display: {
      kind: "deep_search",
      stage: "report",
      answer,
    },
    errorMessage: "",
    truncated: false,
    kind: "deep_search",
    files: [],
  };
}

describe("mergeWorkspaceItems", () => {
  it("keeps the last complete task when summary hides the tool row", () => {
    const previous = new Map([["tool:1", item("tool:1", "完整报告")]]);

    const next = mergeWorkspaceItems(previous, []);

    expect(next.get("tool:1")?.display).toEqual(
      expect.objectContaining({ answer: "完整报告" })
    );
  });

  it("replaces the cached task with newer streaming content", () => {
    const previous = new Map([["tool:1", item("tool:1", "旧内容")]]);

    const next = mergeWorkspaceItems(previous, [item("tool:1", "新内容")]);

    expect(next.get("tool:1")?.display).toEqual(
      expect.objectContaining({ answer: "新内容" })
    );
  });
});
