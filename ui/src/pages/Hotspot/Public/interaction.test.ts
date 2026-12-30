// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from "vitest";
import {
  RequestGate,
  clearScrollPositions,
  peekScrollPosition,
  preferredScrollBehavior,
  rememberScrollPosition,
  sheetDragElastic,
} from "./interaction";

afterEach(() => {
  vi.unstubAllGlobals();
  clearScrollPositions();
});

describe("hotspot RequestGate 请求失效", () => {
  it("新请求使旧请求失效并 abort，旧 finally 不能清掉新状态", () => {
    const gate = new RequestGate();
    const first = gate.begin();
    const second = gate.begin();
    expect(first.signal.aborted).toBe(true);
    expect(gate.isCurrent(first)).toBe(false);
    expect(gate.isCurrent(second)).toBe(true);
    // 旧请求完成时尝试收尾：不应影响当前请求
    expect(gate.finish(first)).toBe(false);
    expect(gate.isCurrent(second)).toBe(true);
    expect(gate.finish(second)).toBe(true);
    expect(gate.isCurrent(second)).toBe(false);
  });

  it("invalidate 后在途请求全部失效（切条件/卸载）", () => {
    const gate = new RequestGate();
    const ticket = gate.begin();
    gate.invalidate();
    expect(ticket.signal.aborted).toBe(true);
    expect(gate.isCurrent(ticket)).toBe(false);
  });
});

describe("hotspot 返回恢复位置", () => {
  it("按历史条目 key 保存与读取，互不串扰", () => {
    rememberScrollPosition("entry-a", 1234);
    rememberScrollPosition("entry-b", 56);
    expect(peekScrollPosition("entry-a")).toBe(1234);
    expect(peekScrollPosition("entry-b")).toBe(56);
    expect(peekScrollPosition("missing")).toBeNull();
    rememberScrollPosition("entry-a", 0);
    expect(peekScrollPosition("entry-a")).toBe(0);
  });
});

describe("hotspot smooth 收口", () => {
  it("reduced 时 auto，正常时 smooth", () => {
    vi.stubGlobal(
      "matchMedia",
      vi.fn((query: string) => ({
        matches: query.includes("reduce"),
        media: query,
        addEventListener: vi.fn(),
        removeEventListener: vi.fn(),
      }))
    );
    expect(preferredScrollBehavior()).toBe("auto");
    vi.stubGlobal(
      "matchMedia",
      vi.fn((query: string) => ({
        matches: false,
        media: query,
        addEventListener: vi.fn(),
        removeEventListener: vi.fn(),
      }))
    );
    expect(preferredScrollBehavior()).toBe("smooth");
  });
});

describe("hotspot Sheet 跟手", () => {
  it("下拉 1:1 跟随（elastic bottom=1），上拖只给小阻尼", () => {
    expect(sheetDragElastic.bottom).toBe(1);
    expect(sheetDragElastic.top).toBeLessThan(0.3);
    expect(sheetDragElastic.top).toBeGreaterThan(0);
  });
});
