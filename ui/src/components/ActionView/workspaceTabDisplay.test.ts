import { describe, expect, it } from "vitest";
import {
  disambiguateWorkspaceTabDisplays,
  resolveWorkspaceTabDisplay,
  splitWorkspaceTabTitle,
  truncateTabDirectory,
} from "./workspaceTabDisplay";
import { workspaceTabKey, type WorkspaceTab } from "./workspaceFiles";

function fileTab(): WorkspaceTab {
  return {
    name: "report.pdf",
    type: "pdf",
    url: "https://x/report.pdf",
    relativePath: "out/report.pdf",
  } as unknown as WorkspaceTab;
}

function patchTab(): WorkspaceTab {
  return {
    kind: "source",
    key: "patch:src/a.ts:h1",
    source: {
      type: "patch",
      title: "a.ts",
      path: "src/a.ts",
      patch: "@@ -1 +1,3 @@\n-old line\n+new line\n+another line",
    },
  } as unknown as WorkspaceTab;
}

function agentTab(): WorkspaceTab {
  return {
    kind: "agent",
    key: "agent:tc-1",
    toolCallId: "tc-1",
    title: "继续完善 HTML 页面",
    subagentType: "general-purpose",
    fallbackTool: {},
    fallbackChat: {},
  } as unknown as WorkspaceTab;
}

function directoryTab(): WorkspaceTab {
  return {
    kind: "session-tree",
    key: "session-tree"
  } as unknown as WorkspaceTab;
}

function taskTab(title = "读取 package.json"): WorkspaceTab {
  return {
    kind: "task",
    key: "task:tc-9",
    taskKey: "tc-9",
    title,
    fallbackItem: {
      key: "row-tc-9",
      toolCallId: "tc-9",
      toolName: "Read",
      status: "ok",
      inputText: "",
      outputText: "",
      output: [],
      display: { kind: "text" },
      errorMessage: "",
      truncated: false,
      kind: "generic",
      files: [],
    },
  } as unknown as WorkspaceTab;
}

function desktopTab(): WorkspaceTab {
  return {
    kind: "desktop",
    key: "desktop:tc-1",
    title: "桌面预览",
    streamUrl: "https://desktop.test/live",
  } as unknown as WorkspaceTab;
}

function workspaceHomeTab(): WorkspaceTab {
  return {
    kind: "workspace-home",
    key: "workspace-home",
  } as unknown as WorkspaceTab;
}

