import { describe, expect, it, vi } from "vitest";

import {
  createFrameCoalescer,
  isPageVisible,
  shouldRunLoop,
} from "./motion";

describe("动效性能：急速事件合并", () => {
  it("一帧内多次 schedule 只回调一次，取最后一个值", () => {
    const frames: (() => void)[] = [];
    const callback = vi.fn();
    const coalescer = createFrameCoalescer<number>(
      callback,
      (cb) => {
        frames.push(cb);
        return frames.length;
      },
      () => undefined
    );
    coalescer.schedule(1);
    coalescer.schedule(2);
    coalescer.schedule(3);
    expect(callback).not.toHaveBeenCalled();
    expect(frames).toHaveLength(1);
    frames[0]();
    expect(callback).toHaveBeenCalledTimes(1);
    expect(callback).toHaveBeenCalledWith(3);
  });

  it("cancel 丢弃待办，flush 立即收尾且不重复", () => {
    const frames: (() => void)[] = [];
    const callback = vi.fn();
    const coalescer = createFrameCoalescer<string>(
      callback,
      (cb) => {
        frames.push(cb);
        return frames.length;
      },
      () => undefined
    );
    coalescer.schedule("a");
    coalescer.cancel();
    frames[0]?.();
    expect(callback).not.toHaveBeenCalled();
    coalescer.schedule("b");
    coalescer.flush();
    expect(callback).toHaveBeenCalledTimes(1);
    expect(callback).toHaveBeenCalledWith("b");
    coalescer.flush();
    expect(callback).toHaveBeenCalledTimes(1);
  });

  it("shouldRunLoop：reduced 或后台都停循环", () => {
    expect(shouldRunLoop(false, true)).toBe(true);
    expect(shouldRunLoop(true, true)).toBe(false);
    expect(shouldRunLoop(false, false)).toBe(false);
    expect(isPageVisible()).toBe(true);
  });
});
