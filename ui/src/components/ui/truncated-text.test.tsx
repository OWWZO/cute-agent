import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import { splitMiddleTruncation, TruncatedText } from "./truncated-text";

describe("splitMiddleTruncation", () => {
  it("文件名保留扩展名与扩展名前最后几个字", () => {
    const { head, tail } = splitMiddleTruncation(
      "very-long-report-final-version.tsx"
    );
    expect(tail).toBe("sion.tsx");
    expect(head + tail).toBe("very-long-report-final-version.tsx");
  });

  it("无扩展名保留末六个字", () => {
    const { head, tail } = splitMiddleTruncation("关于上下文压缩的长会话标题讨论");
    expect(tail).toBe("会话标题讨论");
    expect(head + tail).toBe("关于上下文压缩的长会话标题讨论");
  });

  it("短文本不切", () => {
    expect(splitMiddleTruncation("a.ts")).toEqual({ head: "a.ts", tail: "" });
    expect(splitMiddleTruncation("短标题")).toEqual({ head: "短标题", tail: "" });
  });
});

describe("TruncatedText", () => {
  it("全文保留给读屏，视觉层分头尾", () => {
    const html = renderToStaticMarkup(
      <TruncatedText text="very-long-report-final-version.tsx" className="flex-1" />
    );
    expect(html).toContain('data-slot="truncated-text"');
    expect(html).toContain("sr-only");
    expect(html).toContain("very-long-report-final-version.tsx");
    expect(html).toContain("sion.tsx");
    expect(html).toContain("flex-1");
  });
});
