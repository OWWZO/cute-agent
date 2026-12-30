// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { MoonLoader, type MoonLoaderState } from "./MoonLoader";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT =
  true;

/**
 * 绘制计数回归：终帧画完退出共享调度、reduced 静态不轮询、
 * 主题变化重绘一次、getComputedStyle 不逐帧调用。
 * clearRect 每帧恰好一次，用它计数。
 */
let now = 0;
let draws = 0;
let strokeStyles: string[] = [];
let rafQueue = new Map<number, FrameRequestCallback>();
let rafSeq = 0;
let reduced = false;
let reduceListeners: Array<() => void> = [];
let ioCallback: IntersectionObserverCallback | null = null;
let computedStyleCalls = 0;
let container: HTMLDivElement;
let root: Root;

function pump(t: number) {
  now = t;
  const callbacks = [...rafQueue.values()];
  rafQueue.clear();
  act(() => {
    for (const cb of callbacks) cb(t);
  });
}

function setReduced(next: boolean) {
  reduced = next;
  act(() => {
    for (const listener of [...reduceListeners]) listener();
  });
}

function setVisible(visible: boolean) {
  act(() => {
    ioCallback?.(
      [{ isIntersecting: visible } as IntersectionObserverEntry],
      {} as IntersectionObserver
    );
  });
}

const renderMoon = (state: MoonLoaderState, settled = false) => {
  act(() => {
    root.render(
      <MoonLoader state={state} label={state} size={28} settled={settled} />
    );
  });
};

