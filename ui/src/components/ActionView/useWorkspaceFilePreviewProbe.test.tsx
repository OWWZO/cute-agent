import React, { act } from "react";
import { createRoot } from "react-dom/client";
import { beforeEach, describe, expect, it, vi } from "vitest";

import { useWorkspaceFilePreviewProbe } from "./useWorkspaceFilePreviewProbe";

const probeHomeVersion = vi.hoisted(() => vi.fn());

vi.mock("@/services/agentWorkspace", () => ({
  HOME_VERSION_PROBE_INTERVAL_MS: 4000,
  agentWorkspaceApi: {
    probeHomeVersion,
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
    setInterval: (callback: () => void, delay?: number) =>
      globalThis.setInterval(callback, delay),
    clearInterval: (timer?: number) => globalThis.clearInterval(timer),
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

describe("useWorkspaceFilePreviewProbe", () => {
  beforeEach(() => {
    vi.useRealTimers();
    installDom();
    vi.clearAllMocks();
    probeHomeVersion.mockResolvedValue(1);
  });

  it("先拿基线，home_version 变化才触发重载，未变 304 不触发", async () => {
    vi.useFakeTimers({ toFake: ["setInterval", "clearInterval"] });
    const onFileChanged = vi.fn();
    const root = renderHook(() =>
      useWorkspaceFilePreviewProbe({
        sessionId: "session-a",
        relativePath: "reports/summary.md",
        enabled: true,
        onFileChanged,
      })
    );
    await root.render();
    await root.flush();
    expect(probeHomeVersion).toHaveBeenCalledWith("session-a", undefined);
    expect(onFileChanged).not.toHaveBeenCalled();

    // 未变：探针带基线版本，后端 304 -> null。
    probeHomeVersion.mockResolvedValue(null);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(4000);
    });
    expect(probeHomeVersion).toHaveBeenLastCalledWith("session-a", 1);
    expect(onFileChanged).not.toHaveBeenCalled();

    // 子 Agent 改了文件：版本号推进，触发重载。
    probeHomeVersion.mockResolvedValue(2);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(4000);
    });
    expect(onFileChanged).toHaveBeenCalledWith({ invalidated: false });
    await root.unmount();
  });

  it("enabled 为 false 时不探针", async () => {
    const onFileChanged = vi.fn();
    const root = renderHook(() =>
      useWorkspaceFilePreviewProbe({
        sessionId: "session-a",
        relativePath: "reports/summary.md",
        enabled: false,
        onFileChanged,
      })
    );
    await root.render();
    await root.flush();
    expect(probeHomeVersion).not.toHaveBeenCalled();
    await root.unmount();
  });
});
