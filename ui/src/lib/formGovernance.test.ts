import { describe, expect, it } from "vitest";

import { isFormDirty } from "./formGovernance";

describe("isFormDirty", () => {
  it("与快照相同不 dirty，改字段 dirty", () => {
    const snapshot = { name: "a", tags: ["x"] };
    expect(isFormDirty({ name: "a", tags: ["x"] }, snapshot)).toBe(false);
    expect(isFormDirty({ name: "b", tags: ["x"] }, snapshot)).toBe(true);
    expect(isFormDirty({ name: "a", tags: ["x", "y"] }, snapshot)).toBe(true);
  });

  it("无快照时不判 dirty（尚未加载完成）", () => {
    expect(isFormDirty({ name: "a" }, null)).toBe(false);
    expect(isFormDirty(null, null)).toBe(false);
  });
});
