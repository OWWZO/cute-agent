import { describe, expect, it, vi } from "vitest";

import {
  SESSION_TREE_TAB_KEY,
  WORKSPACE_HOME_TAB_KEY,
  agentTabKey,
  buildWorkspaceTree,
  collectWorkspaceFiles,
  collectWorkspaceTreeFiles,
  createWorkspaceHomeTab,
  desktopTabKey,
  findWorkspaceFileByPath,
  isAgentTab,
  isDesktopTab,
  isSessionTreeTab,
  isSourceTab,
  isTaskTab,
  isWorkspaceHomeTab,
  mergeRestoredWorkspaceTabs,
  removeWorkspaceTab,
  resolveWorkspaceFileByPathWithStat,
  resolveWorkspacePaneMode,
  tabPreviewFileKey,
  taskTabKey,
  upsertWorkspaceTab,
  workspaceFileKey,
  workspaceTabKey,
  type WorkspaceSourceTab,
  type WorkspaceTab,
} from "./workspaceFiles";
import { toWorkspaceItem } from "@/conversation/render/workspaceItem";
import { toToolCardModel } from "@/conversation/render/toolCardModel";
import type { ConversationRow } from "@/conversation/protocol/rows";

function file(
  name: string,
  relativePath = name,
  overrides: Partial<CHAT.TFile> = {}
): CHAT.TFile {
  return {
    name,
    relativePath,
    url: `https://files.test/${relativePath}`,
    type: name.split(".").pop() || "",
    size: 1,
    ...overrides,
  };
}

function taskTab(
  taskKey: string,
  primaryFileKey?: string
): WorkspaceTab {
  const row: ConversationRow = {
    protocolVersion: "3.0",
    rowId: `row-${taskKey}`,
    entityId: `row-${taskKey}`,
    sessionId: "session-1",
    runId: "req-1",
    turnId: "req-1",
    kind: "toolCall",
    status: "COMPLETED",
    orderKey: 1,
    createdAt: "2026-12-17T09:00:00Z",
    updatedAt: "2026-12-17T09:00:00Z",
    payload: {
      toolName: "Write",
      status: "success",
      output: {
        text: "",
        display: {
          kind: "artifacts",
          summary: "page.html",
          files: [{ name: "page.html", path: "out/page.html" }],
        },
      },
    },
  };
  return {
    kind: "task",
    key: taskTabKey(taskKey),
    taskKey,
    title: "page.html",
    fallbackItem: toWorkspaceItem(toToolCardModel(row)),
    primaryFileKey,
  };
}

const fileTab = (openedAt: number): WorkspaceTab =>
  ({
    name: "page.html",
    type: "html",
    url: "https://files.test/out/page.html",
    resourceKey: "workspace/out/page.html",
    relativePath: "out/page.html",
    openedAt,
  }) as unknown as WorkspaceTab;

