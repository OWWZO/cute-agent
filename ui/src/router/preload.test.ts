import { afterEach, describe, expect, it, vi } from "vitest";
import { preloadTargetForHref, scheduleIdlePreload } from "./preload";

describe("热点路由预载判定", () => {
  it("返回工作台与热点详情链接可预载，其余不预载", () => {
    expect(preloadTargetForHref("/")).toBe("home");
    expect(preloadTargetForHref("/?view=chat")).toBe("home");
    expect(preloadTargetForHref("/hotspot/items/item-1")).toBe("hotspot-item");
    expect(preloadTargetForHref("/hotspot/en/items/item-1")).toBe("hotspot-item");
    expect(preloadTargetForHref("/hotspot/all")).toBeNull();
    expect(preloadTargetForHref("https://example.com/")).toBeNull();
  });

  it("idle 预载延后执行且可取消，不抢热点首屏", () => {
    vi.useFakeTimers();
    const task = vi.fn();
    const cancel = scheduleIdlePreload(task, 1200);
    vi.advanceTimersByTime(1199);
    expect(task).not.toHaveBeenCalled();
    cancel();
    vi.advanceTimersByTime(5000);
    expect(task).not.toHaveBeenCalled();

    const task2 = vi.fn();
    scheduleIdlePreload(task2, 1200);
    vi.advanceTimersByTime(1200);
    expect(task2).toHaveBeenCalledTimes(1);
  });
});

afterEach(() => {
  vi.useRealTimers();
});
