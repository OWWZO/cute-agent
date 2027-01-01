import { describe, expect, it, vi } from "vitest";

vi.mock("@/utils/request", () => ({ default: vi.fn() }));

import { isTruncatedMemoryLoad } from "./index";

describe("记忆页截断守卫", () => {
  it("全量加载不算截断，可保存", () => {
    expect(
      isTruncatedMemoryLoad({ truncated: false, to: 501, total_lines: 501 }),
    ).toBe(false);
  });

  it("默认 200 行行段未覆盖全文算截断，禁止保存丢尾", () => {
    expect(isTruncatedMemoryLoad({ to: 200, total_lines: 501 })).toBe(true);
    expect(isTruncatedMemoryLoad({ truncated: true })).toBe(true);
  });
});
