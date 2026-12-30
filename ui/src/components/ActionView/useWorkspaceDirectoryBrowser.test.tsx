import React, { act } from "react";
import { createRoot } from "react-dom/client";
import { beforeEach, describe, expect, it, vi } from "vitest";

import { useWorkspaceDirectoryBrowser } from "./useWorkspaceDirectoryBrowser";

const listDirectoryLayer = vi.hoisted(() => vi.fn());
const probeHomeVersion = vi.hoisted(() => vi.fn());

vi.mock("@/services/agentWorkspace", () => ({
  HOME_VERSION_PROBE_INTERVAL_MS: 4000,
  agentWorkspaceApi: {
    listDirectoryLayer,
    probeHomeVersion,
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
    setInterval: (callback: () => void, delay?: number) =>
      globalThis.setInterval(callback, delay),
    clearInterval: (timer?: number) => globalThis.clearInterval(timer),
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
    vi.useRealTimers();
    installDom();
    vi.clearAllMocks();
    listDirectoryLayer.mockImplementation(
      async (_sessionId: string, path: string) => {
        if (!path) {
          return {
            files: [
              {
                relativePath: "notes",
                name: "notes",
                directory: true,
                size: 0,
                modifiedAt: 1,
                hasChildren: true,
                childCount: 2,
              },
              fileEntry("root.txt", "root.txt"),
            ],
            truncated: false,
            total: 2,
            homeVersion: 1,
          };
        }
        if (path === "notes") {
          return {
            files: [
              {
                relativePath: "notes/inner",
                name: "inner",
                directory: true,
                size: 0,
                modifiedAt: 1,
                hasChildren: true,
                childCount: 1,
              },
              fileEntry("notes/report.md", "report.md"),
            ],
            truncated: false,
            total: 1,
            homeVersion: 1,
          };
        }
        return { files: [], truncated: false, total: 0, homeVersion: 1 };
      }
    );
    probeHomeVersion.mockResolvedValue(null);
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

    expect(listDirectoryLayer).toHaveBeenCalledTimes(1);
    expect(listDirectoryLayer.mock.calls[0]?.[0]).toBe("session-a");
    expect(listDirectoryLayer.mock.calls[0]?.[1]).toBe("");
    expect(listDirectoryLayer.mock.calls[0]?.[2]).toEqual(
      expect.objectContaining({ limit: 500 })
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

    expect(listDirectoryLayer).toHaveBeenCalledTimes(2);
    expect(listDirectoryLayer.mock.calls[1]?.[1]).toBe("notes");
    const notes = root.result.current.nodes[0];
    expect(notes?.kind).toBe("dir");
    if (notes?.kind === "dir") {
      expect(notes.children.map((child) => child.name)).toEqual([
        "inner",
        "report.md",
      ]);
      expect(notes.childCount).toBe(2);
      expect(notes.hasChildren).toBe(true);
    }

    await act(async () => {
      await root.result.current.ensureDirectory("notes");
    });
    expect(listDirectoryLayer).toHaveBeenCalledTimes(2);
    await root.unmount();
  });

  it("探针发现 home_version 变化后重拉根层与展开层（子 Agent 改文件可见）", async () => {
    vi.useFakeTimers({ toFake: ["setInterval", "clearInterval"] });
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
    listDirectoryLayer.mockClear();
    // 子 Agent（未打开其预览）写了文件：版本号 1 -> 2。
    probeHomeVersion.mockResolvedValue(2);
    listDirectoryLayer.mockImplementation(
      async (_sessionId: string, path: string) => {
        if (!path) {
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
              fileEntry("sub-agent.txt", "sub-agent.txt"),
            ],
            truncated: false,
            total: 3,
            homeVersion: 2,
          };
        }
        return {
          files: [{ ...fileEntry("notes/report.md", "report.md"), size: 24 }],
          truncated: false,
          total: 1,
          homeVersion: 2,
        };
      }
    );

    await act(async () => {
      await vi.advanceTimersByTimeAsync(4000);
    });
    await root.flush();

    expect(probeHomeVersion).toHaveBeenCalledWith("session-a", 1);
    // 探针变化只重拉根层 + 已展开层，未展开的 inner 不请求。
    expect(
      listDirectoryLayer.mock.calls.map((call) => call[1]).sort()
    ).toEqual(["", "notes"]);
    expect(
      root.result.current.nodes.map((node) => node.name)
    ).toContain("sub-agent.txt");
    const notes = root.result.current.nodes[0];
    if (notes?.kind === "dir") {
      const report = notes.children.find(
        (child) => child.kind === "file" && child.name === "report.md"
      );
      expect(report?.kind === "file" ? report.file.size : 0).toBe(24);
    }
    await root.unmount();
  });

  it("手动刷新带 knownVersion，未变 304 不重拉展开层", async () => {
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
    listDirectoryLayer.mockClear();
    // 后端 304 时 listDirectoryLayer 返回 null。
    listDirectoryLayer.mockResolvedValueOnce(null);

    await act(async () => {
      await root.result.current.refreshLoadedDirectories();
    });

    expect(listDirectoryLayer).toHaveBeenCalledTimes(1);
    expect(listDirectoryLayer).toHaveBeenCalledWith(
      "session-a",
      "",
      expect.objectContaining({ knownVersion: 1 })
    );
    expect(root.result.current.rootLoaded).toBe(true);
    await root.unmount();
  });

  it("展开集晚到（账号 scope 后恢复）时原样应用并加载展开层", async () => {
    const props: {
      sessionId: string;
      enabled: boolean;
      initialExpandedPaths?: string[];
    } = { sessionId: "session-a", enabled: true, initialExpandedPaths: [] };
    const root = renderHook(() => useWorkspaceDirectoryBrowser(props));
    await root.render();
    await root.flush();
    expect([...root.result.current.expandedPaths]).toEqual([]);

    props.initialExpandedPaths = ["notes"];
    await root.render();
    await root.flush();
    expect([...root.result.current.expandedPaths]).toEqual(["notes"]);
    expect(
      listDirectoryLayer.mock.calls.map((call) => call[1])
    ).toContain("notes");
    const notes = root.result.current.nodes[0];
    expect(notes?.kind).toBe("dir");
    if (notes?.kind === "dir") {
      expect(notes.children.map((child) => child.name)).toContain("report.md");
    }
    await root.unmount();
  });

  it("enabled 为 false 时不请求，切会话复用缓存层且 304 不重拉", async () => {
    const props = { sessionId: "session-a", enabled: false };
    const root = renderHook(() =>
      useWorkspaceDirectoryBrowser(props)
    );
    await root.render();
    await root.flush();
    expect(listDirectoryLayer).not.toHaveBeenCalled();
    expect(probeHomeVersion).not.toHaveBeenCalled();

    props.enabled = true;
    await root.render();
    await root.flush();
    expect(listDirectoryLayer).toHaveBeenCalledTimes(1);

    // 切会话：带 knownVersion 校验一层，未变 304 复用已缓存层。
    listDirectoryLayer.mockClear();
    listDirectoryLayer.mockResolvedValueOnce(null);
    props.sessionId = "session-b";
    await root.render();
    await root.flush();
    expect(listDirectoryLayer).toHaveBeenCalledTimes(1);
    expect(listDirectoryLayer).toHaveBeenCalledWith(
      "session-b",
      "",
      expect.objectContaining({ knownVersion: 1 })
    );
    expect(root.result.current.rootLoaded).toBe(true);
    expect(
      root.result.current.nodes.map((node) => node.name)
    ).toContain("notes");
    await root.unmount();
  });

  it("单层截断带 cursor 分页加载更多", async () => {
    listDirectoryLayer.mockImplementation(
      async (
        _sessionId: string,
        path: string,
        params?: { cursor?: string }
      ) => {
        if (!path && !params?.cursor) {
          return {
            files: [fileEntry("a.txt", "a.txt")],
            truncated: true,
            nextCursor: "cursor-1",
            homeVersion: 1,
          };
        }
        return {
          files: [fileEntry("b.txt", "b.txt")],
          truncated: false,
          nextCursor: null,
          homeVersion: 1,
        };
      }
    );
    const root = renderHook(() =>
      useWorkspaceDirectoryBrowser({ sessionId: "session-a", enabled: true })
    );
    await root.render();
    await root.flush();
    expect(root.result.current.rootTruncated).toBe(true);
    expect(root.result.current.rootNextCursor).toBe("cursor-1");

    await act(async () => {
      await root.result.current.loadMoreDirectory("");
    });
    await root.flush();
    expect(
      root.result.current.nodes.map((node) => node.name).sort()
    ).toEqual(["a.txt", "b.txt"]);
    expect(root.result.current.rootTruncated).toBe(false);
    await root.unmount();
  });

  it("恢复展开层只拉根层与已展开层，切会话换成该会话展开集并上报变更", async () => {
    const onExpandedPathsChange = vi.fn();
    const props = {
      sessionId: "session-a",
      enabled: true,
      initialExpandedPaths: ["notes"],
      onExpandedPathsChange,
    };
    const root = renderHook(() => useWorkspaceDirectoryBrowser(props));
    await root.render();
    await root.flush();

    // 懒加载：根层 + 已展开的 notes，未展开的 notes/inner 不请求。
    expect(
      listDirectoryLayer.mock.calls.map((call) => call[1]).sort()
    ).toEqual(["", "notes"]);
    expect([...root.result.current.expandedPaths]).toEqual(["notes"]);
    const notes = root.result.current.nodes[0];
    expect(notes?.kind).toBe("dir");
    if (notes?.kind === "dir") {
      expect(notes.children.map((child) => child.name)).toContain(
        "report.md"
      );
    }

    await act(async () => {
      root.result.current.toggleDirectory("notes", false);
    });
    expect(onExpandedPathsChange).toHaveBeenLastCalledWith([]);

    // 切会话：展开集换成新会话的，不串上一会话；已缓存层不重拉。
    listDirectoryLayer.mockClear();
    listDirectoryLayer.mockResolvedValue(null);
    props.sessionId = "session-b";
    props.initialExpandedPaths = ["notes", "notes/inner"];
    await root.render();
    await root.flush();
    expect([...root.result.current.expandedPaths].sort()).toEqual([
      "notes",
      "notes/inner",
    ]);
    await root.unmount();
  });

  it("关面板停探针：enabled 关闭后不再探版本", async () => {
    vi.useFakeTimers({ toFake: ["setInterval", "clearInterval"] });
    const props = { sessionId: "session-a", enabled: true };
    const root = renderHook(() => useWorkspaceDirectoryBrowser(props));
    await root.render();
    await root.flush();
    probeHomeVersion.mockClear();

    props.enabled = false;
    await root.render();
    await act(async () => {
      await vi.advanceTimersByTimeAsync(12000);
    });
    expect(probeHomeVersion).not.toHaveBeenCalled();
    await root.unmount();
  });
});
