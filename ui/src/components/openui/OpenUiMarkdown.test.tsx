import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";

vi.mock("./OpenUiRender", () => ({
  OpenUiRender: ({ text }: { text: string }) => (
    <div data-testid="openui-render">{text}</div>
  ),
}));

vi.mock("@/components/ActionPanel/MarkdownRenderer", () => ({
  default: () => null,
}));

import { OpenUiMarkdown } from "./OpenUiMarkdown";

describe("OpenUiMarkdown streaming", () => {
  it("流式中的半截程序继续交给渲染器，不退回准备界面", () => {
    const html = renderToStaticMarkup(
      <OpenUiMarkdown
        content={"]]>openui:content\nroot = Col([title, later])"}
        streaming
        sessionId="session-1"
        messageId="request-1"
      />
    );

    expect(html).toContain("openui-render");
    expect(html).not.toContain("正在准备界面");
  });

  it("最终程序不可渲染且没有安全帧时才显示准备界面", () => {
    const html = renderToStaticMarkup(
      <OpenUiMarkdown
        content={"]]>openui:content\nroot = Col([missing])"}
        sessionId="session-1"
        messageId="request-1"
      />
    );

    expect(html).toContain("正在准备界面");
    expect(html).not.toContain("openui-render");
  });

  it("被截断的程序继续渲染已有部分，不退回源码", () => {
    const html = renderToStaticMarkup(
      <OpenUiMarkdown
        content={"]]>openui:content\nroot = Stack([head\nhead = CardHeader(\"标题\")"}
        sessionId="session-1"
        messageId="request-1"
      />
    );

    expect(html).toContain("openui-render");
    expect(html).not.toContain("正在准备界面");
  });

});
