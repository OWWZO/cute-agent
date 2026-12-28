import { describe, expect, it } from "vitest";
import { splitLegacyDslSegments } from "./AssistantMarkdown";

describe("splitLegacyDslSegments", () => {
  it("无历史 DSL 标记时整段原样返回（快速路径不改写文本）", () => {
    const content = "# 标题\n\n正文第一段。\n\n- 列表\n- 第二项\n";
    const segments = splitLegacyDslSegments(content);
    expect(segments).toEqual([{ type: "markdown", text: content }]);
    // 同一字符串引用：流式追加时已落定段不产生新字符串击穿 memo。
    expect(segments[0].text).toBe(content);
  });

  it("空白内容返回空段", () => {
    expect(splitLegacyDslSegments("  \n\n ")).toEqual([]);
  });

  it("历史 openui 围栏仍切成降级段", () => {
    const content = "前文\n\n```openui\nCard()\n```\n\n后文";
    expect(splitLegacyDslSegments(content)).toEqual([
      { type: "markdown", text: "前文\n" },
      { type: "legacy-dsl", text: "Card()" },
      { type: "markdown", text: "\n后文" },
    ]);
  });

  it("正文提到 openui 一词但无标记时不误切", () => {
    const content = "聊聊 openui 这个词。\n\n第二段。";
    expect(splitLegacyDslSegments(content)).toEqual([
      { type: "markdown", text: content },
    ]);
  });
});
