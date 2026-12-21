import React, { act } from "react";
import { createRoot } from "react-dom/client";
import { beforeEach, describe, expect, it, vi } from "vitest";

import { useSessionWorkspaceFiles } from "./useSessionWorkspaceFiles";
import { emitSessionNotice } from "@/conversation/data/sessionNoticeBus";

const listWorkspaceFiles = vi.hoisted(() => vi.fn());
const statWorkspaceFile = vi.hoisted(() => vi.fn());

vi.mock("@/services/agentWorkspace", () => ({
  agentWorkspaceApi: {
    listFiles: listWorkspaceFiles,
    statFile: statWorkspaceFile,
  },
  toChatWorkspaceFile: (entry: {
    relativePath: string;
    name: string;
    size: number;
    previewUrl?: string;
    version?: string;
    modifiedAt?: number;
  }) => ({
    name: entry.name,
    type: entry.name.split(".").pop() || "",
    size: entry.size,
    url: entry.previewUrl || "",
    previewUrl: entry.previewUrl || "",
    version: entry.version,
    modifiedAt: entry.modifiedAt,
    resourceKey: entry.relativePath,
    relativePath: entry.relativePath,
  }),
}));

class FakeText {
  readonly nodeType = 3;
  readonly nodeName = "#text";
  readonly childNodes: FakeNode[] = [];
  parentNode: FakeNode | null = null;

  constructor(public data: string) {}

  get textContent(): string {
    return this.data;
  }

  set textContent(value: string) {
    this.data = value;
  }
}

class FakeElement {
  readonly nodeType = 1;
  readonly tagName: string;
  readonly namespaceURI = "http://www.w3.org/1999/xhtml";
  readonly childNodes: FakeNode[] = [];
  readonly style = {};
  readonly attributes: Record<string, string> = {};
  readonly ownerDocument = globalThis.document;
  parentNode: FakeNode | null = null;
  firstChild: FakeNode | null = null;

  constructor(readonly nodeName: string) {
    this.tagName = nodeName.toUpperCase();
  }

  appendChild(child: FakeNode): FakeNode {
    this.childNodes.push(child);
    child.parentNode = this;
    this.firstChild = this.childNodes[0];
    return child;
  }

  insertBefore(child: FakeNode, ref: FakeNode | null): FakeNode {
    const index = ref ? this.childNodes.indexOf(ref) : -1;
    if (index < 0) this.childNodes.push(child);
    else this.childNodes.splice(index, 0, child);
    child.parentNode = this;
    this.firstChild = this.childNodes[0];
    return child;
  }

  removeChild(child: FakeNode): FakeNode {
    const index = this.childNodes.indexOf(child);
    if (index >= 0) this.childNodes.splice(index, 1);
    child.parentNode = null;
    this.firstChild = this.childNodes[0] || null;
    return child;
  }

  setAttribute(key: string, value: string): void {
    this.attributes[key] = value;
  }

  addEventListener(): void {}
  removeEventListener(): void {}

  get textContent(): string {
    return this.childNodes.map((child) => child.textContent).join("");
  }

  set textContent(value: string) {
    this.childNodes.length = 0;
    this.firstChild = null;
    if (value !== "") this.appendChild(new FakeText(value));
  }
}

type FakeNode = FakeElement | FakeText;

type FakeDocument = {
  nodeType: number;
  nodeName: string;
  documentElement: FakeElement;
  body: FakeElement;
  defaultView: unknown;
  HTMLIFrameElement: unknown;
  activeElement: unknown;
  createElement(name: string): FakeElement;
  createTextNode(text: string): FakeText;
  createComment(text: string): FakeText;
  addEventListener(): void;
  removeEventListener(): void;
  querySelectorAll(): unknown[];
};

