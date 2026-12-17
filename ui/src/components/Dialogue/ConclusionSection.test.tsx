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

const render = (streaming: boolean) =>
  renderToStaticMarkup(
    <ConclusionSection
      content="页面已生成。"
      streaming={streaming}
      sessionId="session-1"
      messageId="msg-1"
      artifactKeys={[]}
      sessionArtifactFiles={[htmlFile]}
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
