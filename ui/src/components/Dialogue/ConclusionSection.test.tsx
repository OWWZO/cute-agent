import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import ConclusionSection from "./ConclusionSection";

const htmlFile: CHAT.TFile = {
  name: "report.html",
  url: "https://example.com/preview/report.html",
  type: "html",
  size: 1,
  resourceKey: "report.html",
};

const render = (streaming: boolean, artifactKeys: string[] = ["report.html"]) =>
  renderToStaticMarkup(
    <ConclusionSection
      content="页面已生成。"
      streaming={streaming}
      sessionId="session-1"
      messageId="msg-1"
      artifactKeys={artifactKeys}
      sessionArtifactFiles={[
        htmlFile,
        {
          ...htmlFile,
          name: "extra.txt",
          url: "https://example.com/preview/extra.txt",
          resourceKey: "extra.txt",
        },
      ]}
      onOpenWorkspaceFiles={() => undefined}
    />
  );

describe("ConclusionSection workspace files entry", () => {
  it("终答仍在流式输出时不展示全部文件入口", () => {
    expect(render(true)).not.toContain("全部文件");
  });

  it("终答收口后才展示全部文件入口", () => {
    expect(render(false)).toContain("全部文件");
  });

  it("只读查询没有声明产物时不展示全部文件交付卡", () => {
    expect(render(false, [])).not.toContain("全部文件");
    expect(render(false, [])).not.toContain("交付成果");
  });
});

describe("ConclusionSection turn replay entry", () => {
  it("终答收口后在工具栏提供回放本轮入口", () => {
    const html = renderToStaticMarkup(
      <ConclusionSection
        content="页面已生成。"
        streaming={false}
        sessionId="session-1"
        messageId="msg-1"
        artifactKeys={[]}
        onReplay={() => undefined}
      />
    );
    expect(html).toContain("回放本轮执行轨迹");
  });
});

describe("交付入场去叠加（5.2）", () => {
  it("交付标题不再单独上浮，文件区只剩一次入场", () => {
    const html = render(false);
    expect(html).toContain("交付成果");
    expect(html).not.toContain("cute-stage-in");
    expect(html.match(/cute-delivery-in/g)).toHaveLength(1);
  });
});