import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { TriDotMark, type TriDotPhase } from "./TriDotMark";

const PHASES: TriDotPhase[] = [
  "connecting",
  "thinking",
  "planning",
  "executing",
  "collaborating",
  "waiting",
  "done",
  "idle",
];

describe("TriDotMark", () => {
  it("每个阶段渲染三颗圆点与对应队形类", () => {
    for (const phase of PHASES) {
      const html = renderToStaticMarkup(<TriDotMark phase={phase} />);
      expect(html).toContain(`ui-tri-dot--${phase}`);
      expect(html).toContain(`data-phase="${phase}"`);
      expect(html.match(/ui-tri-dot__dot--\d/g)).toHaveLength(3);
    }
  });

  it("完成态带对勾，等待态走橙停队形", () => {
    const done = renderToStaticMarkup(<TriDotMark phase="done" />);
    expect(done).toContain("ui-tri-dot__check");
    const waiting = renderToStaticMarkup(<TriDotMark phase="waiting" />);
    expect(waiting).toContain("ui-tri-dot--waiting");
  });

  it("缺省为装饰性（aria-hidden），给 label 时才暴露给读屏", () => {
    expect(renderToStaticMarkup(<TriDotMark />)).toContain(
      'aria-hidden="true"'
    );
    const labelled = renderToStaticMarkup(
      <TriDotMark phase="thinking" label="思考中" />
    );
    expect(labelled).toContain('role="img"');
    expect(labelled).toContain('aria-label="思考中"');
  });

  it("size 下发为 CSS 变量驱动圆点缩放", () => {
    const html = renderToStaticMarkup(<TriDotMark size={44} />);
    expect(html).toContain("--tri-dot-size:44px");
  });
});
