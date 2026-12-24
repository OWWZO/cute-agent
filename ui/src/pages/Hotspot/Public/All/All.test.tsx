import { renderToStaticMarkup } from "react-dom/server";
import { MemoryRouter } from "react-router-dom";
import { describe, expect, it } from "vitest";
import { PoolResults } from "./index";
import { pool } from "../fixtures";

describe("Hotspot PoolResults", () => {
  it("展示总数、今日数量、搜索条件和分页", () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <PoolResults data={pool()} />
      </MemoryRouter>
    );
    expect(html).toContain("共 45 条");
    expect(html).toContain("今天 7 条");
    expect(html).toContain("搜索：OpenAI");
    expect(html).toContain("OpenAI 发布 GPT-5.2");
    expect(html).toContain("1 / 2");
    expect(html).toContain("上一页");
    expect(html).toContain("下一页");
  });
});