beforeEach(() => {
  now = 0;
  draws = 0;
  strokeStyles = [];
  rafQueue = new Map();
  reduced = false;
  reduceListeners = [];
  ioCallback = null;
  computedStyleCalls = 0;
  document.documentElement.className = "";

  vi.spyOn(performance, "now").mockImplementation(() => now);
  vi.stubGlobal("requestAnimationFrame", (cb: FrameRequestCallback) => {
    rafSeq += 1;
    rafQueue.set(rafSeq, cb);
    return rafSeq;
  });
  vi.stubGlobal("cancelAnimationFrame", (id: number) => {
    rafQueue.delete(id);
  });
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
  window.matchMedia = ((query: string) => ({
    get matches() { return query.includes("reduce") ? reduced : false; },
    media: query,
    addEventListener: (_: string, cb: () => void) => {
      if (query.includes("reduce")) reduceListeners.push(cb);
    },
    removeEventListener: (_: string, cb: () => void) => {
      reduceListeners = reduceListeners.filter((l) => l !== cb);
    },
  })) as typeof window.matchMedia;

  const ctx = {
    save() {},
    restore() {},
    translate() {},
    rotate() {},
    beginPath() {},
    arc() {},
    ellipse() {},
    closePath() {},
    fill() {},
    moveTo() {},
    lineTo() {},
    setTransform() {},
    clearRect() {
      draws += 1;
    },
    stroke() {
      strokeStyles.push(String(this.strokeStyle));
    },
    strokeStyle: "",
    fillStyle: "",
    lineWidth: 1,
    lineCap: "",
    lineJoin: "",
  };
  HTMLCanvasElement.prototype.getContext = (() =>
    ctx) as unknown as typeof HTMLCanvasElement.prototype.getContext;
  vi.spyOn(window, "getComputedStyle").mockImplementation((() => {
    computedStyleCalls += 1;
    return {
      color: document.documentElement.classList.contains("dark")
        ? "rgb(255, 255, 255)"
        : "rgb(0, 0, 0)",
    };
  }) as unknown as typeof window.getComputedStyle);

  container = document.createElement("div");
  document.body.appendChild(container);
  root = createRoot(container);
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

describe("MoonLoader 调度与静态帧", () => {
  it("done 写勾画完终帧后退出调度，不再持续绘制", () => {
    renderMoon("done");
    pump(16);
    pump(300);
    const midDraws = draws;
    expect(midDraws).toBeGreaterThan(0);
    pump(600); // WRITE_DELAY 140 + WRITE 420 = 560 已过
    const finalDraws = draws;
    expect(finalDraws).toBe(midDraws + 1);
    expect(rafQueue.size).toBe(0);
    pump(900);
    pump(2000);
    expect(draws).toBe(finalDraws);
    // 取色缓存：整段动画至多取一两次，不逐帧 getComputedStyle
    expect(computedStyleCalls).toBeLessThanOrEqual(2);
  });

  it("error 写叉加抖动结束后退出调度", () => {
    renderMoon("error");
    pump(600);
    expect(rafQueue.size).toBeGreaterThan(0); // 抖动还没结束
    pump(1600); // 140+420+1000 抖动窗已过
    const finalDraws = draws;
    expect(rafQueue.size).toBe(0);
    pump(3000);
    expect(draws).toBe(finalDraws);
  });

  it("settled 历史终帧只画一次，主题切换重绘一次且用新墨色", async () => {
    renderMoon("done", true);
    expect(draws).toBe(1);
    expect(rafQueue.size).toBe(0);
    expect(strokeStyles.at(-1)).toContain("rgb(0, 0, 0)");
    await act(async () => {
      document.documentElement.classList.add("dark");
      await Promise.resolve();
    });
    expect(draws).toBe(2);
    expect(strokeStyles.at(-1)).toContain("rgb(255, 255, 255)");
    expect(rafQueue.size).toBe(0);
  });

  it("reduced 静态画一次不轮询；途中开关 reduce 取消/恢复调度", () => {
    reduced = true;
    renderMoon("waiting");
    expect(draws).toBe(1);
    expect(rafQueue.size).toBe(0);
    vi.useFakeTimers();
    act(() => {
      vi.advanceTimersByTime(3000);
    });
    vi.useRealTimers();
    expect(draws).toBe(1);

    setReduced(false);
    expect(rafQueue.size).toBeGreaterThan(0);
    pump(now + 16);
    const runningDraws = draws;
    expect(runningDraws).toBeGreaterThan(1);

    setReduced(true);
    expect(rafQueue.size).toBe(0);
    const staticDraws = draws;
    pump(now + 1000);
    expect(draws).toBe(staticDraws);
  });

  it("reduced 下 done 直接静态终帧，不挂 interval/rAF", () => {
    reduced = true;
    renderMoon("done");
    expect(draws).toBe(1);
    expect(rafQueue.size).toBe(0);
    // 关闭 reduced 后已消费的终帧不重播写勾
    setReduced(false);
    expect(rafQueue.size).toBe(0);
    expect(draws).toBe(2); // 至多静态重画一次
  });

  it("终态后切回运行重新订阅，再终态有限播完再退出", () => {
    renderMoon("done");
    pump(600);
    expect(rafQueue.size).toBe(0);
    const doneDraws = draws;

    now = 1000;
    renderMoon("thinking");
    expect(rafQueue.size).toBeGreaterThan(0);
    pump(1016);
    pump(1032);
    expect(draws).toBeGreaterThan(doneDraws);

    now = 2000;
    renderMoon("done");
    pump(2016);
    pump(2600);
    const finalDraws = draws;
    expect(rafQueue.size).toBe(0);
    pump(4000);
    expect(draws).toBe(finalDraws);
  });

  it("离屏暂停绘制，回屏按真实经过时间直接终帧并退出", () => {
    renderMoon("done");
    pump(100);
    const beforeHide = draws;
    setVisible(false);
    pump(200);
    pump(300);
    expect(draws).toBe(beforeHide);
    now = 5000; // 离屏期间写勾早已结束
    setVisible(true);
    expect(draws).toBe(beforeHide + 1); // 只补终帧，不补播积压
    expect(rafQueue.size).toBe(0);
    pump(6000);
    expect(draws).toBe(beforeHide + 1);
  });

  it("运行态离屏不绘制，回屏继续", () => {
    renderMoon("thinking");
    pump(16);
    const beforeHide = draws;
    setVisible(false);
    pump(32);
    pump(48);
    expect(draws).toBe(beforeHide);
    setVisible(true);
    pump(64);
    expect(draws).toBeGreaterThan(beforeHide);
  });
});
