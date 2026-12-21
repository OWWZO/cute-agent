import { describe, expect, it } from "vitest";

import { cn } from "./utils";

describe("cn", () => {
  it("保留自定义字号与文本颜色", () => {
    expect(cn("text-ui-base text-[var(--apple-label-2)]")).toBe(
      "text-ui-base text-[var(--apple-label-2)]"
    );
    expect(cn("text-display-sm text-[var(--apple-label)]")).toBe(
      "text-display-sm text-[var(--apple-label)]"
    );
  });

  it("字号冲突时仍按调用顺序取最后一个", () => {
    expect(cn("text-ui-sm", "text-ui-caption")).toBe("text-ui-caption");
  });
});
