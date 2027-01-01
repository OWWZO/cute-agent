// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { useDelayedFlag } from "./useDelayedFlag";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT =
  true;

let container: HTMLDivElement;
let root: Root;

function Probe({ active }: { active: boolean }) {
  const visible = useDelayedFlag(active, 300, 500);
  return <span>{visible ? "shown" : "hidden"}</span>;
}

function render(active: boolean) {
  act(() => {
    root.render(<Probe active={active} />);
  });
}

function advance(ms: number) {
  act(() => {
    vi.advanceTimersByTime(ms);
  });
}

beforeEach(() => {
  vi.useFakeTimers();
  container = document.createElement("div");
  document.body.appendChild(container);
  root = createRoot(container);
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
  vi.useRealTimers();
});

describe("useDelayedFlag", () => {
  it("快请求不闪：300ms 内结束全程不显示", () => {
    render(true);
    advance(299);
    expect(container.textContent).toBe("hidden");
    render(false);
    advance(1000);
    expect(container.textContent).toBe("hidden");
  });

  it("慢请求 300ms 后显示，结束后至少停留 500ms", () => {
    render(true);
    advance(300);
    expect(container.textContent).toBe("shown");
    advance(100);
    render(false);
    advance(399);
    expect(container.textContent).toBe("shown");
    advance(1);
    expect(container.textContent).toBe("hidden");
  });

  it("显示已满 500ms 时结束立即隐藏", () => {
    render(true);
    advance(900);
    expect(container.textContent).toBe("shown");
    render(false);
    expect(container.textContent).toBe("hidden");
  });
});
