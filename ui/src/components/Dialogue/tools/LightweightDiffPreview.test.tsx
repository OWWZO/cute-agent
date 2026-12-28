import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import {
  DIFF_ANIMATE_MAX_ROWS,
  DIFF_INITIAL_RENDER_ROWS,
  LightweightDiffPreview,
} from "./LightweightDiffPreview";

/**
 * 500+ 行写入卡展开卡顿回归：首帧只挂载首段行、只给首屏行播入场动画，
 * 其余行空闲分片补挂（effect 阶段，静态渲染看不到），占位撑住滚动高度。
 */
describe("LightweightDiffPreview 长 diff 渐进挂载", () => {
  it("515 行首帧只渲染首段且动画行数封顶", () => {
    const lines = Array.from(
      { length: 515 },
      (_, i) => `+value_${i} = compute_${i}(cleaned)`
    );
    const html = renderToStaticMarkup(
      <LightweightDiffPreview lines={lines} animateRows />
    );
    const rows = html.match(/cute-diff-row/g) ?? [];
    const animated = html.match(/cute-tool-content-in/g) ?? [];
    expect(rows.length).toBe(DIFF_INITIAL_RENDER_ROWS);
    expect(animated.length).toBe(DIFF_ANIMATE_MAX_ROWS);
    expect(html).toContain("diff-render-placeholder");
    expect(html).toContain("value_0");
    expect(html).not.toContain("value_514");
  });

  it("短 diff 全量渲染且无占位", () => {
    const html = renderToStaticMarkup(
      <LightweightDiffPreview lines={["+const a = 1;", "+const b = 2;"]} animateRows />
    );
    expect(html).toContain("const b = 2;");
    expect(html).not.toContain("diff-render-placeholder");
  });
});
