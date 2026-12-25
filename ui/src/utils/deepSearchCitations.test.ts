import { describe, expect, it } from "vitest";

import { extractDeepSearchCitations } from "./deepSearchCitations";

const STRUCTURED = [
  { name: "OpenAI", url: "https://openai.com/a", pageContent: "摘要" },
];

describe("extractDeepSearchCitations", () => {
  it("有结构化来源时剥掉尾部参考文献段，来源用结构化数据", () => {
    const content = [
      "# 报告",
      "",
      "正文结论[1]。",
      "",
      "## 参考文献",
      "",
      "1. [OpenAI](https://openai.com/a)",
      "2. [Anthropic](https://anthropic.com/b)",
    ].join("\n");

    const result = extractDeepSearchCitations(content, STRUCTURED);

    expect(result.content).toBe("# 报告\n\n正文结论[1]。");
    expect(result.sources).toEqual(STRUCTURED);
  });

  it("结构化来源为空时从尾部段落解析链接再剥离", () => {
    const content = [
      "正文。",
      "",
      "---",
      "",
      "## References",
      "",
      "- [Dreaming](https://openai.com/dreaming)",
      "- Anthropic 记忆组件 https://anthropic.com/memory",
      "- https://arxiv.org/abs/1234",
      "- [重复条目](https://openai.com/dreaming)",
    ].join("\n");

    const result = extractDeepSearchCitations(content, []);

    expect(result.content).toBe("正文。");
    expect(result.sources).toEqual([
      { name: "Dreaming", url: "https://openai.com/dreaming", pageContent: "" },
      {
        name: "Anthropic 记忆组件",
        url: "https://anthropic.com/memory",
        pageContent: "",
      },
      { name: "arxiv.org", url: "https://arxiv.org/abs/1234", pageContent: "" },
    ]);
  });

  it("没有参考文献段时原样返回", () => {
    const content = "# 报告\n\n正文里提到[链接](https://example.com)。";
    const result = extractDeepSearchCitations(content, STRUCTURED);
    expect(result.content).toBe(content);
    expect(result.sources).toEqual(STRUCTURED);
  });

  it("无关标题的尾部链接段不剥离", () => {
    const content = [
      "正文。",
      "",
      "## 延伸阅读",
      "",
      "- [某文](https://example.com/a)",
    ].join("\n");
    const result = extractDeepSearchCitations(content, []);
    expect(result.content).toBe(content);
    expect(result.sources).toEqual([]);
  });

  it("正文中间的来源标题（后面还有章节）不剥离", () => {
    const content = [
      "## 来源",
      "",
      "- [某文](https://example.com/a)",
      "",
      "## 结论",
      "",
      "最后一段。",
    ].join("\n");
    const result = extractDeepSearchCitations(content, STRUCTURED);
    expect(result.content).toBe(content);
  });

  it("同名标题下以正文为主时不剥离", () => {
    const content = [
      "正文。",
      "",
      "## 来源",
      "",
      "数据来源需要说明的是，本次统计口径与去年不同。",
      "样本覆盖了三个城市，回收率约八成。",
      "个别缺失值用均值填补，细节见附录。",
      "参考 https://example.com/method 的做法。",
    ].join("\n");
    const result = extractDeepSearchCitations(content, []);
    expect(result.content).toBe(content);
  });

  it("流式中标题刚出现、链接未写完时先藏掉标题", () => {
    const content = "正文结论。\n\n## 参考来源\n";
    const result = extractDeepSearchCitations(content, STRUCTURED);
    expect(result.content).toBe("正文结论。");
    expect(result.sources).toEqual(STRUCTURED);
  });

  it("代码围栏里的同名标题不误剥", () => {
    const content = [
      "示例：",
      "",
      "```md",
      "## 参考文献",
      "- [x](https://example.com)",
      "```",
    ].join("\n");
    const result = extractDeepSearchCitations(content, []);
    expect(result.content).toBe(content);
  });
});
