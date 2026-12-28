import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, describe, expect, it } from "vitest";
import { ToolArgStreamCard } from "./ToolArgStreamCard";
import { ToolArgStreamPreview } from "./ToolArgStreamPreview";
import {
  resetToolCardOpenState,
  setToolCardOpen,
} from "./toolCardOpenState";

afterEach(() => {
  resetToolCardOpenState();
});

describe("ToolArgStreamCard 生成计数 chip", () => {
  it("折叠态报已生成行数，数字走 FlipMetricValue", () => {
    const html = renderToStaticMarkup(
      <ToolArgStreamCard
        icon={null}
        name="Write"
        summary="demo.py"
        chipMetric={{ kind: "lines", value: 128 }}
        text={"line 1\nline 2"}
        textIsDecodedBody
        streaming
        testId="card-chip-lines"
      />
    );
    expect(html).toContain('data-testid="tool-arg-stream-chip"');
    expect(html).toContain('title="已生成 128 行"');
    expect(html).toContain('aria-label="128"');
    expect(html).toContain("已生成");
    expect(html).toContain("行");
    // 折叠态不摊正文
    expect(html).not.toContain("line 1");
  });

  it("pending 只报状态不报数字", () => {
    const html = renderToStaticMarkup(
      <ToolArgStreamCard
        icon={null}
        name="Write"
        chipMetric={{ kind: "pending", value: 0 }}
        text=""
        streaming
        testId="card-chip-pending"
      />
    );
    expect(html).toContain("生成中…");
    expect(html).not.toContain("已生成");
  });
});
describe("ToolArgStreamCard 展开预览", () => {
  it("喂解码正文且只渲染尾部 200 行，上方明示省略行数", () => {
    setToolCardOpen("card-open-tail", true);
    const body = Array.from(
      { length: 250 },
      (_, i) => `line ${i + 1}`
    ).join("\n");
    const html = renderToStaticMarkup(
      <ToolArgStreamCard
        icon={null}
        name="Write"
        summary="big.py"
        chipMetric={{ kind: "lines", value: 250 }}
        text={body}
        textIsDecodedBody
        streaming={false}
        testId="card-open-tail"
      />
    );
    expect(html).toContain("内容");
    expect(html).toContain('data-testid="tool-arg-stream-omitted"');
    expect(html).toContain("已省略前 50 行");
    expect(html).toContain("line 51");
    expect(html).toContain("line 250");
    expect(html).not.toContain(">line 1<");
    expect(html).not.toContain(">line 50<");
  });

  it("150 行在窗口内：全文渲染、无省略提示", () => {
    const body = Array.from(
      { length: 150 },
      (_, i) => `line ${i + 1}`
    ).join("\n");
    const html = renderToStaticMarkup(
      <ToolArgStreamPreview
        text={body}
        label="内容"
        streaming={false}
        formatJson={false}
      />
    );
    expect(html).not.toContain("tool-arg-stream-omitted");
    expect(html).toContain("line 1");
    expect(html).toContain("line 150");
  });

  it("解码正文恰好是 JSON 时不被当参数美化重排", () => {
    const html = renderToStaticMarkup(
      <ToolArgStreamPreview
        text='{"a":1}'
        label="内容"
        streaming={false}
        formatJson={false}
      />
    );
    expect(html).toContain("{&quot;a&quot;:1}");
    expect(html).not.toContain("&quot;a&quot;: 1");
  });
});

describe("ToolArgStreamCard 分档展开", () => {
  it("第一档默认半展开：正文可见且预览带半展开封顶类", () => {
    const html = renderToStaticMarkup(
      <ToolArgStreamCard
        icon={null}
        name="写入"
        summary="demo.py"
        chipMetric={{ kind: "lines", value: 2 }}
        text={"line 1\nline 2"}
        textIsDecodedBody
        streaming
        defaultOpen
        testId="card-primary-open"
      />
    );
    expect(html).toContain('aria-expanded="true"');
    expect(html).toContain("line 1");
    expect(html).toContain("is-half-expanded");
  });

  it("用户手动折叠后重挂不强行再展开（持久表优先于默认展开）", () => {
    setToolCardOpen("card-manual-fold", false);
    const html = renderToStaticMarkup(
      <ToolArgStreamCard
        icon={null}
        name="写入"
        summary="demo.py"
        chipMetric={{ kind: "lines", value: 2 }}
        text={"line 1\nline 2"}
        textIsDecodedBody
        streaming
        defaultOpen
        testId="card-manual-fold"
      />
    );
    expect(html).toContain('aria-expanded="false"');
    expect(html).not.toContain("line 1");
  });

  it("第二档只报摘要行：无计数、无展开按钮、无预览", () => {
    const html = renderToStaticMarkup(
      <ToolArgStreamCard
        icon={null}
        name="搜索"
        summary="Controller 路由"
        text="Controller 路由"
        streaming
        expandable={false}
        testId="card-secondary"
      />
    );
    expect(html).toContain("Controller 路由");
    expect(html).not.toContain("tool-arg-stream-chip");
    expect(html).not.toContain("aria-expanded");
    expect(html).not.toContain("tool-arg-stream-preview");
  });
});
