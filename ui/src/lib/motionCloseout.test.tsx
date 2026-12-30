// @vitest-environment jsdom
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { Switch } from "../components/ui/switch";
import SignalRiver from "../pages/Hotspot/Public/StaticPages/SignalRiver";
import { focusFirstInvalidField } from "./formGovernance";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT =
  true;

const read = (rel: string) =>
  readFileSync(resolve(import.meta.dirname, rel), "utf8");
const motionCss = read("../styles/motion-utilities.css");
const composerFooter = read(
  "../components/GeneralInput/ComposerFooter.tsx"
);

describe("动效集成收口 CSS", () => {
  it("switch 按压只拉长 width，不再写 transform translateX", () => {
    expect(motionCss).not.toMatch(
      /\.cute-switch[^{]*\{[^}]*transform:\s*translateX/
    );
    expect(motionCss).toContain("width: 28px");
    expect(motionCss).toContain("width: 16px");
  });

  it("switch thumb 不再需要 [transform:none]! 中和", () => {
    const html = renderToStaticMarkup(<Switch checked aria-label="开关" />);
    expect(html).not.toContain("[transform:none]!");
    expect(html).toContain("transition-[translate,width]");
  });

  it("reduced spinner 冲突规则已删，非 reduced 旋转保留", () => {
    expect(motionCss).not.toMatch(
      /@media \(prefers-reduced-motion: reduce\) \{[^}]*\.cute-spinner/
    );
    expect(motionCss).toContain(
      "cute-spin var(--loop-spin) linear infinite"
    );
  });

  it("cute-approval-enter 定义已删（无引用）", () => {
    expect(motionCss).not.toContain("cute-approval-enter");
    expect(motionCss).not.toContain("cuteApprovalEnter");
  });

  it("stage-fade 与 status-shine 同挂时实色淡入、去扫光", () => {
    const block = motionCss.match(
      /\.cute-stage-fade\.cute-status-shine \{([^}]*)\}/
    );
    expect(block).not.toBeNull();
    expect(block?.[1]).toContain("color: inherit");
    expect(block?.[1]).toContain("background-image: none");
    expect(block?.[1]).toContain("animation: cuteStageFade");
  });

  it("ComposerFooter 停止方块 transition 声明真实 scale 属性", () => {
    expect(composerFooter).toContain(
      "transition-[opacity,scale] duration-[var(--duration-fast)]"
    );
  });
});

describe("formGovernance smooth 收口", () => {
  const stubReduced = (reduced: boolean) => {
    vi.stubGlobal(
      "matchMedia",
      vi.fn((query: string) => ({
        matches: query.includes("reduce") ? reduced : false,
        media: query,
        addEventListener: vi.fn(),
        removeEventListener: vi.fn(),
      }))
    );
  };

  const runFocus = () => {
    const root = document.createElement("div");
    const field = document.createElement("input");
    field.setAttribute("aria-invalid", "true");
    const scrollIntoView = vi.fn();
    field.scrollIntoView = scrollIntoView;
    root.appendChild(field);
    document.body.appendChild(root);
    expect(focusFirstInvalidField(root)).toBe(true);
    return scrollIntoView;
  };

  beforeEach(() => {
    vi.stubGlobal("requestAnimationFrame", (cb: FrameRequestCallback) => {
      cb(0);
      return 1;
    });
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    document.body.innerHTML = "";
  });

  it("reduced 时瞬时滚动（auto），不 smooth", () => {
    stubReduced(true);
    expect(runFocus()).toHaveBeenCalledWith({
      block: "center",
      behavior: "auto",
    });
  });

  it("正常时保留 smooth", () => {
    stubReduced(false);
    expect(runFocus()).toHaveBeenCalledWith({
      block: "center",
      behavior: "smooth",
    });
  });
});

describe("SignalRiver 轮播收口", () => {
  let reduced = false;
  let ioCallback: IntersectionObserverCallback | null = null;
  let container: HTMLDivElement;
  let root: Root;

  const latest = [
    { id: "1", title: "第一条推荐", source: "源一" },
    { id: "2", title: "第二条推荐", source: "源二" },
    { id: "3", title: "第三条推荐", source: "源三" },
  ];

  const renderRiver = () => {
    act(() => {
      root.render(<SignalRiver sourceNames={[]} latest={latest} />);
    });
  };

  const setIntersecting = (visible: boolean) => {
    act(() => {
      ioCallback?.(
        [{ isIntersecting: visible } as IntersectionObserverEntry],
        {} as IntersectionObserver
      );
    });
  };

  const setHidden = (hidden: boolean) => {
    Object.defineProperty(document, "hidden", {
      value: hidden,
      configurable: true,
    });
    act(() => {
      document.dispatchEvent(new Event("visibilitychange"));
    });
  };

  beforeEach(() => {
    reduced = false;
    ioCallback = null;
    container = document.createElement("div");
    document.body.appendChild(container);
    root = createRoot(container);
    vi.useFakeTimers();
    window.matchMedia = ((query: string) => ({
      get matches() {
        return query.includes("reduce") ? reduced : false;
      },
      media: query,
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
    })) as unknown as typeof window.matchMedia;
    vi.stubGlobal(
      "IntersectionObserver",
      class {
        constructor(cb: IntersectionObserverCallback) {
          ioCallback = cb;
        }
        observe() {}
        disconnect() {}
        unobserve() {}
      }
    );
    vi.stubGlobal(
      "ResizeObserver",
      class {
        observe() {}
        disconnect() {}
        unobserve() {}
      }
    );
    vi.spyOn(HTMLCanvasElement.prototype, "getContext").mockReturnValue(
      null
    );
  });

  afterEach(() => {
    act(() => root.unmount());
    container.remove();
    setHidden(false);
    vi.useRealTimers();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it("正常可见时每 2.8s 轮播", () => {
    renderRiver();
    expect(container.textContent).toContain("第一条推荐");
    act(() => vi.advanceTimersByTime(2800));
    expect(container.textContent).toContain("第二条推荐");
  });

  it("reduced 时固定第一条，不轮播", () => {
    reduced = true;
    renderRiver();
    act(() => vi.advanceTimersByTime(11200));
    expect(container.textContent).toContain("第一条推荐");
    expect(container.textContent).not.toContain("第二条推荐");
  });

  it("离屏停轮播，回来不追播", () => {
    renderRiver();
    setIntersecting(false);
    act(() => vi.advanceTimersByTime(5600));
    expect(container.textContent).toContain("第一条推荐");
    setIntersecting(true);
    act(() => vi.advanceTimersByTime(2799));
    expect(container.textContent).toContain("第一条推荐");
    act(() => vi.advanceTimersByTime(1));
    expect(container.textContent).toContain("第二条推荐");
  });

  it("后台停轮播，回前台不追播", () => {
    renderRiver();
    setHidden(true);
    act(() => vi.advanceTimersByTime(5600));
    expect(container.textContent).toContain("第一条推荐");
    setHidden(false);
    act(() => vi.advanceTimersByTime(2799));
    expect(container.textContent).toContain("第一条推荐");
    act(() => vi.advanceTimersByTime(1));
    expect(container.textContent).toContain("第二条推荐");
  });
});