describe("workspace 文件清单", () => {
  it("只保留带身份的文件，并按版本覆盖旧快照", () => {
    const files = collectWorkspaceFiles([
      file("report.md", "reports/report.md", { url: "https://files.test/old" }),
      file("notes.md", "notes.md"),
      file("report.md", "reports/report.md", {
        url: "https://files.test/new",
        version: "v2",
      }),
    ]);

    expect(files.map((item) => item.name)).toEqual(["report.md", "notes.md"]);
    expect(files[0]?.url).toBe("https://files.test/new");
  });

  it("没有身份的条目直接丢弃，不制造幽灵文件", () => {
    expect(
      collectWorkspaceFiles([
        { name: "", type: "", url: "", size: 0 },
      ])
    ).toEqual([]);
  });

  it("文件身份优先相对路径，其次 resourceKey / URL", () => {
    expect(workspaceFileKey(file("a.md", "docs/a.md"))).toBe("docs/a.md");
    expect(
      workspaceFileKey({
        name: "a.md",
        url: "https://files.test/a.md",
        resourceKey: "workspace/a.md",
      })
    ).toBe("workspace/a.md");
    expect(
      workspaceFileKey({
        name: "a.md",
        url: "https://files.test/a.md",
      })
    ).toBe("https://files.test/a.md");
  });

  it("只按 homePath 精确映射，不做后缀猜测", () => {
    const files = [file("main.ts", "workspace/src/app/main.ts")];
    expect(
      findWorkspaceFileByPath(files, "workspace/src/app/main.ts")?.name
    ).toBe("main.ts");
    // 旧 workspace 根相对（缺 workspace/ 前缀）是确定映射，补前缀命中；
    // 宿主绝对 / 后缀命中不猜。
    expect(findWorkspaceFileByPath(files, "src/app/main.ts")?.name).toBe("main.ts");
    expect(
      findWorkspaceFileByPath(files, "/home/user/workspace/src/app/main.ts")
    ).toBeUndefined();
    expect(findWorkspaceFileByPath(files, "workspace/src/other.ts")).toBeUndefined();
  });

  it("同名文件分布在不同目录时建成目录树", () => {
    const files = collectWorkspaceFiles([
      file("index.html", "site/index.html"),
      file("style.css", "site/css/style.css"),
      file("style.css", "site/theme/style.css"),
    ]);

    const tree = buildWorkspaceTree(files);
    expect(tree).toHaveLength(1);
    const root = tree[0];
    if (root?.kind !== "dir") {
      throw new Error("expected directory root");
    }
    expect(root.name).toBe("site");
    expect(root.children.map((child) => child.name).sort()).toEqual([
      "css",
      "index.html",
      "theme",
    ]);
    expect(collectWorkspaceTreeFiles(tree)).toHaveLength(3);
  });
});

describe("resolveWorkspaceFileByPathWithStat", () => {
  const entry = (relativePath: string) => ({
    relativePath,
    name: relativePath.split("/").pop() || "",
    directory: false,
    size: 12,
    modifiedAt: 1,
    previewUrl: `https://files.test/${relativePath}`,
    downloadUrl: `https://files.test/${relativePath}?download=1`,
  });

  it("内存目录命中时直接返回，不再 stat", async () => {
    const stat = vi.fn(async () => entry("other.html"));

    const hit = await resolveWorkspaceFileByPathWithStat(
      [file("random-page.html", "workspace/out/random-page.html")],
      "workspace/out/random-page.html",
      stat
    );

    expect(hit?.relativePath).toBe("workspace/out/random-page.html");
    expect(stat).not.toHaveBeenCalled();
  });

  it("未命中时按精确路径 stat，命中后返回产物", async () => {
    const stat = vi.fn(async (relativePath: string) =>
      relativePath === "workspace/out/random-page.html"
        ? entry("workspace/out/random-page.html")
        : null
    );

    const hit = await resolveWorkspaceFileByPathWithStat(
      [],
      "workspace/out/random-page.html",
      stat
    );

    expect(stat).toHaveBeenCalledWith("workspace/out/random-page.html");
    expect(hit?.relativePath).toBe("workspace/out/random-page.html");
  });

  it("stat 没有命中才是真的不存在", async () => {
    const stat = vi.fn(async () => null);

    await expect(
      resolveWorkspaceFileByPathWithStat(
        [],
        "workspace/out/random-page.html",
        stat
      )
    ).resolves.toBeUndefined();
    expect(stat).toHaveBeenCalled();
  });

  it("刚写完的文件索引晚一拍时，有界重试可以等到它", async () => {
    let calls = 0;
    const stat = vi.fn(async (relativePath: string) => {
      calls += 1;
      return calls === 1 || relativePath !== "workspace/out/random-page.html"
        ? null
        : entry("workspace/out/random-page.html");
    });

    const hit = await resolveWorkspaceFileByPathWithStat(
      [],
      "workspace/out/random-page.html",
      stat,
      { attempts: 2, retryDelayMs: 0 }
    );

    expect(hit?.relativePath).toBe("workspace/out/random-page.html");
  });

  it("stat 失败不抛错，交给调用方走降级提示", async () => {
    const stat = vi.fn(async () => {
      throw new Error("network");
    });

    await expect(
      resolveWorkspaceFileByPathWithStat(
        [],
        "workspace/out/random-page.html",
        stat
      )
    ).resolves.toBeUndefined();
  });
});

