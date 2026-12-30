// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { Spinner, SpinningIcon } from "./spinner";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT =
  true;

type FakeAnimation = {
  cancel: ReturnType<typeof vi.fn>;
  currentTime: number;
  keyframes: Keyframe[];
  options: KeyframeAnimationOptions;
};

let reduced = false;
let reduceListeners: Array<() => void> = [];
let animations: FakeAnimation[] = [];
let container: HTMLDivElement;
let root: Root;

function setReduced(next: boolean) {
  reduced = next;
  act(() => {
    for (const listener of [...reduceListeners]) listener();
  });
}

beforeEach(() => {
  reduced = false;
  reduceListeners = [];
  animations = [];
  window.matchMedia = ((query: string) => ({
    get matches() { return query.includes("reduce") ? reduced : false; },
    media: query,
    addEventListener: (_: string, cb: () => void) => {
      reduceListeners.push(cb);
    },
    removeEventListener: (_: string, cb: () => void) => {
      reduceListeners = reduceListeners.filter((l) => l !== cb);
    },
  })) as typeof window.matchMedia;
  Element.prototype.animate = function (
    keyframes: Keyframe[],
    options: KeyframeAnimationOptions
  ) {
    const animation: FakeAnimation = {
      cancel: vi.fn(),
      currentTime: 0,
      keyframes,
      options,
    };
    animations.push(animation);
    return animation as unknown as Animation;
  } as typeof Element.prototype.animate;
  container = document.createElement("div");
  document.body.appendChild(container);
  root = createRoot(container);
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
  vi.restoreAllMocks();
});

describe("Spinner", () => {
  it("is aria-hidden by default for inline use", () => {
    const html = renderToStaticMarkup(<Spinner className="size-6 text-action" />);
    expect(html).toContain('data-slot="spinner"');
    expect(html).toContain('aria-hidden="true"');
    expect(html).toContain("animate-spin");
    expect(html).toContain("size-6");
    expect(html).not.toContain("size-4");
  });

  it("announces as status when given an aria-label", () => {
    const html = renderToStaticMarkup(<Spinner aria-label="Loading" />);
    expect(html).toContain('role="status"');
    expect(html).toContain('aria-label="Loading"');
    expect(html).toContain('aria-busy="true"');
    expect(html).not.toContain("aria-hidden");
  });

  it("reduced 下停转：静态图标保留语义，不挂旋转动画类", () => {
    reduced = true;
    act(() => {
      root.render(<Spinner aria-label="正在加载" />);
    });
    const svg = container.querySelector('[data-slot="spinner"]');
    expect(svg?.getAttribute("role")).toBe("status");
    expect(svg?.getAttribute("aria-busy")).toBe("true");
    expect(svg?.getAttribute("class")).not.toContain("animate-spin");
    expect(svg?.getAttribute("class")).not.toContain("cute-spinner");
    setReduced(false);
    expect(
      container.querySelector('[data-slot="spinner"]')?.getAttribute("class")
    ).toContain("animate-spin");
    setReduced(true);
    expect(
      container.querySelector('[data-slot="spinner"]')?.getAttribute("class")
    ).not.toContain("animate-spin");
  });
});

describe("SpinningIcon 单动画句柄", () => {
  const renderIcon = (spinning: boolean, label?: string) => {
    act(() => {
      root.render(
        <SpinningIcon spinning={spinning} label={label}>
          <span>↻</span>
        </SpinningIcon>
      );
    });
  };

  it("刷新→停止回正→再刷新：回正句柄也被取消，同一时刻至多一个动画", () => {
    renderIcon(true);
    expect(animations).toHaveLength(1);
    expect(animations[0].options.iterations).toBe(Number.POSITIVE_INFINITY);
    animations[0].currentTime = 250;

    renderIcon(false);
    expect(animations[0].cancel).toHaveBeenCalledTimes(1);
    expect(animations).toHaveLength(2);
    expect(animations[1].keyframes[0].transform).toBe("rotate(90deg)");
    expect(animations[1].keyframes[1].transform).toBe("rotate(360deg)");
    animations[1].currentTime = Number(animations[1].options.duration) / 2;

    renderIcon(true);
    expect(animations[1].cancel).toHaveBeenCalledTimes(1);
    expect(animations).toHaveLength(3);
    expect(animations[2].keyframes[0].transform).toBe("rotate(225deg)");

    act(() => root.unmount());
    expect(animations[2].cancel).toHaveBeenCalled();
  });

  it("spinning 途中开启 reduced 立即取消无限动画，关闭后恢复", () => {
    renderIcon(true);
    expect(animations).toHaveLength(1);
    setReduced(true);
    expect(animations[0].cancel).toHaveBeenCalledTimes(1);
    expect(animations).toHaveLength(1);
    setReduced(false);
    expect(animations).toHaveLength(2);
    expect(animations[1].options.iterations).toBe(Number.POSITIVE_INFINITY);
  });

  it("reduced 下停止不播回正；label 给出 status 与 aria-busy", () => {
    renderIcon(true, "正在刷新");
    const el = container.querySelector("[role='status']");
    expect(el?.getAttribute("aria-label")).toBe("正在刷新");
    expect(el?.getAttribute("aria-busy")).toBe("true");
    animations[0].currentTime = 500;
    setReduced(true);
    renderIcon(false, "正在刷新");
    expect(animations).toHaveLength(1);
    expect(
      container.querySelector("[role='status']")?.getAttribute("aria-busy")
    ).toBe("false");
  });

  it("无 label 时保持 aria-hidden（调用方提供可见文案）", () => {
    renderIcon(true);
    expect(container.querySelector("[aria-hidden='true']")).not.toBeNull();
    expect(container.querySelector("[role='status']")).toBeNull();
  });
});