function installDom(): void {
  const fakeWindow = {
    document: null as unknown as FakeDocument,
    addEventListener() {},
    removeEventListener() {},
    navigator: { userAgent: "node" },
    location: { protocol: "http:" },
    HTMLIFrameElement: class {},
    setTimeout: (callback: () => void, delay?: number) =>
      globalThis.setTimeout(callback, delay),
    clearTimeout: (timer?: number) => globalThis.clearTimeout(timer),
  };
  const fakeDocument: FakeDocument = {
    nodeType: 9,
    nodeName: "#document",
    documentElement: new FakeElement("html"),
    body: new FakeElement("body"),
    defaultView: fakeWindow,
    HTMLIFrameElement: class {},
    activeElement: null,
    createElement: (name) => new FakeElement(name),
    createTextNode: (text) => new FakeText(text),
    createComment: (text) => new FakeText(text),
    addEventListener() {},
    removeEventListener() {},
    querySelectorAll: () => [],
  };
  fakeWindow.document = fakeDocument;

  Object.defineProperty(globalThis, "IS_REACT_ACT_ENVIRONMENT", {
    value: true,
    configurable: true,
  });
  Object.defineProperty(globalThis, "document", {
    value: fakeDocument,
    configurable: true,
  });
  Object.defineProperty(globalThis, "window", {
    value: fakeWindow,
    configurable: true,
  });
  Object.defineProperty(globalThis, "navigator", {
    value: fakeWindow.navigator,
    configurable: true,
  });
  Object.defineProperty(globalThis, "HTMLElement", {
    value: FakeElement,
    configurable: true,
  });
  Object.defineProperty(globalThis, "Element", {
    value: FakeElement,
    configurable: true,
  });
  Object.defineProperty(globalThis, "Node", {
    value: FakeElement,
    configurable: true,
  });
  Object.defineProperty(globalThis, "MutationObserver", {
    value: class {
      observe() {}
      disconnect() {}
    },
    configurable: true,
  });
  Object.defineProperty(globalThis, "requestAnimationFrame", {
    value: (callback: () => void) => setTimeout(callback, 0),
    configurable: true,
  });
  Object.defineProperty(globalThis, "cancelAnimationFrame", {
    value: clearTimeout,
    configurable: true,
  });
}

function renderHook<T>(useHook: () => T) {
  const result = { current: undefined as T };
  const container = document.createElement("div");
  const root = createRoot(container as unknown as Element);

  function Probe() {
    result.current = useHook();
    return null;
  }

  return {
    result,
    async render() {
      await act(async () => {
        root.render(React.createElement(Probe));
      });
    },
    async unmount() {
      await act(async () => root.unmount());
    },
  };
}

const reportFile = {
  name: "report.md",
  relativePath: "report.md",
  previewUrl: "https://example.com/report.md",
  downloadUrl: "https://example.com/report.md",
  size: 12,
  directory: false,
  modifiedAt: 1,
};

const liveFile = {
  name: "live.md",
  relativePath: "live.md",
  previewUrl: "https://example.com/live.md",
  downloadUrl: "https://example.com/live.md",
  size: 8,
  directory: false,
  modifiedAt: 2,
};