describe("workspace tab 身份", () => {
  const patchTab = (patch: string): WorkspaceSourceTab => ({
    kind: "source",
    key: `patch:src/a.ts:${patch}`,
    source: { type: "patch", title: "a.ts", path: "src/a.ts", patch },
  });

  it("文件 tab 用产物身份，source tab 用自身键", () => {
    const tab = {
      name: "a.ts",
      resourceKey: "workspace/a.ts",
    } as unknown as WorkspaceTab;
    expect(isSourceTab(tab)).toBe(false);
    expect(workspaceTabKey(tab)).toBe("workspace/a.ts");

    const source = patchTab("@@ -1 +1 @@");
    expect(isSourceTab(source)).toBe(true);
    expect(workspaceTabKey(source)).toBe(source.key);
    // 关键回归：source tab 没有 url / resourceKey，不能被当成空 key 而互相覆盖
    expect(workspaceTabKey(source)).not.toBe("");
  });

  it("同标题的不同 source tab 仍然是两个身份", () => {
    const first = patchTab("@@ -1 +1 @@\n-a\n+b");
    const second = patchTab("@@ -9 +9 @@\n-c\n+d");
    expect(workspaceTabKey(first)).not.toBe(workspaceTabKey(second));
  });

  it("source tab 永远不会与文件 tab 撞键", () => {
    const fileTabA = {
      name: "a.ts",
      resourceKey: "workspace/a.ts",
    } as unknown as WorkspaceTab;
    const source = patchTab("@@ -1 +1 @@");
    expect(workspaceTabKey(fileTabA)).not.toBe(workspaceTabKey(source));
  });
});

describe("resolveWorkspacePaneMode", () => {
  it("没有选中的 tab 时是 empty —— 仅作瞬时态，由工作区首页兜底", () => {
    expect(resolveWorkspacePaneMode(undefined)).toBe("empty");
  });

  it("按选中 tab 的类型分派", () => {
    const home = {
      kind: "workspace-home",
      key: WORKSPACE_HOME_TAB_KEY,
    } as unknown as WorkspaceTab;
    const source = {
      kind: "source",
      key: "patch:src/a.ts:h1",
      source: { type: "patch", title: "a.ts", patch: "@@ -1 +1 @@" },
    } as unknown as WorkspaceTab;
    const plainFile = {
      name: "report.md",
      type: "md",
      url: "https://x/report.md",
    } as unknown as WorkspaceTab;
    const desktop = {
      kind: "desktop",
      key: desktopTabKey("tc-desktop"),
      title: "桌面预览",
      streamUrl: "https://desktop.test/live",
    } as unknown as WorkspaceTab;
    const agent = {
      kind: "agent",
      key: agentTabKey("tc-1"),
      toolCallId: "tc-1",
      title: "子智能体",
      previewRef: { rowId: "r", toolCallId: "tc-1", toolName: "agent", status: "ok" },
      fallbackModel: {},
    } as unknown as WorkspaceTab;
    const directory = {
      kind: "session-tree",
      key: SESSION_TREE_TAB_KEY,
    } as unknown as WorkspaceTab;

    expect(resolveWorkspacePaneMode(home)).toBe("workspace-home");
    expect(resolveWorkspacePaneMode(source)).toBe("source");
    expect(resolveWorkspacePaneMode(plainFile)).toBe("file");
    expect(resolveWorkspacePaneMode(taskTab("t-1"))).toBe("task");
    expect(resolveWorkspacePaneMode(desktop)).toBe("desktop");
    expect(resolveWorkspacePaneMode(agent)).toBe("agent");
    expect(resolveWorkspacePaneMode(directory)).toBe("session-tree");
  });
});

