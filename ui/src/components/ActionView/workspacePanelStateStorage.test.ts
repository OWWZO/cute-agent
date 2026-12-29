import { afterAll, beforeEach, describe, expect, it, vi } from "vitest";

import {
  readWorkspacePanelState,
  updateWorkspacePanelState,
  writeWorkspacePanelState,
} from "./workspacePanelStateStorage";

describe("workspacePanelStateStorage", () => {
  const memory = new Map<string, string>();
  vi.stubGlobal("window", {
    sessionStorage: {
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
    });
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
