import { describe, expect, it } from "vitest";

import { collectPendingArtifactKeys } from "./useSessionFileTasks";

function turnWithConclusion(result: string): CHAT.SessionTurnSummary {
  return {
    sessionId: "session-a",
    requestId: "run-a",
    query: "问题",
    files: [],
    forceStop: false,
    loading: false,
    tasks: [],
    multiAgent: { tasks: [] },
    conclusion: { result } as unknown as CHAT.Task,
  };
}

function workspaceFile(relativePath: string): CHAT.TFile {
  return {
    name: relativePath.split("/").pop() || relativePath,
    type: "md",
    size: 1,
    relativePath,
    resourceKey: relativePath,
    url: `http://localhost/${relativePath}`,
  };
}

const CONCLUSION_WITH_FILES = [
  "正文",
  "",
  "$$$",
  "research/harness-00-final-synthesis.md、research/harness-01-anthropic-claude-code.md",
].join("\n");

describe("collectPendingArtifactKeys", () => {
  it("首屏没有工具行时，返回结论卡声明但尚未匹配的路径", () => {
    const pending = collectPendingArtifactKeys(
      [turnWithConclusion(CONCLUSION_WITH_FILES)],
      []
    );

    expect(pending).toEqual([
      "research/harness-00-final-synthesis.md",
      "research/harness-01-anthropic-claude-code.md",
    ]);
  });

  it("会话文件清单已经覆盖全部路径时不再补拉", () => {
    const pending = collectPendingArtifactKeys(
      [turnWithConclusion(CONCLUSION_WITH_FILES)],
      [
        workspaceFile("research/harness-00-final-synthesis.md"),
        workspaceFile("research/harness-01-anthropic-claude-code.md"),
      ]
    );

    expect(pending).toEqual([]);
  });

  it("只匹配到一部分时仍触发补拉，返回该结论声明的路径", () => {
    const pending = collectPendingArtifactKeys(
      [turnWithConclusion(CONCLUSION_WITH_FILES)],
      [workspaceFile("research/harness-00-final-synthesis.md")]
    );

    expect(pending).toEqual([
      "research/harness-00-final-synthesis.md",
      "research/harness-01-anthropic-claude-code.md",
    ]);
  });

  it("终答没有文件段时不触发补拉", () => {
    const pending = collectPendingArtifactKeys(
      [turnWithConclusion("只有正文，没有文件段。")],
      []
    );

    expect(pending).toEqual([]);
  });
});
