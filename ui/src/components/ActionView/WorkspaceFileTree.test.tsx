import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import WorkspaceFileTree from "./WorkspaceFileTree";
import type { WorkspaceTreeNode } from "./workspaceFiles";

function fileNodes(count: number): WorkspaceTreeNode[] {
  return Array.from({ length: count }, (_, index) => ({
    kind: "file" as const,
    name: `file-${index}.txt`,
    path: `file-${index}.txt`,
    size: 1,
    file: {
      name: `file-${index}.txt`,
      type: "txt",
      url: `https://example.com/file-${index}.txt`,
    },
  })) as unknown as WorkspaceTreeNode[];
}

describe("WorkspaceFileTree 分页", () => {
  it("大目录默认只渲染一页并给出继续展开入口", () => {
    const html = renderToStaticMarkup(
      <WorkspaceFileTree nodes={fileNodes(60)} />
    );

    expect(html).toContain("file-0.txt");
    expect(html).toContain("file-49.txt");
    expect(html).not.toContain("file-50.txt");
    expect(html).toContain("显示更多（剩余 10）");
  });

  it("小目录不出现分页按钮", () => {
    const html = renderToStaticMarkup(
      <WorkspaceFileTree nodes={fileNodes(10)} />
    );
    expect(html).toContain("file-9.txt");
    expect(html).not.toContain("显示更多");
  });
});

describe("WorkspaceFileTree 懒加载目录", () => {
  const directoryNodes: WorkspaceTreeNode[] = [
    {
      kind: "dir",
      name: "notes",
      path: "notes",
      size: 0,
      children: [
        {
          kind: "file",
          name: "report.md",
          path: "notes/report.md",
          size: 12,
          file: {
            name: "report.md",
            type: "md",
            url: "https://example.com/report.md",
          },
        } as unknown as WorkspaceTreeNode,
      ],
    },
  ];

  it("懒加载模式不自动展开根层目录，避免打开面板就请求所有子目录", () => {
    const collapsed = renderToStaticMarkup(
      <WorkspaceFileTree
        nodes={directoryNodes}
        autoExpandRootDirectories={false}
      />
    );
    expect(collapsed).toContain("notes");
    expect(collapsed).not.toContain("report.md");

    const expanded = renderToStaticMarkup(
      <WorkspaceFileTree nodes={directoryNodes} />
    );
    expect(expanded).toContain("report.md");
  });

  it("tree 语义：tree/treeitem/group、aria-expanded/level 与 roving tabindex", () => {
    const html = renderToStaticMarkup(
      <WorkspaceFileTree nodes={directoryNodes} />
    );
    expect(html).toContain('role="tree"');
    expect(html).toContain('role="group"');
    expect(html).toContain('role="treeitem"');
    expect(html).toContain('aria-expanded="true"');
    expect(html).toContain('aria-level="1"');
    expect(html).toContain('aria-level="2"');
    // 整棵树只有一个 Tab 停靠点（首行），其余行 -1 靠方向键到达
    expect(html.match(/tabindex="0"/g)).toHaveLength(1);
    expect(html).toContain('tabindex="-1"');
  });

  it("深层行宽扣掉缩进，大小列完整不被裁成 26…", () => {
    const html = renderToStaticMarkup(
      <WorkspaceFileTree
        nodes={[
          {
            kind: "dir",
            name: "notes",
            path: "notes",
            size: 26624,
            children: [
              {
                kind: "file",
                name: "report.md",
                path: "notes/report.md",
                size: 26624,
                file: {
                  name: "report.md",
                  type: "md",
                  url: "https://example.com/report.md",
                },
              } as unknown as WorkspaceTreeNode,
            ],
          },
        ]}
      />
    );
    expect(html).toContain("26.0 KB");
    expect(html).toContain("calc(100% - 22px)");
    expect(html).toContain("whitespace-nowrap");
  });

  it("展示目录加载中、失败重试与截断提示", () => {
    const html = renderToStaticMarkup(
      <WorkspaceFileTree
        nodes={directoryNodes}
        directoryStates={
          new Map([
            [
              "notes",
              {
                status: "error" as const,
                truncated: true,
                total: 500,
                error: "network",
              },
            ],
          ])
        }
      />
    );
    expect(html).toContain("network，点击重试");
    expect(html).toContain("仅显示前 500 项");
  });
});

describe("WorkspaceFileTree 右键菜单", () => {
  it("文件行与目录行都是右键菜单触发器", () => {
    const html = renderToStaticMarkup(
      <WorkspaceFileTree
        nodes={[
          {
            kind: "dir",
            name: "notes",
            path: "notes",
            size: 0,
            children: [
              {
                kind: "file",
                name: "report.md",
                path: "notes/report.md",
                size: 12,
                file: { name: "report.md", type: "md", url: "https://example.com/report.md" },
              } as unknown as WorkspaceTreeNode,
            ],
          },
        ]}
      />
    );
    expect(html.match(/data-tree-context-menu="true"/g)).toHaveLength(2);
  });
});
