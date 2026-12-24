import { describe, expect, it } from "vitest";

import { activeTabScrollLeft } from "./useActiveTabScroll";

describe("activeTabScrollLeft", () => {
  it("激活 tab 在视野内时不滚动", () => {
    expect(
      activeTabScrollLeft({
        stripLeft: 0,
        stripRight: 400,
        tabLeft: 100,
        tabRight: 220,
        scrollLeft: 50,
      })
    ).toBeNull();
  });

  it("激活 tab 在右侧外时只滚到刚好露出 + 8px 余量", () => {
    expect(
      activeTabScrollLeft({
        stripLeft: 0,
        stripRight: 400,
        tabLeft: 380,
        tabRight: 500,
        scrollLeft: 50,
      })
    ).toBe(50 + 100 + 8);
  });

  it("激活 tab 在左侧外时回滚且不小于 0", () => {
    expect(
      activeTabScrollLeft({
        stripLeft: 100,
        stripRight: 500,
        tabLeft: 20,
        tabRight: 140,
        scrollLeft: 30,
      })
    ).toBe(0);
    expect(
      activeTabScrollLeft({
        stripLeft: 100,
        stripRight: 500,
        tabLeft: 60,
        tabRight: 180,
        scrollLeft: 200,
      })
    ).toBe(200 - 48);
  });
});
