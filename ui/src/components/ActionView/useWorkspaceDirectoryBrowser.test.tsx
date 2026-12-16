import React, { act } from "react";
import { createRoot } from "react-dom/client";
import { beforeEach, describe, expect, it, vi } from "vitest";

import { emitSessionNotice } from "@/conversation/data/sessionNoticeBus";
import { emitSessionSnapshot } from "@/conversation/data/sessionSnapshotBus";
import { useWorkspaceDirectoryBrowser } from "./useWorkspaceDirectoryBrowser";

const listWorkspaceFiles = vi.hoisted(() => vi.fn());
const statWorkspaceFile = vi.hoisted(() => vi.fn());
const watchWorkspaceDirectory = vi.hoisted(() => vi.fn());
const unwatchWorkspaceDirectory = vi.hoisted(() => vi.fn());

vi.mock("@/services/agentWorkspace", () => ({
  agentWorkspaceApi: {
    listFiles: listWorkspaceFiles,
    statFile: statWorkspaceFile,
    watchDirectory: watchWorkspaceDirectory,
    unwatchDirectory: unwatchWorkspaceDirectory,
  },
  toChatWorkspaceFile: (entry: {
    relativePath: string;
    name: string;
    size: number;
    previewUrl?: string;
  }) => ({
    name: entry.name,
    type: entry.name.split(".").pop() || "",
    size: entry.size,
    url: entry.previewUrl || "",
    previewUrl: entry.previewUrl || "",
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
    async flush() {
      await act(async () => {
        await new Promise((resolve) => setTimeout(resolve, 0));
      });
    },
    async unmount() {
      await act(async () => root.unmount());
    },
  };
}

const fileEntry = (relativePath: string, name: string) => ({
  relativePath,
  name,
  directory: false,
  size: 12,
  modifiedAt: 2,
  previewUrl: `https://files.test/${relativePath}`,
});

describe("useWorkspaceDirectoryBrowser", () => {
  beforeEach(() => {
    installDom();
    vi.clearAllMocks();
    listWorkspaceFiles.mockImplementation(
      async (_sessionId: string, params: { path?: string }) => {
        if (!params?.path) {
          return {
            files: [
              {
                relativePath: "notes",
                name: "notes",
                directory: true,
                size: 0,
                modifiedAt: 1,
              },
              fileEntry("root.txt", "root.txt"),
            ],
            truncated: false,
            total: 2,
          };
        }
        if (params.path === "notes") {
          return {
            files: [fileEntry("notes/report.md", "report.md")],
            truncated: false,
            total: 1,
          };
        }
        return { files: [], truncated: false, total: 0 };
      }
    );
    statWorkspaceFile.mockResolvedValue({
      ...fileEntry("notes/report.md", "report.md"),
      size: 24,
    });
    watchWorkspaceDirectory.mockImplementation(
      async (sessionId: string, params: { path?: string }) => ({
        watchId: `watch-${params?.path || "root"}`,
        rootSessionId: sessionId,
        dirPath: params?.path || "",
        recursive: false,
      })
    );
    unwatchWorkspaceDirectory.mockResolvedValue(undefined);
  });

  it("打开时才加载根层，展开目录只请求该目录一层并复用缓存", async () => {
    const root = renderHook(() =>
      useWorkspaceDirectoryBrowser({
        sessionId: "session-a",
        enabled: true,
      })
    );
    await root.render();
    await root.flush();

    expect(listWorkspaceFiles).toHaveBeenCalledTimes(1);
    expect(listWorkspaceFiles.mock.calls[0]?.[0]).toBe("session-a");
    expect(listWorkspaceFiles.mock.calls[0]?.[1]).toEqual(
      expect.objectContaining({
        maxDepth: 1,
        includeDirectories: true,
        limit: 500,
      })
    );
    expect(root.result.current.rootLoaded).toBe(true);
    expect(root.result.current.nodes[0]?.kind).toBe("dir");
    if (root.result.current.nodes[0]?.kind === "dir") {
      expect(root.result.current.nodes[0].children).toEqual([]);
    }

    await act(async () => {
      await root.result.current.ensureDirectory("notes");
    });
    await root.flush();

    expect(listWorkspaceFiles).toHaveBeenCalledTimes(2);
    expect(listWorkspaceFiles.mock.calls[1]?.[1]).toEqual(
      expect.objectContaining({ path: "notes" })
    );
    const notes = root.result.current.nodes[0];
    expect(notes?.kind).toBe("dir");
    if (notes?.kind === "dir") {
      expect(notes.children.map((child) => child.name)).toEqual([
        "report.md",
      ]);
    }

    await act(async () => {
      await root.result.current.ensureDirectory("notes");
    });
    expect(listWorkspaceFiles).toHaveBeenCalledTimes(2);
    await root.unmount();
  });

  it("workspace.watch 只刷新变化目录这一层，不扫描整棵树", async () => {
    const root = renderHook(() =>
      useWorkspaceDirectoryBrowser({
        sessionId: "session-a",
        enabled: true,
      })
    );
    await root.render();
    await root.flush();
    await act(async () => {
      root.result.current.toggleDirectory("notes", true);
    });
    await root.flush();
    await root.flush();
    listWorkspaceFiles.mockClear();
    listWorkspaceFiles.mockResolvedValueOnce({
      files: [{ ...fileEntry("notes/report.md", "report.md"), size: 24 }],
      truncated: false,
      total: 1,
    });

    await act(async () => {
      emitSessionNotice("session-a", {
        kind: "workspace.watch",
        payload: {
          kind: "workspace.watch",
          source: "watcher",
          sessionId: "session-a",
          watchId: "watch-notes",
          dirPath: "notes",
          changedPath: "notes/report.md",
          eventType: "changed",
        },
      });
      await new Promise((resolve) => setTimeout(resolve, 360));
    });
    await root.flush();

    expect(listWorkspaceFiles).toHaveBeenCalledWith(
      "session-a",
      expect.objectContaining({ path: "notes" })
    );
    expect(statWorkspaceFile).not.toHaveBeenCalled();
    const notes = root.result.current.nodes[0];
    if (notes?.kind === "dir") {
      const report = notes.children.find(
        (child) => child.kind === "file" && child.name === "report.md"
      );
      expect(report?.kind === "file" ? report.file.size : 0).toBe(24);
    }
    await root.unmount();
  });

  it("enabled 为 false 时不请求，切换会话后清空旧目录", async () => {
    const props = { sessionId: "session-a", enabled: false };
    const root = renderHook(() =>
      useWorkspaceDirectoryBrowser(props)
    );
    await root.render();
    await root.flush();
    expect(listWorkspaceFiles).not.toHaveBeenCalled();

    props.enabled = true;
    await root.render();
    await root.flush();
    expect(listWorkspaceFiles).toHaveBeenCalledTimes(1);

    props.sessionId = "session-b";
    await root.render();
    await root.flush();
    expect(listWorkspaceFiles).toHaveBeenLastCalledWith(
      "session-b",
      expect.objectContaining({ maxDepth: 1, includeDirectories: true })
    );
    await root.unmount();
  });

  it("展开目录时注册 watcher，折叠和卸载时释放", async () => {
    const root = renderHook(() =>
      useWorkspaceDirectoryBrowser({
        sessionId: "session-a",
        enabled: true,
      })
    );
    await root.render();
    await root.flush();
    expect(watchWorkspaceDirectory).toHaveBeenCalledWith(
      "session-a",
      expect.objectContaining({ path: undefined, recursive: false })
    );

    await act(async () => {
      root.result.current.toggleDirectory("notes", true);
    });
    await root.flush();
    expect(watchWorkspaceDirectory).toHaveBeenCalledWith(
      "session-a",
      expect.objectContaining({ path: "notes", recursive: false })
    );

    await act(async () => {
      root.result.current.toggleDirectory("notes", false);
    });
    await root.flush();
    expect(unwatchWorkspaceDirectory).toHaveBeenCalledWith("watch-notes");

    await root.unmount();
    expect(unwatchWorkspaceDirectory).toHaveBeenCalledWith("watch-root");
  });

  it("会话快照到达时重新对齐 watcher 并刷新根目录", async () => {
    const root = renderHook(() =>
      useWorkspaceDirectoryBrowser({
        sessionId: "session-a",
        enabled: true,
      })
    );
    await root.render();
    await root.flush();
    listWorkspaceFiles.mockClear();
    watchWorkspaceDirectory.mockClear();

    await act(async () => {
      emitSessionSnapshot("session-a");
      await new Promise((resolve) => setTimeout(resolve, 0));
    });
    await root.flush();

    expect(listWorkspaceFiles).toHaveBeenCalledWith(
      "session-a",
      expect.objectContaining({ maxDepth: 1, includeDirectories: true })
    );
    expect(watchWorkspaceDirectory).toHaveBeenCalledWith(
      "session-a",
      expect.objectContaining({ path: undefined, recursive: false })
    );
    await root.unmount();
  });
});
