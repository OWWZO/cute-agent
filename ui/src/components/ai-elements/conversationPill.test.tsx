// @vitest-environment jsdom
import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const ctx = vi.hoisted(() => ({
  isAtBottom: false,
  scrollRef: { current: null as HTMLDivElement | null },
  contentRef: { current: null as HTMLDivElement | null },
  scrollToBottom: vi.fn(),
  stopScroll: vi.fn(),
}));

vi.mock("use-stick-to-bottom", () => ({
  StickToBottom: Object.assign(
    ({ children }: { children?: ReactNode | ((c: typeof ctx) => ReactNode) }) => (
      <div>{typeof children === "function" ? children(ctx) : children}</div>
    ),
    {
      Content: ({ className, children }: { className?: string; children?: ReactNode }) => (
        <div className={className}>{children}</div>
      ),
    }
  ),
  useStickToBottomContext: () => ctx,
}));

import { ConversationContent, ConversationScrollButton } from "./conversation";
import { MANUAL_EXPAND_EVENT } from "@/hooks/usePinScrollOnToggle";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let root: Root | undefined;
let container: HTMLDivElement;
let scroller: HTMLDivElement;
let content: HTMLDivElement;
let scrollHeight = 1000;
let resizeCallback: (() => void) | undefined;
class FakeResizeObserver {
  constructor(cb: () => void) { resizeCallback = cb; }
  observe() {}
  unobserve() {}
  disconnect() {}
}

async function fireResize() {
  await act(async () => { resizeCallback?.(); });
}
function pill() {
  return container.querySelector("button");
}

beforeEach(() => {
  scrollHeight = 1000;
  resizeCallback = undefined;
  ctx.isAtBottom = false;
  ctx.scrollToBottom.mockReset();
  vi.stubGlobal("ResizeObserver", FakeResizeObserver);
  window.matchMedia = vi.fn().mockImplementation((query: string) => ({
    matches: false, media: query,
    addEventListener: vi.fn(), removeEventListener: vi.fn(),
    addListener: vi.fn(), removeListener: vi.fn(), dispatchEvent: vi.fn(),
  }));
  scroller = document.createElement("div");
  content = document.createElement("div");
  Object.defineProperty(scroller, "scrollHeight", { configurable: true, get: () => scrollHeight });
  Object.defineProperty(scroller, "clientHeight", { configurable: true, get: () => 600 });
  scroller.scrollTop = 100;
  ctx.scrollRef.current = scroller;
  ctx.contentRef.current = content;
  container = document.createElement("div");
  document.body.appendChild(container);
  root = createRoot(container);
});
afterEach(async () => {
  await act(async () => root?.unmount());
  container.remove();
  vi.unstubAllGlobals();
});
describe("ConversationScrollButton 文案区分（6.1）", () => {
  it("上翻无新内容显示回到底部，尾部真增长才显示有新消息，触底清除", async () => {
    await act(async () => { root!.render(<ConversationScrollButton />); });
    await fireResize();
    expect(pill()?.textContent).toContain("回到底部");
    expect(pill()?.textContent).not.toContain("有新消息");

    scrollHeight = 1150;
    await fireResize();
    expect(pill()?.textContent).toContain("有新消息");
    expect(pill()?.getAttribute("aria-label")).toBe("有新消息，回到底部");

    ctx.isAtBottom = true;
    await act(async () => { root!.render(<ConversationScrollButton />); });
    expect(pill()?.getAttribute("aria-hidden")).toBe("true");

    ctx.isAtBottom = false;
    await act(async () => { root!.render(<ConversationScrollButton />); });
    await fireResize();
    expect(pill()?.textContent).toContain("回到底部");
    expect(pill()?.textContent).not.toContain("有新消息");
  });

  it("离底手动展开的增长不误报，展开后再增长才报新消息", async () => {
    await act(async () => { root!.render(<ConversationScrollButton />); });
    await fireResize();
    await act(async () => {
      document.dispatchEvent(new CustomEvent(MANUAL_EXPAND_EVENT, {
        detail: { scroller, phase: "start", scrollHeight },
      }));
    });
    scrollHeight = 1400;
    await fireResize();
    await act(async () => {
      document.dispatchEvent(new CustomEvent(MANUAL_EXPAND_EVENT, {
        detail: { scroller, phase: "settled", scrollHeight },
      }));
    });
    expect(pill()?.textContent).toContain("回到底部");
    expect(pill()?.textContent).not.toContain("有新消息");

    scrollHeight = 1550;
    await fireResize();
    expect(pill()?.textContent).toContain("有新消息");
  });

  it("内容区常驻底部安全区，调用方小 padding 不能把它压掉", async () => {
    await act(async () => {
      root!.render(<ConversationContent className="pb-6">正文</ConversationContent>);
    });
    const el = container.firstElementChild as HTMLElement;
    expect(el.className).toContain("pb-16");
    expect(el.className).not.toContain("pb-6");
  });
});