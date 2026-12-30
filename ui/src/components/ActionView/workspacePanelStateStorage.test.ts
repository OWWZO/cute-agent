import { afterAll, beforeEach, describe, expect, it, vi } from "vitest";

import {
  readWorkspacePanelState,
  updateWorkspacePanelState,
  writeWorkspacePanelState,
} from "./workspacePanelStateStorage";

describe("workspacePanelStateStorage", () => {
  const memory = new Map<string, string>();
  vi.stubGlobal("window", {
    localStorage: {
      getItem: (key: string) => memory.get(key) ?? null,
      setItem: (key: string, value: string) => {
        memory.set(key, value);
      },
      removeItem: (key: string) => {
        memory.delete(key);
      },
      clear: () => memory.clear(),
    },
  });

  afterAll(() => {
    vi.unstubAllGlobals();
  });

  beforeEach(() => {
    memory.clear();
  });

  it("按账号 scope 与会话隔离读写右侧面板状态", () => {
    writeWorkspacePanelState("root:default", "session-a", {
      open: true,
      expandedPaths: ["workspace", "workspace/e2e-flow-20261229"],
      selectedFilePath: "workspace/e2e-flow-20261229/report.md",
    });

    expect(readWorkspacePanelState("root:default", "session-a")).toEqual({
      open: true,
      expandedPaths: ["workspace", "workspace/e2e-flow-20261229"],
      selectedFilePath: "workspace/e2e-flow-20261229/report.md",
      openFilePaths: ["workspace/e2e-flow-20261229/report.md"],
      homeTabOpen: false,
      selectedTabKey: "workspace/e2e-flow-20261229/report.md",
    });
    expect(readWorkspacePanelState("root:default", "session-b").open).toBe(false);
    expect(readWorkspacePanelState("other:default", "session-a").open).toBe(false);
  });

  it("局部更新不丢其他字段，关闭面板保留展开与预览", () => {
    writeWorkspacePanelState("root:default", "session-a", {
      open: true,
      expandedPaths: ["workspace"],
      selectedFilePath: "workspace/a.md",
    });

    updateWorkspacePanelState("root:default", "session-a", { open: false });
    expect(readWorkspacePanelState("root:default", "session-a")).toEqual({
      open: false,
      expandedPaths: ["workspace"],
      selectedFilePath: "workspace/a.md",
      openFilePaths: ["workspace/a.md"],
      homeTabOpen: false,
      selectedTabKey: "workspace/a.md",
    });
  });

  it("持久化全部文件标签、首页标签与选中标签，刷新不只剩当前文件", () => {
    writeWorkspacePanelState("root:default", "session-a", {
      open: true,
      expandedPaths: ["workspace", "workspace/docs"],
      selectedFilePath: "workspace/chart.png",
      openFilePaths: [
        "workspace/docs/report.md",
        "workspace/chart.png",
        "workspace/docs/report.md",
        " ",
      ],
      homeTabOpen: true,
      selectedTabKey: "workspace/chart.png",
    });
    expect(readWorkspacePanelState("root:default", "session-a")).toEqual({
      open: true,
      expandedPaths: ["workspace", "workspace/docs"],
      selectedFilePath: "workspace/chart.png",
      openFilePaths: ["workspace/docs/report.md", "workspace/chart.png"],
      homeTabOpen: true,
      selectedTabKey: "workspace/chart.png",
    });
    // 只关面板不丢标签存档
    updateWorkspacePanelState("root:default", "session-a", { open: false });
    expect(
      readWorkspacePanelState("root:default", "session-a").openFilePaths
    ).toEqual(["workspace/docs/report.md", "workspace/chart.png"]);
  });

  it("显式关完标签后不靠旧 selectedFilePath 复活已关标签", () => {
    writeWorkspacePanelState("root:default", "session-a", {
      open: true,
      selectedFilePath: "workspace/b.md",
      openFilePaths: ["workspace/a.md", "workspace/b.md"],
      selectedTabKey: "workspace/b.md",
    });
    updateWorkspacePanelState("root:default", "session-a", {
      openFilePaths: [],
      homeTabOpen: true,
      selectedTabKey: "workspace-home",
    });
    expect(
      readWorkspacePanelState("root:default", "session-a").openFilePaths
    ).toEqual([]);
  });

  it("与左侧文件面板存档互不覆盖", () => {
    writeWorkspacePanelState("root:default", "session-a", {
      open: true,
      expandedPaths: ["workspace"],
      selectedFilePath: "workspace/a.md",
    });
    const keys = [...memory.keys()];
    expect(keys).toHaveLength(1);
    expect(keys[0]).not.toContain("cute.filePanel");
  });
});
