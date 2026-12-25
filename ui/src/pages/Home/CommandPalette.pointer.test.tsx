// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, describe, expect, it, vi } from "vitest";

import { CommandPalette } from "./CommandPalette";

// React 19 act 环境标记 + cmdk 需要的 ResizeObserver（jsdom 无）。
(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT =
  true;
globalThis.ResizeObserver ??= class {
  observe() {}
  unobserve() {}
  disconnect() {}
} as typeof ResizeObserver;
Element.prototype.scrollIntoView ??= () => {};

const session = {
  sessionId: "s1",
  title: "搜索目标会话",
  status: "SUCCESS",
  latestQueryText: "q",
  runCount: 1,
  finishedRunCount: 1,
  failedRunCount: 0,
  startedAt: "2026-01-01T00:00:00",
  lastActiveAt: "2026-01-01T00:00:00",
};

let root: Root | null = null;
let container: HTMLDivElement | null = null;

function render(open: boolean) {
  const element = (
    <CommandPalette
      preload
      open={open}
      onOpenChange={() => {}}
      commands={[{ id: "new-chat", label: "新建任务", run: () => {} }]}
      recentSessions={[session]}
      searchResults={null}
      searchLoading={false}
      onSearchSessions={() => {}}
      onSelectSession={() => {}}
    />
  );
  act(() => {
    root?.render(element);
  });
}

afterEach(() => {
  act(() => root?.unmount());
  root = null;
  container?.remove();
  container = null;
  document.body.style.pointerEvents = "";
  vi.useRealTimers();
});

describe("CommandPalette pointer-events 回归（2026-12-25 整页点不了）", () => {
  it("预载关闭态不锁 body，打开才锁，关闭后恢复", async () => {
    vi.useFakeTimers();
    container = document.createElement("div");
    document.body.appendChild(container);
    root = createRoot(container);

    render(false);
    // 预载空闲回调后组件壳挂载，关闭态不得锁整页鼠标。
    await act(async () => {
      vi.advanceTimersByTime(2500);
    });
    expect(document.body.style.pointerEvents).not.toBe("none");
    expect(
      document.querySelector('[data-slot="dialog-content"]')
    ).toBeNull();

    render(true);
    expect(document.body.style.pointerEvents).toBe("none");
    expect(
      document.querySelector('[data-slot="dialog-content"]')
    ).not.toBeNull();

    render(false);
    await act(async () => {
      vi.advanceTimersByTime(1000);
    });
    expect(document.body.style.pointerEvents).not.toBe("none");
  });
});
