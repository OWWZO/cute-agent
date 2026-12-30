import { describe, expect, it } from "vitest";

import { buildGroupTitle, buildProcessSummary } from "./processGroupTitle";

describe("buildProcessSummary", () => {
  it("过程行不报工具计数与总秒数，始终回退状态文案", () => {
    expect(
      buildProcessSummary({ thinkingMs: 12_400, toolCount: 3, totalMs: 45_000 })
    ).toBeUndefined();
    expect(buildProcessSummary({ toolCount: 7, totalMs: 218_000 })).toBeUndefined();
  });
});

describe("buildGroupTitle", () => {
  it("组头带工具摘要去重复", () => {
    expect(buildGroupTitle(2, false, false, "读取、识别图片")).toBe("执行了 2 个步骤 · 读取、识别图片");
  });
});
