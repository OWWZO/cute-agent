import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import { SessionRowSkeleton, Skeleton, WorkspaceShellSkeleton } from "./skeleton";

describe("Skeleton", () => {
  it("骨架块 aria-hidden 且走 shimmer 类", () => {
    const html = renderToStaticMarkup(<Skeleton className="h-3 w-10" />);
    expect(html).toContain("cute-skeleton");
    expect(html).toContain('aria-hidden="true"');
  });

  it("会话骨架有 status 语义且行数可控", () => {
    const html = renderToStaticMarkup(<SessionRowSkeleton count={2} />);
    expect(html).toContain('role="status"');
    expect(html).toContain("会话列表加载中");
    expect(html.match(/cute-skeleton/g)).toHaveLength(4);
  });

  it("工作区外壳骨架先摆好侧栏与内容框，且只有一种加载反馈", () => {
    const html = renderToStaticMarkup(<WorkspaceShellSkeleton />);
    expect(html).toContain('role="status"');
    expect(html).toContain("正在打开工作台");
    expect(html).not.toContain("cute-spinner");
    expect(html.match(/cute-skeleton/g)!.length).toBeGreaterThanOrEqual(8);
  });
});
