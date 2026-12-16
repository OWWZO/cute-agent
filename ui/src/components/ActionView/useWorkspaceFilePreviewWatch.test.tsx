import React, { act } from "react";
import { createRoot } from "react-dom/client";
import { beforeEach, describe, expect, it, vi } from "vitest";

import { emitSessionNotice } from "@/conversation/data/sessionNoticeBus";
import { useWorkspaceFilePreviewWatch } from "./useWorkspaceFilePreviewWatch";

const watchDirectory = vi.hoisted(() => vi.fn());
const unwatchDirectory = vi.hoisted(() => vi.fn());

vi.mock("@/services/agentWorkspace", () => ({
  agentWorkspaceApi: {
    watchDirectory,
    unwatchDirectory,
  },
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

function installDom(): void {
  const fakeWindow = {
    document: null as unknown as Record<string, unknown>,
    addEventListener() {},
    removeEventListener() {},
    navigator: { userAgent: "node" },
    location: { protocol: "http:", origin: "http://localhost" },
    HTMLIFrameElement: class {},
    setTimeout: (callback: () => void, delay?: number) =>
      globalThis.setTimeout(callback, delay),
    clearTimeout: (timer?: number) => globalThis.clearTimeout(timer),
  };
  const fakeDocument = {
    nodeType: 9,
    nodeName: "#document",
    documentElement: new FakeElement("html"),
    body: new FakeElement("body"),
    defaultView: fakeWindow,
    HTMLIFrameElement: class {},
    activeElement: null,
    createElement: (name: string) => new FakeElement(name),
    createTextNode: (text: string) => new FakeText(text),
    createComment: (text: string) => new FakeText(text),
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

describe("useWorkspaceFilePreviewWatch", () => {
  beforeEach(() => {
    installDom();
    vi.clearAllMocks();
    watchDirectory.mockResolvedValue({
      watchId: "watch-preview",
      rootSessionId: "session-a",
      dirPath: "reports",
      recursive: false,
    });
    unwatchDirectory.mockResolvedValue(undefined);
  });

  it("监听文件所在目录，匹配 changedPath 才触发防抖重载", async () => {
    const onFileChanged = vi.fn();
    const root = renderHook(() =>
      useWorkspaceFilePreviewWatch({
        sessionId: "session-a",
        relativePath: "reports/summary.md",
        enabled: true,
        onFileChanged,
      })
    );
    await root.render();
    await root.flush();
    expect(watchDirectory).toHaveBeenCalledWith(
      "session-a",
      expect.objectContaining({ path: "reports", recursive: false })
    );

    await act(async () => {
      emitSessionNotice("session-a", {
        kind: "workspace.watch",
        payload: {
          kind: "workspace.watch",
          source: "watcher",
          watchId: "watch-preview",
          dirPath: "reports",
          changedPath: "reports/other.md",
          eventType: "changed",
        },
      });
    });
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 150));
    });
    expect(onFileChanged).not.toHaveBeenCalled();

    await act(async () => {
      emitSessionNotice("session-a", {
        kind: "workspace.watch",
        payload: {
          kind: "workspace.watch",
          source: "watcher",
          watchId: "watch-preview",
          dirPath: "reports",
          changedPath: "reports/summary.md",
          eventType: "changed",
        },
      });
      await new Promise((resolve) => setTimeout(resolve, 150));
    });
    expect(onFileChanged).toHaveBeenCalledWith({ invalidated: false });

    await root.unmount();
    expect(unwatchDirectory).toHaveBeenCalledWith("watch-preview");
  });

  it("缺少 changedPath 时保守重载，invalidated 透传缺失对账", async () => {
    const onFileChanged = vi.fn();
    const root = renderHook(() =>
      useWorkspaceFilePreviewWatch({
        sessionId: "session-a",
        relativePath: "reports/summary.md",
        enabled: true,
        onFileChanged,
      })
    );
    await root.render();
    await root.flush();

    await act(async () => {
      emitSessionNotice("session-a", {
        kind: "workspace.watch",
        payload: {
          kind: "workspace.watch",
          source: "watcher",
          watchId: "watch-preview",
          dirPath: "reports",
          eventType: "changed",
        },
      });
      await new Promise((resolve) => setTimeout(resolve, 150));
    });
    expect(onFileChanged).toHaveBeenCalledWith({ invalidated: false });

    onFileChanged.mockClear();
    await act(async () => {
      emitSessionNotice("session-a", {
        kind: "workspace.watch",
        payload: {
          kind: "workspace.watch",
          source: "watcher",
          watchId: "watch-preview",
          dirPath: "reports",
          eventType: "invalidated",
          invalidated: true,
        },
      });
      await new Promise((resolve) => setTimeout(resolve, 150));
    });
    expect(onFileChanged).toHaveBeenCalledWith({ invalidated: true });
    await root.unmount();
  });
});