describe("各类 tab 身份互不撞键", () => {
  it("agent / task / desktop / 目录 / 文件 / source 各自独立", () => {
    const agentTab = {
      kind: "agent",
      key: agentTabKey("tc-1"),
      toolCallId: "tc-1",
      title: "子智能体",
      previewRef: { rowId: "r", toolCallId: "tc-1", toolName: "agent", status: "ok" },
      fallbackModel: {},
    } as unknown as WorkspaceTab;
    const directoryTab = {
      kind: "session-tree",
      key: SESSION_TREE_TAB_KEY,
    } as unknown as WorkspaceTab;
    const desktopTab = {
      kind: "desktop",
      key: desktopTabKey("tc-1"),
      title: "桌面预览",
      streamUrl: "https://desktop.test/live",
    } as unknown as WorkspaceTab;
    const sourceTab = {
      kind: "source",
      key: "patch:src/a.ts:h1",
      source: { type: "patch", title: "a.ts", patch: "@@ -1 +1 @@" },
    } as unknown as WorkspaceTab;
    const plainFileTab = {
      name: "a.ts",
      resourceKey: "workspace/a.ts",
    } as unknown as WorkspaceTab;

    const keys = [
      workspaceTabKey(agentTab),
      workspaceTabKey(taskTab("t-1")),
      workspaceTabKey(desktopTab),
      workspaceTabKey(directoryTab),
      workspaceTabKey(sourceTab),
      workspaceTabKey(plainFileTab),
    ];
    expect(new Set(keys).size).toBe(keys.length);

    expect(isAgentTab(agentTab)).toBe(true);
    expect(isTaskTab(agentTab)).toBe(false);
    expect(isDesktopTab(agentTab)).toBe(false);
    expect(isSessionTreeTab(directoryTab)).toBe(true);
    expect(tabPreviewFileKey(desktopTab)).toBe("");
  });

  it("工作区首页是单例，且不参与产物预览合并", () => {
    const home = {
      kind: "workspace-home",
      key: WORKSPACE_HOME_TAB_KEY,
    } as unknown as WorkspaceTab;

    expect(isWorkspaceHomeTab(home)).toBe(true);
    expect(workspaceTabKey(home)).toBe(WORKSPACE_HOME_TAB_KEY);
    expect(tabPreviewFileKey(home)).toBe("");
  });
});

describe("removeWorkspaceTab：关掉预览标签后的兜底", () => {
  it("关掉最后一个预览标签后补上工作区首页，而不是变成空列表", () => {
    const preview = fileTab(1);
    const result = removeWorkspaceTab(
      [preview],
      workspaceTabKey(preview),
      workspaceTabKey(preview),
      123
    );

    expect(result).not.toBeNull();
    expect(result?.tabs).toHaveLength(1);
    expect(isWorkspaceHomeTab(result!.tabs[0]!)).toBe(true);
    expect(result?.selectedKey).toBe(WORKSPACE_HOME_TAB_KEY);
    expect((result?.tabs[0] as { openedAt?: number }).openedAt).toBe(123);
  });

  it("已有工作区首页时，关掉最后一个预览标签只选中首页，不重复补一个", () => {
    const home = createWorkspaceHomeTab(10);
    const preview = fileTab(20);
    const result = removeWorkspaceTab(
      [home, preview],
      workspaceTabKey(preview),
      workspaceTabKey(preview),
      123
    );

    expect(result?.tabs).toHaveLength(1);
    expect(result?.tabs[0]).toBe(home);
    expect(result?.selectedKey).toBe(WORKSPACE_HOME_TAB_KEY);
  });

  it("关闭当前标签时优先选中右邻，没有右邻再选左邻", () => {
    const first = {
      ...fileTab(1),
      relativePath: "a.txt",
      name: "a.txt",
    } as WorkspaceTab;
    const second = {
      ...fileTab(2),
      relativePath: "b.txt",
      name: "b.txt",
    } as WorkspaceTab;
    const third = {
      ...fileTab(3),
      relativePath: "c.txt",
      name: "c.txt",
    } as WorkspaceTab;

    expect(
      removeWorkspaceTab([first, second, third], "b.txt", "b.txt")?.selectedKey
    ).toBe("c.txt");
    expect(
      removeWorkspaceTab([first, second, third], "c.txt", "c.txt")?.selectedKey
    ).toBe("b.txt");
  });

  it("关闭非当前标签时保持当前选中项不变", () => {
    const first = {
      ...fileTab(1),
      relativePath: "a.txt",
      name: "a.txt",
    } as WorkspaceTab;
    const second = {
      ...fileTab(2),
      relativePath: "b.txt",
      name: "b.txt",
    } as WorkspaceTab;
    const result = removeWorkspaceTab([first, second], "b.txt", "a.txt");

    expect(result?.tabs).toEqual([second]);
    expect(result?.selectedKey).toBe("b.txt");
  });
});

