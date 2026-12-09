import React, { act } from "react";
import { createRoot } from "react-dom/client";
import { beforeEach, describe, expect, it, vi } from "vitest";

import type { ConversationSessionItem } from "@/services/agentConversation";

import { useFeaturedAdmin } from "./useFeaturedAdmin";

const apiMocks = vi.hoisted(() => ({
  listHome: vi.fn(),
  queryList: vi.fn(),
  create: vi.fn(),
  update: vi.fn(),
  online: vi.fn(),
  offline: vi.fn(),
}));

vi.mock("@/services/featuredConversation", () => ({
  featuredConversationApi: {
    listHome: apiMocks.listHome,
  },
}));

vi.mock("@/services/featuredConversationAdmin", () => ({
  featuredConversationAdminApi: {
    queryList: apiMocks.queryList,
    create: apiMocks.create,
    update: apiMocks.update,
    online: apiMocks.online,
    offline: apiMocks.offline,
  },
}));

vi.mock("sonner", () => ({
  toast: {
    error: vi.fn(),
    success: vi.fn(),
  },
}));

const session: ConversationSessionItem = {
  sessionId: "session-001",
  title: "调研会话",
  status: "SUCCESS",
  latestQueryText: "请整理一份总结",
  runCount: 3,
  finishedRunCount: 3,
  failedRunCount: 0,
  startedAt: "2026-07-06T10:00:00",
  lastActiveAt: "2026-07-06T11:00:00",
};

const record = {
  featuredId: "featured-session-001",
  sessionId: "session-001",
  title: "精品调研案例",
  summary: "适合公开展示",
  tags: ["调研"],
  sortOrder: 100,
  status: "OFFLINE",
};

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

describe("useFeaturedAdmin", () => {
  beforeEach(() => {
    installDom();
    vi.clearAllMocks();
    apiMocks.listHome.mockResolvedValue([]);
    apiMocks.queryList.mockResolvedValue({ total: 0, list: [] });
    apiMocks.create.mockResolvedValue(true);
    apiMocks.update.mockResolvedValue(true);
    apiMocks.online.mockResolvedValue(true);
    apiMocks.offline.mockResolvedValue(true);
  });

  it("没有操作人提示时回退到当前表单操作人", async () => {
    const root = renderHook(() => useFeaturedAdmin());
    await root.render();

    await act(async () => {
      root.result.current.handleFeaturedAdminFormChange({
        operator: "manual-operator",
      });
    });
    await act(async () => {
      root.result.current.handleOpenFeaturedAdmin(session);
    });

    expect(root.result.current.featuredAdminDialogOpen).toBe(true);
    expect(root.result.current.featuredAdminForm.operator).toBe(
      "manual-operator"
    );

    await root.unmount();
  });

  it("保存草稿后重新加载精品卡片", async () => {
    apiMocks.queryList
      .mockResolvedValueOnce({ total: 0, list: [] })
      .mockResolvedValueOnce({ total: 1, list: [record] });

    const root = renderHook(() => useFeaturedAdmin("alice"));
    await root.render();

    await act(async () => {
      root.result.current.handleOpenFeaturedAdmin(session);
    });
    await act(async () => {
      await root.result.current.handleSaveFeaturedDraft(false);
    });

    expect(root.result.current.featuredAdminForm.operator).toBe("alice");
    expect(apiMocks.create).toHaveBeenCalledTimes(1);
    expect(apiMocks.listHome).toHaveBeenCalledTimes(2);

    await root.unmount();
  });
});
