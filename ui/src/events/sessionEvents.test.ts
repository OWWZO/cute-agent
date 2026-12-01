import { describe, expect, it, vi } from "vitest";
import {
  dispatchSessionRunWake,
  subscribeSessionRunWake,
} from "./sessionEvents";

describe("sessionEvents", () => {
  it("会话 wake 事件向所有预览入口广播同一份事实", () => {
    const listeners = new Map<string, Array<(event: Event) => void>>();
    vi.stubGlobal("window", {
      addEventListener(type: string, listener: (event: Event) => void) {
        listeners.set(type, [...(listeners.get(type) || []), listener]);
      },
      removeEventListener(type: string, listener: (event: Event) => void) {
        listeners.set(
          type,
          (listeners.get(type) || []).filter((item) => item !== listener)
        );
      },
      dispatchEvent(event: Event) {
        for (const listener of listeners.get(event.type) || []) {
          listener(event);
        }
        return true;
      },
    });
    const listener = vi.fn();
    const unsubscribe = subscribeSessionRunWake(listener);
    const detail = {
      sessionId: "session-1",
      requestId: "wake-1",
      sourceRunId: "req-1",
      triggerSource: "background_task",
      query: "后台任务已完成，正在继续处理",
    };

    dispatchSessionRunWake(detail);

    expect(listener).toHaveBeenCalledTimes(1);
    expect(listener).toHaveBeenCalledWith(detail);
    unsubscribe();
    dispatchSessionRunWake(detail);
    expect(listener).toHaveBeenCalledTimes(1);

    vi.unstubAllGlobals();
  });
});
