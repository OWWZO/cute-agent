import { describe, expect, it } from "vitest";

import { buildProcessSummary } from "./processGroupTitle";

describe("buildProcessSummary", () => {
  it("过程行不报工具计数与总秒数，始终回退状态文案", () => {
    expect(
      buildProcessSummary({ thinkingMs: 12_400, toolCount: 3, totalMs: 45_000 })
    ).toBeUndefined();
    expect(buildProcessSummary({ toolCount: 7, totalMs: 218_000 })).toBeUndefined();
  });
});
