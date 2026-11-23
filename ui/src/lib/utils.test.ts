import { describe, expect, it } from "vitest";

import { cn } from "./utils";

describe("cn", () => {
  it("保留自定义字号与文本颜色", () => {
    expect(cn("text-ui-base text-[var(--chat-text-soft)]")).toBe(
      "text-ui-base text-[var(--chat-text-soft)]"
    );
    expect(cn("text-display-sm text-[var(--chat-text)]")).toBe(
      "text-display-sm text-[var(--chat-text)]"
    );
  });

  it("字号冲突时仍按调用顺序取最后一个", () => {
    expect(cn("text-ui-sm", "text-ui-caption")).toBe("text-ui-caption");
  });
});
