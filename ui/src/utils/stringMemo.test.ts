import { describe, expect, it } from "vitest";

import { createStringMemo } from "./stringMemo";

describe("createStringMemo", () => {
  it("caches computed values by key", () => {
    const memo = createStringMemo(4);
    let calls = 0;
    const read = () => {
      const hit = memo.get("a");
      if (hit !== undefined) {
        return hit;
      }
      calls += 1;
      memo.set("a", "value");
      return "value";
    };

    expect(read()).toBe("value");
    expect(read()).toBe("value");
    expect(calls).toBe(1);
    expect(memo.size()).toBe(1);
  });

  it("evicts the oldest inserted entry beyond the limit", () => {
    const memo = createStringMemo(2);
    memo.set("a", "a");
    memo.set("b", "b");
    memo.set("c", "c");

    expect(memo.size()).toBe(2);
    expect(memo.get("a")).toBeUndefined();
    expect(memo.get("b")).toBe("b");
  });

  it("clears all entries", () => {
    const memo = createStringMemo(2);
    memo.set("a", "a");
    memo.clear();
    expect(memo.size()).toBe(0);
  });
});
