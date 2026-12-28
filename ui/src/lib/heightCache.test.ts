// @vitest-environment jsdom
import { beforeEach, describe, expect, it } from "vitest";
import { PersistentHeightCache, estimateCuteUiBlockHeight, widthBucket } from "./heightCache";

describe("PersistentHeightCache", () => {
  beforeEach(() => localStorage.clear());
  it("跨实例恢复高度（模拟刷新/切回会话）", async () => {
    const a = new PersistentHeightCache("test:h", 10);
    a.set("block-1", 980, 800);
    await new Promise((r) => setTimeout(r, 300));
    const b = new PersistentHeightCache("test:h", 10);
    expect(b.get("block-1", 820)).toBe(980);
  });
  it("宽度档差超过一档失效", () => {
    const a = new PersistentHeightCache("test:w", 10);
    a.set("k", 500, 800);
    expect(a.get("k", 1100)).toBeUndefined();
    expect(widthBucket(800)).toBe(10);
  });
  it("非法高度不存、超上限淘汰最旧", () => {
    const a = new PersistentHeightCache("test:c", 2);
    a.set("x", 0); a.set("a", 100); a.set("b", 200); a.set("c", 300);
    expect(a.size).toBe(2);
    expect(a.get("a")).toBeUndefined();
  });
});

describe("estimateCuteUiBlockHeight", () => {
  it("看板类估高接近真实量级而非 300", () => {
    const code = "<MetricCard/><MetricCard/><LineChart/><BarChart/><Table/>";
    expect(estimateCuteUiBlockHeight(code)).toBeGreaterThan(900);
  });
  it("纯文本小块有下限", () => {
    expect(estimateCuteUiBlockHeight("<Text>hi</Text>")).toBeGreaterThanOrEqual(160);
  });
});
