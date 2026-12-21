import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import { MessageResponse } from "./message";

const markdown = [
  "## 小节",
  "",
  "正文 **加粗**，包含 `inline code`。",
  "",
  "- 第一项",
  "- 第二项",
  "",
  "| 指标 | 数值 |",
  "| --- | --- |",
  "| 成功率 | 94% |",
  "",
  "> 引用说明",
  "",
  "```ts",
  "const value = 1;",
  "```",
].join("\n");

describe("MessageResponse", () => {
  it("渲染到全局 markdown 皮肤", () => {
    const html = renderToStaticMarkup(
      <MessageResponse>{markdown}</MessageResponse>
    );

    expect(html).toContain("markdown-body");
    expect(html).toContain("cute-markdown");
    expect(html).not.toContain("cute-markdown-compact");
    expect(html).toContain("<h2");
    expect(html).toContain("<table");
  });

  it("compact 只声明密度，不写组件级字号", () => {
    const html = renderToStaticMarkup(
      <MessageResponse density="compact">{markdown}</MessageResponse>
    );

    expect(html).toContain("cute-markdown-compact");
    expect(html).not.toContain("[&_");
    expect(html).not.toMatch(/text-\[\d+px\]/);
  });

  it("空内容不渲染空状态占位", () => {
    const html = renderToStaticMarkup(<MessageResponse>{""}</MessageResponse>);

    expect(html).not.toContain("暂无内容");
    expect(html).not.toContain("markdown-body");
  });

  it("流式光标只出现一次", () => {
    const streaming = renderToStaticMarkup(
      <MessageResponse isStreaming>{markdown}</MessageResponse>
    );
    const settled = renderToStaticMarkup(
      <MessageResponse>{markdown}</MessageResponse>
    );

    expect((streaming.match(/ai-stream-cursor/g) || []).length).toBe(1);
    expect(settled).not.toContain("ai-stream-cursor");
  });
});
