import { describe, expect, it } from "vitest";

import { buildProcessSummary } from "./processGroupTitle";

describe("buildProcessSummary", () => {
  it("思考/工具/共 三段齐全", () => {
    expect(
      buildProcessSummary({ thinkingMs: 12_400, toolCount: 3, totalMs: 45_000 })
    ).toBe("思考 12s · 3 工具 · 共 45s");
  });

  it("缺数据的段不编，只剩一段时回退 undefined", () => {
    expect(buildProcessSummary({ toolCount: 0, totalMs: 45_000 })).toBeUndefined();
    expect(buildProcessSummary({ toolCount: 2, totalMs: 9_000 })).toBe(
      "2 工具 · 共 9s"
    );
  });
});
