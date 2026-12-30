import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { COPY_FEEDBACK_MS, CopyFeedbackIcon } from "./CopyFeedbackIcon";

describe("CopyFeedbackIcon", () => {
  it("transition 覆盖真实 scale 属性，双图标同槽", () => {
    // scale-* 是独立 scale 属性，旧 transition-[opacity,transform]
    // 覆盖不到，缩放瞬跳、只有透明度在过渡。
    const idle = renderToStaticMarkup(<CopyFeedbackIcon copied={false} />);
    expect(idle).toContain("transition-[opacity,scale]");
    expect(idle).not.toContain("transition-[opacity,transform]");
    expect(idle).toContain("scale-100");
    expect(idle).toContain("scale-[0.8]");
    const copied = renderToStaticMarkup(<CopyFeedbackIcon copied />);
    expect(copied).toContain("transition-[opacity,scale]");
    expect(COPY_FEEDBACK_MS).toBe(1600);
  });
});
