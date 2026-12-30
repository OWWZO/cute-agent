import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { FileTextIcon } from "lucide-react";
import { ToolRow, ToolRowDurationProvider } from "./ToolRow";

describe("ToolRow 信息轨", () => {
  it("恢复工具图标、成功勾与右侧耗时", () => {
    const html = renderToStaticMarkup(
      <ToolRowDurationProvider durationMs={900}>
        <ToolRow status="ok" icon={<FileTextIcon />} name="读取" arg="report.md" />
      </ToolRowDurationProvider>
    );
    expect(html).toContain("cute-tool-row-glyph");
    expect(html).toContain("lucide-file-text");
    expect(html).toContain("cute-tool-row-mark is-ok");
    expect(html).toContain('aria-label="已完成"');
    expect(html).toContain("cute-tool-row-trailing");
    expect(html).toContain("约 0.9 秒");
  });
  it("运行点与失败叉可一眼判读", () => {
    const running = renderToStaticMarkup(<ToolRow status="running" name="运行 Python" />);
    const error = renderToStaticMarkup(<ToolRow status="error" name="运行 Python" />);
    expect(running).toContain("cute-tool-row-mark is-running");
    expect(error).toContain("cute-tool-row-mark is-error");
    expect(error).toContain("lucide-x");
  });
});
