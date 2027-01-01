import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import { EmptyState } from "./empty-state";

describe("EmptyState", () => {
  it("renders title, description and action with data-slot", () => {
    const html = renderToStaticMarkup(
      <EmptyState title="Nothing here" description="Try again" action={<button type="button">Retry</button>} />
    );
    expect(html).toContain('data-slot="empty-state"');
    expect(html).toContain("Nothing here");
    expect(html).toContain("Try again");
    expect(html).toContain("Retry");
  });

  it("accepts ReactNode title for page-level empties like 404", () => {
    const html = renderToStaticMarkup(
      <EmptyState title={<span className="text-4xl">404</span>} variant="compact" />
    );
    expect(html).toContain("404");
    expect(html).toContain("py-6");
  });
  it("row 档为行级弱灰文字加行尾动作", () => {
    const html = renderToStaticMarkup(
      <EmptyState
        variant="row"
        title="暂无文件"
        action={<button type="button">清除筛选</button>}
      />
    );
    expect(html).toContain('data-variant="row"');
    expect(html).toContain("暂无文件");
    expect(html).toContain("ml-auto");
    expect(html).not.toContain("<h3");
  });

  it("menu 档只出一行灰字", () => {
    const html = renderToStaticMarkup(
      <EmptyState variant="menu" title="暂无可用模型" />
    );
    expect(html).toContain('data-variant="menu"');
    expect(html).toContain("暂无可用模型");
    expect(html).not.toContain("<h3");
  });

  it("unavailable 档按成因给默认标题与重试动作位", () => {
    const offline = renderToStaticMarkup(
      <EmptyState
        variant="unavailable"
        unavailableKind="offline"
        action={<button type="button">重新加载</button>}
      />
    );
    expect(offline).toContain("当前离线");
    expect(offline).toContain("重新加载");
    const forbidden = renderToStaticMarkup(
      <EmptyState variant="unavailable" unavailableKind="forbidden" />
    );
    expect(forbidden).toContain("没有访问权限");
  });
});
