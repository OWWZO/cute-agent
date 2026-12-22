import { describe, expect, it } from "vitest";

import {
  parseThinkingRadioValue,
  thinkingRadioValue,
} from "./ThinkingToggle";

describe("thinkingRadioValue", () => {
  it("关闭档映射为 off，开档映射为 effort", () => {
    expect(thinkingRadioValue(false, null)).toBe("off");
    expect(thinkingRadioValue(false, "high")).toBe("off");
    expect(thinkingRadioValue(true, "low")).toBe("low");
    expect(thinkingRadioValue(true, null)).toBe("off");
  });

  it("与 parseThinkingRadioValue 往返一致", () => {
    expect(parseThinkingRadioValue("off")).toEqual({
      thinking: false,
      effort: null,
    });
    expect(parseThinkingRadioValue("medium")).toEqual({
      thinking: true,
      effort: "medium",
    });
    expect(parseThinkingRadioValue("未知值")).toEqual({
      thinking: false,
      effort: null,
    });
  });
});
