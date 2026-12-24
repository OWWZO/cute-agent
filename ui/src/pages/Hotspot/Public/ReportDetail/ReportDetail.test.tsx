import { renderToStaticMarkup } from "react-dom/server";
import { MemoryRouter } from "react-router-dom";
import { describe, expect, it } from "vitest";
import ReportView from "../Reports/ReportView";
import { reportDetail } from "../fixtures";

describe("Hotspot ReportView", () => {
  it("渲染日报标题、重点推荐与撤回引用的遮罩", () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <ReportView report={reportDetail()} kind="daily" />
      </MemoryRouter>
    );
    expect(html).toContain("GPT-5.2 发布，Agent 工具链同步更新");
    expect(html).toContain("第 12 期");
    expect(html).toContain("重点推荐");
    expect(html).toContain("OpenAI 发布 GPT-5.2");
    expect(html).toContain("/hotspot/items/item-1");
    expect(html).toContain("已撤回条目");
    expect(html).toContain("已撤回，不再展示正文与摘要");
    expect(html).toContain("模型与产品");
  });
});