describe("useSessionWorkspaceFiles", () => {
  beforeEach(() => {
    installDom();
    vi.clearAllMocks();
    statWorkspaceFile.mockResolvedValue(liveFile);
    listWorkspaceFiles.mockResolvedValue({
      files: [reportFile],
      truncated: false,
      total: 1,
    });
  });

  it("只暴露当前会话的可见文件，并在无内容时跳过 ensure", async () => {
    const props = {
      currentSessionId: "session-a",
      hasContent: true,
    };
    const root = renderHook(() => useSessionWorkspaceFiles(props));
    await root.render();

    const stableLoad = root.result.current.loadSessionWorkspaceFiles;
    expect(root.result.current.visibleSessionWorkspaceFilesLoaded).toBe(false);
    await act(async () => {
      await root.result.current.loadSessionWorkspaceFiles("session-a");
    });

    expect(
      root.result.current.visibleSessionWorkspaceFiles.map((file) => file.name)
    ).toEqual(["report.md"]);
    expect(root.result.current.visibleSessionWorkspaceFilesLoaded).toBe(true);

    props.currentSessionId = "session-b";
    props.hasContent = false;
    await root.render();

    expect(root.result.current.loadSessionWorkspaceFiles).toBe(stableLoad);
    expect(root.result.current.visibleSessionWorkspaceFiles).toEqual([]);
    // 新会话还没拿到清单：loaded=false，侧栏应退回会话产物兜底。
    expect(root.result.current.visibleSessionWorkspaceFilesLoaded).toBe(false);
    await act(async () => {
      await expect(
        root.result.current.ensureCurrentSessionWorkspaceFiles()
      ).resolves.toEqual([]);
    });
    expect(listWorkspaceFiles).toHaveBeenCalledTimes(1);

    await root.unmount();
  });

  it("syncSessionWorkspaceFiles 强制重读清单，不受缓存命中影响", async () => {
    const root = renderHook(() =>
      useSessionWorkspaceFiles({
        currentSessionId: "session-a",
        hasContent: true,
      })
    );
    await root.render();

    await act(async () => {
      await root.result.current.loadSessionWorkspaceFiles("session-a");
    });
    expect(listWorkspaceFiles).toHaveBeenCalledTimes(1);

    listWorkspaceFiles.mockResolvedValueOnce({
      files: [reportFile, liveFile],
      truncated: false,
      total: 2,
    });
    await act(async () => {
      root.result.current.syncSessionWorkspaceFiles("session-a");
      await new Promise((resolve) => setTimeout(resolve, 0));
    });

    expect(listWorkspaceFiles).toHaveBeenCalledTimes(2);
    expect(
      root.result.current.visibleSessionWorkspaceFiles.map((file) => file.name)
    ).toEqual(["report.md", "live.md"]);

    await root.unmount();
  });

  it("workspace.watch 缺 changedPath 时重读整份清单", async () => {
    const root = renderHook(() =>
      useSessionWorkspaceFiles({
        currentSessionId: "session-a",
        hasContent: true,
      })
    );
    await root.render();

    await act(async () => {
      await root.result.current.loadSessionWorkspaceFiles("session-a");
    });
    listWorkspaceFiles.mockResolvedValueOnce({
      files: [reportFile, liveFile],
      truncated: false,
      total: 2,
    });
    await act(async () => {
      emitSessionNotice("session-a", {
        kind: "workspace.watch",
        payload: {
          kind: "workspace.watch",
          source: "watcher",
          sessionId: "session-a",
          dirPath: "",
          eventType: "changed",
        },
      });
    });

    expect(
      root.result.current.visibleSessionWorkspaceFiles
        .map((file) => file.name)
        .sort()
    ).toEqual(["report.md"]);

    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 180));
    });

    expect(listWorkspaceFiles).toHaveBeenCalledTimes(2);
    expect(
      root.result.current.visibleSessionWorkspaceFiles
        .map((file) => file.name)
        .sort()
    ).toEqual(["live.md", "report.md"]);

    await root.unmount();
  });

  it("workspace.watch 带 changedPath 时只 stat 受影响文件", async () => {
    const root = renderHook(() =>
      useSessionWorkspaceFiles({
        currentSessionId: "session-a",
        hasContent: true,
      })
    );
    await root.render();

    await act(async () => {
      await root.result.current.loadSessionWorkspaceFiles("session-a");
    });
    statWorkspaceFile.mockResolvedValueOnce({
      ...liveFile,
      version: "v-live-2",
      modifiedAt: 2,
    });

    await act(async () => {
      emitSessionNotice("session-a", {
        kind: "workspace.watch",
        payload: {
          kind: "workspace.watch",
          source: "watcher",
          sessionId: "session-a",
          dirPath: "",
          changedPath: "live.md",
          eventType: "changed",
        },
      });
    });
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 180));
    });

    expect(statWorkspaceFile).toHaveBeenCalledWith("session-a", "live.md");
    expect(listWorkspaceFiles).toHaveBeenCalledTimes(1);
    expect(
      root.result.current.visibleSessionWorkspaceFiles
        .map((file) => file.name)
        .sort()
    ).toEqual(["live.md", "report.md"]);

    await root.unmount();
  });

  it("invalidated 通知重读整份清单，而不是只 stat 单文件", async () => {
    const root = renderHook(() =>
      useSessionWorkspaceFiles({
        currentSessionId: "session-a",
        hasContent: true,
      })
    );
    await root.render();

    await act(async () => {
      await root.result.current.loadSessionWorkspaceFiles("session-a");
    });
    listWorkspaceFiles.mockResolvedValueOnce({
      files: [reportFile, liveFile],
      truncated: false,
      total: 2,
    });

    await act(async () => {
      emitSessionNotice("session-a", {
        kind: "workspace.watch",
        payload: {
          kind: "workspace.watch",
          source: "watcher",
          sessionId: "session-a",
          dirPath: "reports",
          eventType: "invalidated",
          invalidated: true,
        },
      });
    });
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 180));
    });

    expect(statWorkspaceFile).not.toHaveBeenCalled();
    expect(listWorkspaceFiles).toHaveBeenCalledTimes(2);

    await root.unmount();
  });

  it("stat 失败时回退整树重读，而不是把文件当成已删除", async () => {
    const root = renderHook(() =>
      useSessionWorkspaceFiles({
        currentSessionId: "session-a",
        hasContent: true,
      })
    );
    await root.render();

    await act(async () => {
      await root.result.current.loadSessionWorkspaceFiles("session-a");
    });
    statWorkspaceFile.mockRejectedValueOnce(new Error("network down"));
    listWorkspaceFiles.mockResolvedValueOnce({
      files: [reportFile, liveFile],
      truncated: false,
      total: 2,
    });

    await act(async () => {
      emitSessionNotice("session-a", {
        kind: "workspace.watch",
        payload: {
          kind: "workspace.watch",
          source: "watcher",
          sessionId: "session-a",
          dirPath: "",
          changedPath: "live.md",
          eventType: "changed",
        },
      });
    });
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 320));
    });

    expect(statWorkspaceFile).toHaveBeenCalledWith("session-a", "live.md");
    expect(listWorkspaceFiles).toHaveBeenCalledTimes(2);
    expect(
      root.result.current.visibleSessionWorkspaceFiles.map((file) => file.name)
    ).toContain("live.md");

    await root.unmount();
  });
});