describe("resolveWorkspaceTabDisplay", () => {
  it("文件 tab：标题取文件名，图标是类型角标，类型词是扩展名", () => {
    const display = resolveWorkspaceTabDisplay(fileTab());
    expect(display.title).toBe("report.pdf");
    expect(display.icon).toEqual({
      kind: "badge",
      badge: "P"
    });
    expect(display.typeHint).toBe("pdf");
    expect(display.hint).toBe("out/report.pdf");
    expect(display.diffBadge).toBe("");
  });

  it("patch tab：图标按被改文件类型取，变更量单独出 `+A −B`", () => {
    const display = resolveWorkspaceTabDisplay(patchTab());
    expect(display.title).toBe("a.ts");
    // a.ts → code 角标，而不是「补丁」专用图标（对齐 ZCode 的 FileDisplayIcon + diffBadgeLabel）
    expect(display.icon).toEqual({
      kind: "badge",
      badge: "</>"
    });
    expect(display.diffBadge).toBe("+2 −1");
    expect(display.typeHint).toBe("补丁");
    expect(display.hint).toBe("src/a.ts");
  });

  it("子智能体 tab：Bot 图标 + 类型词「子智能体」，副标题是 agent 类型", () => {
    const display = resolveWorkspaceTabDisplay(agentTab());
    expect(display.title).toBe("继续完善 HTML 页面");
    expect(display.icon).toEqual({
      kind: "glyph",
      glyph: "bot"
    });
    expect(display.typeHint).toBe("子智能体");
    expect(display.hint).toBe("general-purpose");
  });

  it("会话树 tab：ListTree 图标 + 固定标题", () => {
    const display = resolveWorkspaceTabDisplay(directoryTab());
    expect(display.title).toBe("会话树");
    expect(display.icon).toEqual({
      kind: "glyph",
      glyph: "list-tree"
    });
    expect(display.typeHint).toBe("会话树");
  });

  it("任务预览 tab：activity 图标 + 类型词「任务」，工具名进 hint", () => {
    // 关键回归：task tab 没有文件身份，不能被当成「没有扩展名的文件」渲染成
    // 文件角标 + 「未命名文件」。
    const display = resolveWorkspaceTabDisplay(taskTab());
    expect(display.title).toBe("读取 package.json");
    expect(display.icon).toEqual({
      kind: "glyph",
      glyph: "activity"
    });
    expect(display.typeHint).toBe("任务");
    expect(display.hint).toBe("Read");
    expect(display.diffBadge).toBe("");
  });

  it("任务 tab 缺标题时兜底为「任务预览」，不会渲染空标题", () => {
    const display = resolveWorkspaceTabDisplay(taskTab(""));
    expect(display.title).toBe("任务预览");
    expect(display.typeHint).toBe("任务");
  });

  it("桌面预览 tab：monitor 图标 + 类型词「桌面」", () => {
    const display = resolveWorkspaceTabDisplay(desktopTab());
    expect(display.title).toBe("桌面预览");
    expect(display.icon).toEqual({
      kind: "glyph",
      glyph: "monitor"
    });
    expect(display.typeHint).toBe("桌面");
    expect(display.diffBadge).toBe("");
  });

  it("工作区首页：folder 图标 + 固定标题", () => {
    const display = resolveWorkspaceTabDisplay(workspaceHomeTab());
    expect(display.title).toBe("工作区");
    expect(display.icon).toEqual({
      kind: "glyph",
      glyph: "folder"
    });
    expect(display.typeHint).toBe("工作区");
  });

  it("key 与 workspaceTabKey 一致 —— 条上与浮层用同一个身份", () => {
    for (const tab of [
      fileTab(),
      patchTab(),
      agentTab(),
      directoryTab(),
      taskTab(),
      desktopTab(),
      workspaceHomeTab(),
    ]) {
      expect(resolveWorkspaceTabDisplay(tab).key).toBe(workspaceTabKey(tab));
    }
  });

  it("同名文件标签目录前置区分，标题本身不带会被截断的后缀", () => {
    const tabs = [
      { name: "report.md", type: "md", url: "https://x/a", relativePath: "docs/report.md" },
      { name: "report.md", type: "md", url: "https://x/b", relativePath: "out/report.md" },
      { name: "chart.png", type: "png", url: "https://x/c", relativePath: "out/chart.png" },
    ] as unknown as WorkspaceTab[];
    const displays = disambiguateWorkspaceTabDisplays(
      tabs.map((tab) => resolveWorkspaceTabDisplay(tab))
    );
    // 目录单独成段且渲染在标题前（shrink-0 完整可见），
    // 截断只吃文件名尾部，不再把区分信息截掉。
    expect(displays.map((d) => d.title)).toEqual([
      "report.md",
      "report.md",
      "chart.png",
    ]);
    expect(displays.map((d) => d.directory)).toEqual([
      "docs",
      "out",
      undefined,
    ]);
    expect(displays[0].hint).toBe("docs/report.md");
  });

  it("同名且父目录也撞名时目录段退到更完整的父路径", () => {
    const tabs = [
      { name: "report.md", type: "md", url: "https://x/a", relativePath: "a/docs/report.md" },
      { name: "report.md", type: "md", url: "https://x/b", relativePath: "b/docs/report.md" },
    ] as unknown as WorkspaceTab[];
    const displays = disambiguateWorkspaceTabDisplays(
      tabs.map((tab) => resolveWorkspaceTabDisplay(tab))
    );
    expect(displays.map((d) => d.directory)).toEqual(["a/docs", "b/docs"]);
  });

  it("长目录只留有区分度的尾部，不挤掉文件名预算", () => {
    const tabs = [
      {
        name: "report.md",
        type: "md",
        url: "https://x/a",
        relativePath: "very-long-project-directory-30b/report.md",
      },
      {
        name: "report.md",
        type: "md",
        url: "https://x/b",
        relativePath: "very-long-project-directory-30c/report.md",
      },
    ] as unknown as WorkspaceTab[];
    const displays = disambiguateWorkspaceTabDisplays(
      tabs.map((tab) => resolveWorkspaceTabDisplay(tab))
    );
    expect(displays.map((d) => d.directory)).toEqual(["…30b", "…30c"]);
    // 完整路径仍在 hint 里供 tooltip / 可访问名，不因截断丢失。
    expect(displays[0].hint).toBe(
      "very-long-project-directory-30b/report.md"
    );
  });

  it("目录尾部仍撞名时放宽预算直到能区分，而不是只加序号", () => {
    const tabs = [
      {
        name: "report.md",
        type: "md",
        url: "https://x/a",
        relativePath: "alpha-very-long-shared-tail/report.md",
      },
      {
        name: "report.md",
        type: "md",
        url: "https://x/b",
        relativePath: "beta-very-long-shared-tail/report.md",
      },
    ] as unknown as WorkspaceTab[];
    const displays = disambiguateWorkspaceTabDisplays(
      tabs.map((tab) => resolveWorkspaceTabDisplay(tab))
    );
    expect(displays[0].directory).not.toBe(displays[1].directory);
    expect(displays[0].directory).toContain("alpha");
    expect(displays[1].directory).toContain("beta");
  });

  it("truncateTabDirectory：短目录原样，长路径留尾段", () => {
    expect(truncateTabDirectory("docs")).toBe("docs");
    expect(truncateTabDirectory("a/b/docs")).toBe("a/b/docs");
    expect(truncateTabDirectory("packages/frontend/src/components")).toBe(
      "…components"
    );
  });

  it("splitWorkspaceTabTitle：扩展名单独保留，截断只吃主干", () => {
    expect(splitWorkspaceTabTitle("report.md")).toEqual({
      stem: "report",
      extension: ".md",
    });
    expect(splitWorkspaceTabTitle("archive.tar.gz")).toEqual({
      stem: "archive.tar",
      extension: ".gz",
    });
    expect(splitWorkspaceTabTitle(".gitignore")).toEqual({
      stem: ".gitignore",
      extension: "",
    });
    expect(splitWorkspaceTabTitle("README")).toEqual({
      stem: "README",
      extension: "",
    });
    expect(splitWorkspaceTabTitle("v1.2 计划")).toEqual({
      stem: "v1.2 计划",
      extension: "",
    });
  });

  it("标题缺失时有兜底文案，不会渲染出空标题", () => {
    const display = resolveWorkspaceTabDisplay({name: "",} as unknown as WorkspaceTab);
    expect(display.title).toBe("未命名文件");
  });
});
