// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import DeepSearchSourcesDrawer from "./DeepSearchSourcesDrawer";

const jumpUrl = vi.hoisted(() => vi.fn());
vi.mock("@/utils", () => ({
  jumpUrl: (url: string) => jumpUrl(url),
}));

// 动效在 jsdom 里没有意义：motion 退化为普通元素，退出即卸载，
// 断言只看打开/关闭与内容，不等弹簧动画。
vi.mock("motion/react", async () => {
  const React = await import("react");
  const strip = (props: Record<string, unknown>) => {
    const rest = { ...props };
    delete rest.initial;
    delete rest.animate;
    delete rest.exit;
    delete rest.transition;
    return rest;
  };
  return {
    AnimatePresence: ({ children }: { children: React.ReactNode }) => (
      <>{children}</>
    ),
    motion: {
      div: (props: Record<string, unknown>) =>
        React.createElement("div", strip(props)),
      aside: (props: Record<string, unknown>) =>
        React.createElement("aside", strip(props)),
    },
    useReducedMotion: () => false,
  };
});

vi.mock("@/components/ui/tooltip", () => ({
  SimpleTooltip: ({ children }: { children: React.ReactNode }) => <>{children}</>,
}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT =
  true;

const SOURCES = [
  {
    name: "Dreaming: Better memory",
    pageContent: "Improving memory synthesis in ChatGPT",
    url: "https://openai.com/dreaming",
  },
  {
    name: "The components of agent memory",
    pageContent: "Designing memory for AI agents",
    url: "https://anthropic.com/memory",
  },
  {
    name: "Scaling Managed Agents",
    pageContent: "Compaction lets Claude save a summary",
    url: "https://www.anthropic.com/scaling",
  },
];

let container: HTMLDivElement;
let root: Root;

function render(sources = SOURCES) {
  act(() => {
    root.render(<DeepSearchSourcesDrawer sources={sources} />);
  });
}

function entryButton() {
  return document.querySelector<HTMLButtonElement>(
    '[data-testid="deep-search-sources-button"]'
  );
}

function drawer() {
  return document.querySelector('[data-testid="deep-search-sources-drawer"]');
}

beforeEach(() => {
  jumpUrl.mockClear();
  container = document.createElement("div");
  document.body.appendChild(container);
  root = createRoot(container);
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
  document.body.style.overflow = "";
});

describe("DeepSearchSourcesDrawer", () => {
  it("无来源时不渲染入口", () => {
    render([]);
    expect(entryButton()).toBeNull();
  });

  it("入口按钮显示来源数量，点击打开按域名分组的侧边栏", () => {
    render();
    const button = entryButton();
    expect(button).not.toBeNull();
    expect(button?.textContent).toContain("来源 · 3");
    expect(button?.getAttribute("aria-label")).toBe("来源与活动");
    expect(drawer()).toBeNull();

    act(() => button?.click());

    const panel = drawer();
    expect(panel).not.toBeNull();
    expect(panel?.getAttribute("role")).toBe("dialog");
    expect(panel?.getAttribute("aria-label")).toBe("来源");
    expect(panel?.textContent).toContain("引用 · 3");
    // 按域名首次出现顺序分组，www 前缀归一到同一组。
    const text = panel?.textContent ?? "";
    expect(text.indexOf("openai.com")).toBeLessThan(
      text.indexOf("anthropic.com")
    );
    expect(text).toContain("Dreaming: Better memory");
    expect(text).toContain("Improving memory synthesis in ChatGPT");
    // 条目保留全局编号：第三条在 anthropic 组里仍是 3。
    const items = [...(panel?.querySelectorAll("button") ?? [])].filter(
      (el) => el.getAttribute("aria-label") !== "关闭来源"
    );
    expect(items).toHaveLength(3);
    expect(items[2].textContent).toContain("3");
    expect(items[2].textContent).toContain("Scaling Managed Agents");
  });

  it("点击条目用 jumpUrl 打开链接", () => {
    render();
    act(() => entryButton()?.click());
    const items = [...(drawer()?.querySelectorAll("button") ?? [])].filter(
      (el) => el.getAttribute("aria-label") !== "关闭来源"
    );
    act(() => items[1].click());
    expect(jumpUrl).toHaveBeenCalledWith("https://anthropic.com/memory");
  });

  it("Esc 与关闭按钮都能关掉侧边栏", () => {
    render();
    act(() => entryButton()?.click());
    expect(drawer()).not.toBeNull();

    act(() => {
      document.dispatchEvent(
        new KeyboardEvent("keydown", { key: "Escape", bubbles: true })
      );
    });
    expect(drawer()).toBeNull();

    act(() => entryButton()?.click());
    expect(drawer()).not.toBeNull();
    const close = drawer()?.querySelector<HTMLButtonElement>(
      '[aria-label="关闭来源"]'
    );
    act(() => close?.click());
    expect(drawer()).toBeNull();
  });

  it("点击 backdrop 关闭", () => {
    render();
    act(() => entryButton()?.click());
    const backdrop = document.querySelector<HTMLElement>(
      '[data-testid="deep-search-sources-backdrop"]'
    );
    expect(backdrop).not.toBeNull();
    act(() => backdrop?.click());
    expect(drawer()).toBeNull();
  });

  it("不安全 URL 的条目不可点", () => {
    render([
      { name: "evil", pageContent: "", url: "javascript:alert(1)" },
    ]);
    act(() => entryButton()?.click());
    const panel = drawer();
    expect(panel?.textContent).toContain("evil");
    const items = [...(panel?.querySelectorAll("button") ?? [])].filter(
      (el) => el.getAttribute("aria-label") !== "关闭来源"
    );
    expect(items).toHaveLength(0);
  });
});
