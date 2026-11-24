import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, describe, expect, it, vi } from "vitest";

vi.mock("./PdfViewer", () => ({
  default: () => null,
}));

import PdfRenderer from "./PdfRenderer";

describe("PdfRenderer", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("不预先整档下载，直接把地址交给 pdf.js 走分段加载", () => {
    const fetchSpy = vi.fn();
    vi.stubGlobal("fetch", fetchSpy);

    renderToStaticMarkup(
      <PdfRenderer
        fileUrl="https://files.example/preview/s1/output/report.pdf"
        fileName="report.pdf"
        hideChrome
      />
    );

    expect(fetchSpy).not.toHaveBeenCalled();
  });

  it("缺失原因存在时不挂载阅读器", () => {
    const html = renderToStaticMarkup(
      <PdfRenderer
        fileUrl=""
        fileName="report.pdf"
        missingReason="引用资源不存在或已失效"
        hideChrome
      />
    );

    expect(html).toContain("PDF 不可预览");
  });
});