describe("upsertWorkspaceTab：同一个文件只留一个预览 tab", () => {
  it("任务 tab 正预览同一文件时，文件 tab 就地顶替它", () => {
    const other = {
      name: "a.md",
      resourceKey: "workspace/a.md",
    } as unknown as WorkspaceTab;
    const next = upsertWorkspaceTab(
      [taskTab("t-1", "out/page.html"), other],
      fileTab(1)
    );

    expect(next).toHaveLength(2);
    expect(next.map((tab) => workspaceTabKey(tab))).toEqual([
      "out/page.html",
      "workspace/a.md",
    ]);
    expect(isTaskTab(next[0])).toBe(false);
  });

  it("反过来也成立：文件 tab 已开着时，任务 tab 顶替它", () => {
    const next = upsertWorkspaceTab(
      [fileTab(1)],
      taskTab("t-1", "out/page.html")
    );
    expect(next).toHaveLength(1);
    expect(isTaskTab(next[0])).toBe(true);
    expect(workspaceTabKey(next[0])).toBe("task:t-1");
  });

  it.each([
    ["artifacts 生图", "output/cat_on_moon.jpg"],
    ["table 问数 CSV", "output/query.csv"],
    ["deep_search 最终报告", "reports/research.md"],
    ["终答 Markdown 图片", "output/final.png"],
  ])(
    "%s：任务 tab 与文件 tab 两种打开顺序都只剩一个",
    (_label, relativePath) => {
      const fileFor = (): WorkspaceTab =>
        ({
          name: relativePath.split("/").pop(),
          type: relativePath.split(".").pop(),
          url: `https://files.test/${relativePath}`,
          relativePath,
          openedAt: 1,
        }) as unknown as WorkspaceTab;

      const taskFirst = upsertWorkspaceTab(
        [taskTab("t-primary", relativePath)],
        fileFor()
      );
      expect(taskFirst).toHaveLength(1);
      expect(isTaskTab(taskFirst[0])).toBe(false);
      expect(workspaceTabKey(taskFirst[0])).toBe(relativePath);

      const fileFirst = upsertWorkspaceTab(
        [fileFor()],
        taskTab("t-primary", relativePath)
      );
      expect(fileFirst).toHaveLength(1);
      expect(isTaskTab(fileFirst[0])).toBe(true);
      expect(tabPreviewFileKey(fileFirst[0])).toBe(relativePath);
    }
  );

  it("预览别的文件的任务 tab 与文件 tab 并存", () => {
    expect(
      upsertWorkspaceTab([taskTab("t-2", "out/other.html")], fileTab(1))
    ).toHaveLength(2);
  });

  it("同一个文件 / 任务重复打开仍然只有一个 tab", () => {
    const once = upsertWorkspaceTab([], fileTab(1));
    expect(upsertWorkspaceTab(once, fileTab(2))).toHaveLength(1);

    const first = upsertWorkspaceTab([], {
      ...taskTab("t-1", "out/page.html"),
      openedAt: 111,
    } as WorkspaceTab);
    const second = upsertWorkspaceTab(first, {
      ...taskTab("t-1", "out/page.html"),
      openedAt: 222,
    } as WorkspaceTab);
    expect(second).toHaveLength(1);
    expect(workspaceTabKey(second[0])).toBe("task:t-1");
    // 本函数只做「位置合并」：tab 对象整体用最新的那个。
    expect((second[0] as { openedAt?: number }).openedAt).toBe(222);
  });

  it("source tab 允许与文件 tab 并存", () => {
    const patch = {
      kind: "source",
      key: "patch:out/page.html:h1",
      source: { type: "patch", title: "page.html", patch: "@@ -1 +1 @@" },
    } as unknown as WorkspaceTab;
    const next = upsertWorkspaceTab([patch], fileTab(1));
    expect(next).toHaveLength(2);
    expect(isSourceTab(next[0])).toBe(true);
  });

  it("tabPreviewFileKey：文件 tab 是它自己，任务 tab 是主产物，其余为空串", () => {
    expect(tabPreviewFileKey(fileTab(1))).toBe("out/page.html");
    expect(tabPreviewFileKey(taskTab("t-1", "out/page.html"))).toBe(
      "out/page.html"
    );
    expect(
      tabPreviewFileKey({
        kind: "session-tree",
        key: SESSION_TREE_TAB_KEY,
      } as WorkspaceTab)
    ).toBe("");
    expect(tabPreviewFileKey(taskTab("t-9"))).toBe("");
  });
});

