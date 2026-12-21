import { describe, expect, it } from "vitest";
import { displayModelName } from "./ModelPicker";

describe("displayModelName", () => {
  it("剥掉分组/供应商前缀，保留模型本体", () => {
    expect(displayModelName("openai/gpt-5")).toBe("gpt-5");
    expect(displayModelName("[group] claude-sonnet")).toBe("claude-sonnet");
    expect(displayModelName("gpt-5")).toBe("gpt-5");
    expect(displayModelName("")).toBe("");
  });
});
