// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { KeyboardTypewriter } from "./keyboard-typewriter";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let reduceMotion = false;
let root: Root | undefined;
let container: HTMLDivElement;

function setHidden(hidden: boolean) {
  Object.defineProperty(document, "hidden", { configurable: true, get: () => hidden });
  document.dispatchEvent(new Event("visibilitychange"));
}
function displayedText() {
  return container.querySelector('span.absolute span[aria-hidden="true"]')?.textContent ?? "";
}

beforeEach(() => {
  reduceMotion = false;
  vi.useFakeTimers();
  window.matchMedia = vi.fn().mockImplementation((query: string) => ({
    matches: reduceMotion, media: query,
    addEventListener: vi.fn(), removeEventListener: vi.fn(),
    addListener: vi.fn(), removeListener: vi.fn(), dispatchEvent: vi.fn(),
  }));
  container = document.createElement("div");
  document.body.appendChild(container);
  root = createRoot(container);
});
afterEach(async () => {
  await act(async () => root?.unmount());
  container.remove();
  setHidden(false);
  vi.useRealTimers();
});
describe("KeyboardTypewriter 定时器（4.1）", () => {
  it("reduce 直接展示完整首句，不起定时器不闪空串", async () => {
    reduceMotion = true;
    await act(async () => {
      root!.render(<KeyboardTypewriter texts={["完整首句", "第二句更长一些"]} speed={10} />);
    });
    expect(displayedText()).toBe("完整首句");
    await act(async () => { vi.advanceTimersByTime(10000); });
    expect(displayedText()).toBe("完整首句");
    expect(container.innerHTML).not.toContain("animate-pulse");
    expect(container.innerHTML).not.toContain("animate-blink");
  });

  it("隐藏时暂停、回来从原进度续播", async () => {
    await act(async () => {
      root!.render(<KeyboardTypewriter texts={["abcd"]} speed={10} holdMs={10000} />);
    });
    await act(async () => { vi.advanceTimersByTime(20); });
    expect(displayedText()).toBe("ab");
    await act(async () => { setHidden(true); });
    await act(async () => { vi.advanceTimersByTime(5000); });
    expect(displayedText()).toBe("ab");
    await act(async () => { setHidden(false); });
    await act(async () => { vi.advanceTimersByTime(10); });
    expect(displayedText()).toBe("abc");
  });
});