describe("mergeRestoredWorkspaceTabs", () => {
  it("恢复存档与已打开交付合并去重，不丢存档也不累积重复标签", () => {
    const archived = [
      createWorkspaceHomeTab(1),
      file("a.md", "workspace/a.md"),
      file("report.md", "workspace/report.md"),
    ] as WorkspaceTab[];
    const current = [
      file("report.md", "workspace/report.md"),
      file("chart.png", "workspace/chart.png"),
    ] as WorkspaceTab[];
    const merged = mergeRestoredWorkspaceTabs(current, archived);
    expect(merged.map((tab) => workspaceTabKey(tab))).toEqual([
      WORKSPACE_HOME_TAB_KEY,
      "workspace/a.md",
      "workspace/report.md",
      "workspace/chart.png",
    ]);
  });
});

describe("旧会话恢复拿新票（P1 回归）", () => {
  const entry = (relativePath: string, previewUrl: string) => ({
    relativePath,
    name: relativePath.split("/").pop() || "",
    directory: false,
    size: 12,
    modifiedAt: 1,
    previewUrl,
    downloadUrl: `${previewUrl}&download=1`,
  });

  it("preferFreshStat 时 catalog 命中也 stat，旧票不复活", async () => {
    const stat = vi.fn(async () =>
      entry("workspace/out/report.md", "https://files.test/fresh?ticket=new")
    );
    const hit = await resolveWorkspaceFileByPathWithStat(
      [file("report.md", "workspace/out/report.md", { url: "https://files.test/stale?ticket=old", previewUrl: "https://files.test/stale?ticket=old" })],
      "workspace/out/report.md",
      stat,
      { preferFreshStat: true }
    );
    expect(stat).toHaveBeenCalledWith("workspace/out/report.md");
    expect(hit?.previewUrl).toContain("ticket=new");
  });

  it("preferFreshStat 时 stat 失败回退 catalog，不丢标签", async () => {
    const stat = vi.fn(async () => null);
    const hit = await resolveWorkspaceFileByPathWithStat(
      [file("report.md", "workspace/out/report.md")],
      "workspace/out/report.md",
      stat,
      { preferFreshStat: true }
    );
    expect(hit?.relativePath).toBe("workspace/out/report.md");
  });

  it("旧 relativePath 缺 workspace 前缀也能命中 catalog", () => {
    const hit = findWorkspaceFileByPath(
      [file("chart.png", "workspace/output/chart.png")],
      "output/chart.png"
    );
    expect(hit?.relativePath).toBe("workspace/output/chart.png");
  });

  it("恢复合并时 stat 新票覆盖已开标签的旧票", () => {
    const current = [file("report.md", "workspace/out/report.md", { url: "https://files.test/stale", previewUrl: "https://files.test/stale" })];
    const restored = [file("report.md", "workspace/out/report.md", { url: "https://files.test/fresh", previewUrl: "https://files.test/fresh" })];
    const merged = mergeRestoredWorkspaceTabs(current, restored);
    expect(merged).toHaveLength(1);
    expect((merged[0] as CHAT.TFile).previewUrl).toBe("https://files.test/fresh");
  });
});
