import { renderToStaticMarkup } from "react-dom/server";
import { MemoryRouter } from "react-router-dom";
import { describe, expect, it } from "vitest";
import { HomeContent } from "./index";
import { timeline } from "../fixtures";

describe("Hotspot HomeContent", () => {
  it("渲染热点条带、当日精选与同一事实的补充报道", () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <HomeContent data={timeline()} />
      </MemoryRouter>
    );
    expect(html).toContain("正在升温");
    expect(html).toContain("OpenAI 发布 GPT-5.2");
    expect(html).toContain("另外");
    expect(html).toContain("家也报道了");
    expect(html).toContain("Anthropic 更新模型");
    expect(html).toContain("/hotspot/items/item-1");
    expect(html).toContain("/hotspot/story/story-1");
  });
});
