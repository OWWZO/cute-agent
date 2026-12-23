import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import {
  BrowserThumb,
  McpNodeLink,
  MessageTrack,
  ReadLineDashes,
  TOOL_STAGGER_CAP,
  toolStaggerStyle,
} from "./ToolContentMotion";

describe("toolStaggerStyle", () => {
  it("延迟序号封顶，长列表尾部不无限等", () => {
    expect(toolStaggerStyle(0)).toEqual({ "--tool-stagger-i": 0 });
    expect(toolStaggerStyle(3)).toEqual({ "--tool-stagger-i": 3 });
    expect(toolStaggerStyle(999)).toEqual({
      "--tool-stagger-i": TOOL_STAGGER_CAP,
    });
    expect(toolStaggerStyle(-2)).toEqual({ "--tool-stagger-i": 0 });
  });
});

describe("ReadLineDashes", () => {
  it("运行中只亮横线不报假行数，拿到真实行数才报数", () => {
    const running = renderToStaticMarkup(<ReadLineDashes running />);
    expect(running).toContain("is-running");
    expect(running).toContain("正在读取");
    expect(running).not.toContain("行</span>");

    const done = renderToStaticMarkup(
      <ReadLineDashes running={false} lineCount={42} />
    );
    expect(done).toContain("已读取 42 行");
    expect(done).not.toContain("is-running");
  });
});

describe("MessageTrack", () => {
  it("状态决定光点位置语义：传递中 / 已达目标 / 失败停起点", () => {
    expect(renderToStaticMarkup(<MessageTrack status="running" />)).toContain(
      "is-running"
    );
    expect(renderToStaticMarkup(<MessageTrack status="ok" />)).toContain(
      "is-ok"
    );
    expect(renderToStaticMarkup(<MessageTrack status="error" />)).toContain(
      "is-error"
    );
  });
});

describe("McpNodeLink", () => {
  it("画 server→tool 节点；只有真实百分比才画进度条且钳制范围", () => {
    const noPercent = renderToStaticMarkup(
      <McpNodeLink serverLabel="github" toolLabel="search" status="running" />
    );
    expect(noPercent).toContain("github");
    expect(noPercent).toContain("search");
    expect(noPercent).not.toContain("progressbar");

    const withPercent = renderToStaticMarkup(
      <McpNodeLink
        serverLabel="github"
        toolLabel="search"
        status="running"
        progressPercent={140}
      />
    );
    expect(withPercent).toContain('aria-valuenow="100"');
    expect(withPercent).toContain("width:100%");
  });
});

describe("BrowserThumb", () => {
  it("只放真实标题/URL/步骤数，无数据不渲染假缩略", () => {
    expect(
      renderToStaticMarkup(
        <BrowserThumb stepsTotal={0} stepsDone={0} running={false} />
      )
    ).toBe("");

    const html = renderToStaticMarkup(
      <BrowserThumb
        pageTitle="示例页面"
        url="https://example.com/a"
        stepsTotal={3}
        stepsDone={1}
        running
      />
    );
    expect(html).toContain("https://example.com/a");
    expect(html).toContain("示例页面");
    expect(html).toContain("步骤 1/3");
    expect(html).toContain("is-done");
    expect(html).toContain("is-active");
  });
});
