import { afterAll, beforeEach, describe, expect, it, vi } from "vitest";

import {
  readFilePanelState,
  updateFilePanelState,
  writeFilePanelState,
} from "./filePanelStateStorage";

describe("filePanelStateStorage", () => {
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

  it("按账号 scope 与会话隔离读写面板状态", () => {
    writeFilePanelState("root:default", "session-a", {
      open: true,
      expandedPaths: ["workspace", "workspace/reports"],
      selectedFilePath: "workspace/reports/a.md",
    });

    expect(readFilePanelState("root:default", "session-a")).toEqual({
      open: true,
      expandedPaths: ["workspace", "workspace/reports"],
      selectedFilePath: "workspace/reports/a.md",
    });
    expect(readFilePanelState("root:default", "session-b")).toEqual({
      open: false,
      expandedPaths: [],
      selectedFilePath: "",
    });
    expect(readFilePanelState("other:default", "session-a").open).toBe(false);
  });

  it("局部更新不丢其他字段，关闭面板保留展开与预览", () => {
    writeFilePanelState("root:default", "session-a", {
      open: true,
      expandedPaths: ["workspace"],
      selectedFilePath: "workspace/a.md",
    });

    updateFilePanelState("root:default", "session-a", { open: false });
    expect(readFilePanelState("root:default", "session-a")).toEqual({
      open: false,
      expandedPaths: ["workspace"],
      selectedFilePath: "workspace/a.md",
    });

    updateFilePanelState("root:default", "session-a", {
      expandedPaths: ["workspace", "memory"],
    });
    expect(
      readFilePanelState("root:default", "session-a").expandedPaths
    ).toEqual(["workspace", "memory"]);
  });

  it("脏数据与空会话回退默认状态，路径去重去空", () => {
    writeFilePanelState("root:default", "session-a", {
      open: true,
      expandedPaths: ["workspace", "", "workspace", " memory "],
      selectedFilePath: " workspace/a.md ",
    });
    expect(readFilePanelState("root:default", "session-a")).toEqual({
      open: true,
      expandedPaths: ["workspace", "memory"],
      selectedFilePath: "workspace/a.md",
    });

    memory.set(
      [...memory.keys()][0],
      JSON.stringify({ open: "yes", expandedPaths: "workspace" })
    );
    expect(readFilePanelState("root:default", "session-a")).toEqual({
      open: false,
      expandedPaths: [],
      selectedFilePath: "",
    });
    expect(readFilePanelState("root:default", "")).toEqual({
      open: false,
      expandedPaths: [],
      selectedFilePath: "",
    });
  });
});
