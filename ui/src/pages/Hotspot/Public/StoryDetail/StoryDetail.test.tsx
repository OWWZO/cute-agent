import { renderToStaticMarkup } from "react-dom/server";
import { MemoryRouter } from "react-router-dom";
import { describe, expect, it } from "vitest";
import { StoryDetailContent } from "./index";
import { storyDetail } from "../fixtures";

describe("Hotspot StoryDetailContent", () => {
  it("渲染事件综述、热榜原因、时间线与相关事件", () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <StoryDetailContent story={storyDetail()} />
      </MemoryRouter>
    );
    expect(html).toContain("OpenAI 发布 GPT-5.2");
    expect(html).toContain("这是一段事件综述");
    expect(html).toContain("为什么热");
    expect(html).toContain("热点榜第 1 名");
    expect(html).toContain("报道时间线");
    expect(html).toContain("/hotspot/items/item-1");
    expect(html).toContain("相关事件");
    expect(html).toContain("/hotspot/story/story-2");
  });
});
