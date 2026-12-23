import { describe, expect, it, vi } from "vitest";

import { createVirtualTurnRowsStore } from "./virtualTurnRowsStore";

describe("createVirtualTurnRowsStore", () => {
  it("notifies subscribers only when positions actually change", () => {
    const store = createVirtualTurnRowsStore();
    const listener = vi.fn();
    const unsubscribe = store.subscribe(listener);

    store.set([{ index: 0, start: 0, size: 120 }]);
    expect(listener).toHaveBeenCalledTimes(1);
    expect(store.getSnapshot()).toEqual([{ index: 0, start: 0, size: 120 }]);

    // 同值新数组（滚动帧重复上报）不通知，snapshot 引用保持稳定。
    const before = store.getSnapshot();
    store.set([{ index: 0, start: 0, size: 120 }]);
    expect(listener).toHaveBeenCalledTimes(1);
    expect(store.getSnapshot()).toBe(before);

    store.set([
      { index: 0, start: 0, size: 120 },
      { index: 1, start: 120, size: 80 },
    ]);
    expect(listener).toHaveBeenCalledTimes(2);

    unsubscribe();
    store.set([]);
    expect(listener).toHaveBeenCalledTimes(2);
  });
});
