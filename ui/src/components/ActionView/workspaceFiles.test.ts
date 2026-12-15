import { describe, expect, it, vi } from "vitest";

import {
  SESSION_TREE_TAB_KEY,
  WORKSPACE_HOME_TAB_KEY,
  agentTabKey,
  buildSessionFileManifestTask,
  buildSidebarFileTasks,
  buildWorkspaceTree,
  collectChatFileTasks,
  collectSessionFileTasks,
  collectWorkspaceFiles,
  desktopTabKey,
  flattenTasksWithFiles,
  isSessionTreeTab,
  isAgentTab,
  isDesktopTab,
  isSourceTab,
  isTaskTab,
  isWorkspaceHomeTab,
  resolveWorkspaceFileByPathWithStat,
  resolveWorkspacePaneMode,
  tabPreviewFileKey,
  taskTabKey,
  taskTabPrimaryFileKey,
  upsertWorkspaceTab,
  workspaceTabKey,
  type WorkspaceSourceTab,
  type WorkspaceTab,
} from "./workspaceFiles";
import { pickFeaturedDeliveryFiles } from "@/components/Dialogue/contentHelpers";
import { isFileListOnlyTask, normalizeSessionArtifactFiles } from "@/utils/taskArtifacts";
import type { PanelItemType } from "@/components/ActionPanel";

describe("workspaceFiles session aggregation", () => {
  it("workspace 清单加载后不再合并会话产物，父子会话看到同一份文件", () => {
    const manifest = buildSessionFileManifestTask([
      { name: "a.md", relativePath: "a.md", size: 1 },
    ] as never);
    const artifactTask = {
      messageType: "file", fileInfo: [{ fileName: "a.md" }],
    } as unknown as PanelItemType;
    const liveTask = {
      messageType: "file", fileInfo: [{ fileName: "live.md" }],
    } as unknown as PanelItemType;

    const loaded = buildSidebarFileTasks({
      manifestTask: manifest,
      chatTaskGroups: [[artifactTask]],
      liveTasks: [liveTask],
      workspaceLoaded: true,
    });
    expect(loaded).toHaveLength(2);
    expect(loaded[0]).toBe(manifest);
    expect(loaded[1]).toBe(liveTask);

    const beforeLoad = buildSidebarFileTasks({
      manifestTask: null,
      chatTaskGroups: [[artifactTask]],
      liveTasks: [],
      workspaceLoaded: false,
    });
    expect(beforeLoad).toEqual([artifactTask]);
  });

  it("flattens nested children file tasks", () => {
    const tasks = [
      {
        messageType: "task",
        children: [
          {
            messageType: "file",
            messageTime: "1",
            fileInfo: [
              {
                fileName: "report.md",
                domainUrl: "http://x/preview/s/report.md",
                ossUrl: "http://x/download/s/report.md",
              },
            ],
          },
        ],
      },
    ] as any;

    const flat = flattenTasksWithFiles(tasks);
    expect(flat).toHaveLength(1);
    expect(flat[0].messageType).toBe("file");
  });

  it("excludes file-like tasks that have no actual files", () => {
    const tasks = [
      {
        messageType: "tool_result",
        toolName: "Read",
      },
      {
        messageType: "html",
      },
    ] as any;

    expect(flattenTasksWithFiles(tasks)).toEqual([]);
  });

  it("excludes canvas publish preview references from the workspace file tree", () => {
    const tasks = [
      {
        messageType: "html",
          toolName: "canvas_publish",
          primaryFileName: "page.html",
          previewUrl: "http://x/preview/s/page.html",
          downloadUrl: "http://x/download/s/page.html",
      },
    ] as any;

    expect(collectWorkspaceFiles(tasks)).toEqual([]);
  });

  it("aggregates files across chat turns and live taskList", () => {
    const chatList = [
      {
        tasks: [
          [
            {
              messageType: "file",
              messageTime: "1",
              fileInfo: [
                {
                  fileName: "old.md",
                  domainUrl: "http://x/preview/s/old.md",
                  ossUrl: "http://x/download/s/old.md",
                },
              ],
            },
          ],
        ],
        multiAgent: { tasks: [] },
      },
    ] as unknown as CHAT.ChatItem[];

    const live = [
      {
        messageType: "file",
        messageTime: "2",
        fileInfo: [
          {
            fileName: "new.md",
            domainUrl: "http://x/preview/s/new.md",
            ossUrl: "http://x/download/s/new.md",
          },
        ],
      },
    ] as any;

    const sessionTasks = collectSessionFileTasks(chatList, live);
    const files = collectWorkspaceFiles(sessionTasks);
    expect(files.map((file) => file.name).sort()).toEqual(["new.md", "old.md"]);
  });

  it("keeps fileListOnly events in the all-files collection", () => {
    const tasks = [
      {
        messageType: "file",
          fileListOnly: true,
          fileInfo: [
            {
              fileName: "out/report.md",
              relativePath: "out/report.md",
              domainUrl: "http://x/preview/s/out/report.md",
              ossUrl: "http://x/download/s/out/report.md",
            },
          ],
      },
    ] as any;

    const files = collectWorkspaceFiles(tasks);
    expect(files.map((file) => file.relativePath)).toEqual(["out/report.md"]);
  });

  it("keeps the versioned workspace entry over a live tool-card snapshot", () => {
    const manifest = buildSessionFileManifestTask([
      {
        name: "report.md",
        relativePath: "out/report.md",
        size: 20,
        modifiedAt: 2,
        version: "v2",
        previewUrl: "https://x/api/content?path=out%2Freport.md&v=v2",
        downloadUrl: "https://x/api/content?path=out%2Freport.md&v=v2&download=1",
        url: "https://x/api/content?path=out%2Freport.md&v=v2",
      },
    ] as never);
    const liveTask = {
      messageType: "file",
      fileInfo: [
        {
          fileName: "report.md",
          relativePath: "out/report.md",
          domainUrl: "https://x/tool/preview/s/report.md",
          ossUrl: "https://x/tool/download/s/report.md",
          fileSize: 10,
        },
      ],
    } as unknown as PanelItemType;
    const tasks = buildSidebarFileTasks({
      manifestTask: manifest,
      liveTasks: [liveTask],
      workspaceLoaded: true,
    });

    const files = collectWorkspaceFiles(tasks);

    expect(files).toHaveLength(1);
    expect(files[0]?.version).toBe("v2");
    expect(files[0]?.url).toContain("v=v2");
    expect(files[0]?.url).not.toContain("/tool/");
  });

  it("includes user-uploaded chat.files in session file list", () => {
    const chatList = [
      {
        files: [
          {
            name: "photo.png",
            url: "http://x/preview/s/photo.png",
            downloadUrl: "http://x/download/s/photo.png",
            type: "png",
            size: 12,
          },
        ],
        tasks: [],
        multiAgent: { tasks: [] },
      },
    ] as unknown as CHAT.ChatItem[];

    const sessionTasks = collectSessionFileTasks(chatList, []);
    const files = collectWorkspaceFiles(sessionTasks);
    expect(files.map((file) => file.name)).toEqual(["photo.png"]);
    expect(files[0]?.url).toBe("http://x/preview/s/photo.png");
  });

  it("keeps a generated conclusion attachment in the workspace catalog", () => {
    const chat = {
      requestId: "request-1",
      files: [],
      tasks: [],
      multiAgent: { tasks: [] },
      conclusion: {
        artifactKeys: ["data.csv"],
      },
      generatedFiles: [
        {
          name: "data.csv",
          url: "http://x/preview/s/data.csv",
          downloadUrl: "http://x/download/s/data.csv",
          type: "csv",
          size: 128,
        },
      ],
    } as unknown as CHAT.ChatItem;

    const featured = pickFeaturedDeliveryFiles(chat.conclusion, chat.generatedFiles);
    const catalog = collectWorkspaceFiles(collectChatFileTasks(chat));

    expect(featured.map((file) => file.name)).toEqual(["data.csv"]);
    expect(catalog).toHaveLength(1);
    expect(catalog[0]?.name).toBe("data.csv");
  });

  it("builds a directory tree for same-name files in different folders", () => {
    const files = collectWorkspaceFiles([
      {
        messageType: "file",
        fileInfo: [
          {
            fileName: "index.html",
            relativePath: "site/index.html",
            domainUrl: "http://x/preview/s/site/index.html",
            ossUrl: "http://x/download/s/site/index.html",
            fileSize: 12,
          },
          {
            fileName: "style.css",
            relativePath: "site/css/style.css",
            domainUrl: "http://x/preview/s/site/css/style.css",
            ossUrl: "http://x/download/s/site/css/style.css",
            fileSize: 8,
          },
          {
            fileName: "style.css",
            relativePath: "site/theme/style.css",
            domainUrl: "http://x/preview/s/site/theme/style.css",
            ossUrl: "http://x/download/s/site/theme/style.css",
            fileSize: 9,
          },
        ],
      },
    ] as any);

    expect(files).toHaveLength(3);
    const tree = buildWorkspaceTree(files);
    expect(tree).toHaveLength(1);
    expect(tree[0]?.kind).toBe("dir");
    if (tree[0]?.kind !== "dir") {
      return;
    }
    expect(tree[0].name).toBe("site");
    const childNames = tree[0].children.map((child) => child.name).sort();
    expect(childNames).toEqual(["css", "index.html", "theme"]);
  });

  it("builds a directory tree from history artifactRefs", () => {
    const files = collectWorkspaceFiles([
      {
        messageType: "tool_result",
        artifactRefs: [
          {
            fileName: "index.html",
            relativePath: "site/index.html",
            previewUrl: "http://x/preview/s/site/index.html",
            downloadUrl: "http://x/download/s/site/index.html",
          },
          {
            fileName: "style.css",
            relativePath: "site/css/style.css",
            previewUrl: "http://x/preview/s/site/css/style.css",
            downloadUrl: "http://x/download/s/site/css/style.css",
          },
        ],
      },
    ] as any);

    const tree = buildWorkspaceTree(files);
    expect(tree).toHaveLength(1);
    expect(tree[0]?.kind).toBe("dir");
    if (tree[0]?.kind !== "dir") {
      return;
    }
    expect(tree[0].name).toBe("site");
    expect(tree[0].children.map((child) => child.name).sort()).toEqual([
      "css",
      "index.html",
    ]);
  });

  it("converts a session manifest into a fileListOnly task with stable links", () => {
    const files = normalizeSessionArtifactFiles([
      {
        artifactType: "text/markdown",
        displayName: "report.md",
        relativePath: "reports/report.md",
        resourceKey: "workspace/report.md",
        previewUrl: "https://files.test/preview/report.md",
        downloadUrl: "https://files.test/download/report.md",
        fileSize: 1234,
        mimeType: "text/markdown",
        missing: false,
      },
    ], "session-001");
    const task = buildSessionFileManifestTask(files);

    expect(task).not.toBeNull();
    expect(isFileListOnlyTask(task)).toBe(true);
    const collected = collectWorkspaceFiles(task ? [task] : []);
    expect(collected).toHaveLength(1);
    expect(collected[0]).toMatchObject({
      name: "report.md",
      relativePath: "reports/report.md",
      previewUrl: "https://files.test/preview/report.md",
      downloadUrl: "https://files.test/download/report.md",
      resourceKey: "workspace/report.md",
    });
  });

  it("同一文件后出现的任务覆盖较旧任务，同时保留 Map 插入顺序", () => {
    const oldTask = {
      messageType: "file",
      messageTime: "1",
      fileInfo: [
        {
          fileName: "report.md",
          relativePath: "reports/report.md",
          resourceKey: "workspace/reports/report.md",
          domainUrl: "https://files.test/old.md",
        },
      ],
    } as any;
    const otherTask = {
      messageType: "file",
      messageTime: "2",
      fileInfo: [
        {
          fileName: "notes.md",
          relativePath: "notes.md",
          domainUrl: "https://files.test/notes.md",
        },
      ],
    } as any;
    const newTask = {
      messageType: "file",
      messageTime: "3",
      fileInfo: [
        {
          fileName: "report.md",
          relativePath: "reports/report.md",
          resourceKey: "workspace/reports/report.md",
          domainUrl: "https://files.test/new.md",
        },
      ],
    } as any;

    const files = collectWorkspaceFiles([oldTask, otherTask, newTask]);

    expect(files.map((file) => file.name)).toEqual(["report.md", "notes.md"]);
    expect(files[0]?.url).toBe("https://files.test/new.md");
    expect(files[0]?.task).toBe(newTask);
  });

  it("deduplicates manifest files with the same replay artifact", () => {
    const manifestFiles = normalizeSessionArtifactFiles([
      {
        artifactType: "text/markdown",
        displayName: "report.md",
        relativePath: "reports/report.md",
        resourceKey: "workspace/report.md",
        previewUrl: "https://files.test/preview/report.md",
        downloadUrl: "https://files.test/download/report.md",
      },
    ]);
    const manifestTask = buildSessionFileManifestTask(manifestFiles);
    const replayTask = {
      messageType: "tool_result",
      artifactRefs: [
        {
          fileName: "report.md",
          relativePath: "reports/report.md",
          resourceKey: "workspace/report.md",
          previewUrl: "https://files.test/preview/report.md",
          downloadUrl: "https://files.test/download/report.md",
        },
      ],
    } as any;

    const files = collectWorkspaceFiles([
      replayTask,
      ...(manifestTask ? [manifestTask] : []),
    ]);
    expect(files).toHaveLength(1);
    expect(files[0]?.resourceKey).toBe("workspace/report.md");
  });

  it("同路径的工具卡文件与 workspace 文件共用路径身份，并保留最新版本", () => {
    const artifactTask = {
      messageType: "file",
      fileInfo: [
        {
          fileName: "report.md",
          relativePath: "reports/report.md",
          resourceKey: "https://files.test/old/report.md",
          domainUrl: "https://files.test/old/report.md",
        },
      ],
    } as any;
    const workspaceTask = buildSessionFileManifestTask([
      {
        name: "report.md",
        relativePath: "reports/report.md",
        size: 256,
        version: "18bcfe56800-100-0",
        previewUrl:
          "https://files.test/content?path=reports%2Freport.md&v=18bcfe56800-100-0",
      } as CHAT.TFile,
    ]);

    const files = collectWorkspaceFiles([
      artifactTask,
      ...(workspaceTask ? [workspaceTask] : []),
    ]);

    expect(files).toHaveLength(1);
    expect(files[0]?.relativePath).toBe("reports/report.md");
    expect(files[0]?.version).toBe("18bcfe56800-100-0");
    expect(files[0]?.url).toContain("v=18bcfe56800-100-0");
  });
});

describe("resolveWorkspaceFileByPathWithStat", () => {
  const file = (relativePath: string, name = relativePath.split("/").pop() || "") =>
    ({ name, relativePath } as CHAT.TFile);
  const entry = (
    relativePath: string,
    name = relativePath.split("/").pop() || ""
  ) => ({
    relativePath,
    name,
    directory: false,
    size: 12,
    modifiedAt: 1,
    previewUrl: `https://files.test/${relativePath}`,
    downloadUrl: `https://files.test/${relativePath}?download=1`,
  });

  it("内存目录命中时直接返回，不再 stat", async () => {
    const stat = vi.fn(async () => entry("other.html"));

    const hit = await resolveWorkspaceFileByPathWithStat(
      [file("out/random-page.html")],
      "/workspace/out/random-page.html",
      stat
    );

    expect(hit?.relativePath).toBe("out/random-page.html");
    expect(stat).not.toHaveBeenCalled();
  });

  it("未命中时按精确路径 stat，命中后返回产物", async () => {
    const stat = vi.fn(async (relativePath: string) =>
      relativePath === "out/random-page.html"
        ? entry("out/random-page.html")
        : null
    );

    const hit = await resolveWorkspaceFileByPathWithStat(
      [],
      "/workspace/out/random-page.html",
      stat
    );

    expect(stat).toHaveBeenCalledWith("out/random-page.html");
    expect(hit?.relativePath).toBe("out/random-page.html");
  });

  it("stat 没有命中才是真的不存在", async () => {
    const stat = vi.fn(async () => null);

    const hit = await resolveWorkspaceFileByPathWithStat(
      [],
      "/workspace/out/random-page.html",
      stat
    );

    expect(stat).toHaveBeenCalled();
    expect(hit).toBeUndefined();
  });

  it("刚写完的文件索引晚一拍时，有界重试可以等到它", async () => {
    let calls = 0;
    const stat = vi.fn(async (relativePath: string) => {
      calls += 1;
      return calls === 1 || relativePath !== "out/random-page.html"
        ? null
        : entry("out/random-page.html");
    });

    const hit = await resolveWorkspaceFileByPathWithStat(
      [],
      "/workspace/out/random-page.html",
      stat,
      { attempts: 2, retryDelayMs: 0 }
    );

    expect(stat).toHaveBeenCalled();
    expect(hit?.relativePath).toBe("out/random-page.html");
  });

  it("stat 失败不抛错，交给调用方走降级提示", async () => {
    const stat = vi.fn(async () => {
      throw new Error("network");
    });

    await expect(resolveWorkspaceFileByPathWithStat(
      [],
      "/workspace/out/random-page.html",
      stat
    )).resolves.toBeUndefined();
  });
});

describe("workspace tab model (Stage 4)", () => {
  const patchTab = (patch: string): WorkspaceSourceTab => ({
    kind: "source",
    key: `patch:src/a.ts:${patch}`,
    source: {
      type: "patch",
      title: "a.ts",
      path: "src/a.ts",
      patch
    },
  });

  it("resolves a file tab key from its artifact identity", () => {
    const tab = {
      name: "a.ts",
      resourceKey: "workspace/a.ts",
      task: {}
    } as any;
    expect(isSourceTab(tab)).toBe(false);
    expect(workspaceTabKey(tab)).toBe("workspace/a.ts");
  });

  it("resolves a source tab key from its own key, not from the missing url", () => {
    const tab = patchTab("@@ -1 +1 @@");
    expect(isSourceTab(tab)).toBe(true);
    expect(workspaceTabKey(tab)).toBe(tab.key);
    // 关键回归：source tab 没有 url / resourceKey，不能被当成空 key 而互相覆盖
    expect(workspaceTabKey(tab)).not.toBe("");
  });

  it("keeps distinct source tabs apart even when they share a title", () => {
    const first = patchTab("@@ -1 +1 @@\n-a\n+b");
    const second = patchTab("@@ -9 +9 @@\n-c\n+d");
    expect(workspaceTabKey(first)).not.toBe(workspaceTabKey(second));
  });

  it("never mixes source tabs with file tabs", () => {
    const fileTab = {
      name: "a.ts",
      resourceKey: "workspace/a.ts",
      task: {}
    } as any;
    const source = patchTab("@@ -1 +1 @@");
    expect(workspaceTabKey(fileTab)).not.toBe(workspaceTabKey(source));
  });
});

describe("resolveWorkspacePaneMode", () => {
  it("没有选中的 tab 时是 empty —— 宿主据此收起整个工作区", () => {
    // 关键回归：旧的「动态」是工作区的一个模式（`panelMode: "follow"`），
    // 没有 tab 时也占着右侧面板显示一张空态卡。现在没有 tab 就是 empty。
    expect(resolveWorkspacePaneMode(undefined)).toBe("empty");
  });

  it("按选中 tab 的类型分派：工作区首页 / source / file / task / desktop / agent / session-tree", () => {
    const home = {
      kind: "workspace-home",
      key: WORKSPACE_HOME_TAB_KEY,
    } as unknown as WorkspaceTab;
    const source = {
      kind: "source",
      key: "patch:src/a.ts:h1",
      source: {
        type: "patch",
        title: "a.ts",
        patch: "@@ -1 +1 @@"
      },
    } as unknown as WorkspaceTab;
    const file = {
      name: "report.md",
      type: "md",
      url: "https://x/report.md",
    } as unknown as WorkspaceTab;
    const task = {
      kind: "task",
      key: taskTabKey("tk-1"),
      taskKey: "tk-1",
      title: "任务",
      fallbackTask: {},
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
      fallbackTool: {},
      fallbackChat: {},
    } as unknown as WorkspaceTab;
    const directory = {
      kind: "session-tree",
      key: SESSION_TREE_TAB_KEY,
    } as unknown as WorkspaceTab;

    expect(resolveWorkspacePaneMode(home)).toBe("workspace-home");
    expect(resolveWorkspacePaneMode(source)).toBe("source");
    expect(resolveWorkspacePaneMode(file)).toBe("file");
    expect(resolveWorkspacePaneMode(task)).toBe("task");
    expect(resolveWorkspacePaneMode(desktop)).toBe("desktop");
    expect(resolveWorkspacePaneMode(agent)).toBe("agent");
    expect(resolveWorkspacePaneMode(directory)).toBe("session-tree");
  });
});

describe("子智能体 tab 身份", () => {
  it("agentTabKey 按 toolCallId 幂等，且与文件 / source tab 不撞键", () => {
    expect(agentTabKey("tc-1")).toBe(agentTabKey("tc-1"));
    expect(agentTabKey("tc-1")).not.toBe(agentTabKey("tc-2"));

    const agentTab = {
      kind: "agent",
      key: agentTabKey("tc-1"),
      toolCallId: "tc-1",
      title: "继续完善 HTML 页面",
      fallbackTool: {},
      fallbackChat: {},
    } as unknown as WorkspaceTab;
    const directoryTab = {
      kind: "session-tree",
      key: SESSION_TREE_TAB_KEY,
    } as unknown as WorkspaceTab;

    expect(isAgentTab(agentTab)).toBe(true);
    expect(isSessionTreeTab(agentTab)).toBe(false);
    expect(isSessionTreeTab(directoryTab)).toBe(true);
    expect(workspaceTabKey(agentTab)).toBe("agent:tc-1");
    expect(workspaceTabKey(directoryTab)).toBe("session-tree");
  });
});

describe("任务预览 tab 身份（原「动态」跟随）", () => {
  const taskTab = (taskKey: string): WorkspaceTab =>
    ({
      kind: "task",
      key: taskTabKey(taskKey),
      taskKey,
      title: "任务预览",
      fallbackTask: {},
    }) as unknown as WorkspaceTab;

  it("taskTabKey 按任务稳定身份幂等：同一个任务只有一个 tab", () => {
    expect(taskTabKey("t-1")).toBe(taskTabKey("t-1"));
    expect(taskTabKey("t-1")).not.toBe(taskTabKey("t-2"));
    expect(workspaceTabKey(taskTab("t-1"))).toBe("task:t-1");
    expect(isTaskTab(taskTab("t-1"))).toBe(true);
  });

  it("任务 tab 与文件 / source / agent / 目录 tab 互不撞键", () => {
    const fileTab = {
      name: "a.ts",
      resourceKey: "workspace/a.ts",
      task: {},
    } as unknown as WorkspaceTab;
    const sourceTab = {
      kind: "source",
      key: "patch:src/a.ts:h1",
      source: {
        type: "patch",
        title: "a.ts",
        patch: "@@ -1 +1 @@"
      },
    } as unknown as WorkspaceTab;
    const agentTab = {
      kind: "agent",
      key: agentTabKey("t-1"),
      toolCallId: "t-1",
      title: "子智能体",
      fallbackTool: {},
      fallbackChat: {},
    } as unknown as WorkspaceTab;

    const keys = [
      workspaceTabKey(fileTab),
      workspaceTabKey(sourceTab),
      workspaceTabKey(agentTab),
      workspaceTabKey(taskTab("t-1")),
      SESSION_TREE_TAB_KEY,
    ];
    expect(new Set(keys).size).toBe(keys.length);
    expect(isTaskTab(fileTab)).toBe(false);
    expect(isTaskTab(sourceTab)).toBe(false);
    expect(isTaskTab(agentTab)).toBe(false);
  });
});

describe("桌面控制预览 tab 身份", () => {
  const desktopTab = (taskKey: string): WorkspaceTab =>
    ({
      kind: "desktop",
      key: desktopTabKey(taskKey),
      title: "桌面预览",
      streamUrl: "https://desktop.test/live",
    }) as WorkspaceTab;

  it("desktopTabKey 按任务稳定身份幂等", () => {
    expect(desktopTabKey("tc-1")).toBe(desktopTabKey("tc-1"));
    expect(desktopTabKey("tc-1")).not.toBe(desktopTabKey("tc-2"));
    expect(isDesktopTab(desktopTab("tc-1"))).toBe(true);
    expect(workspaceTabKey(desktopTab("tc-1"))).toBe("desktop:tc-1");
    expect(tabPreviewFileKey(desktopTab("tc-1"))).toBe("");
  });

  it("桌面 tab 与文件 / source / agent / task / 目录 tab 互不撞键", () => {
    const keys = [
      "workspace/a.ts",
      "patch:src/a.ts:h1",
      agentTabKey("tc-1"),
      taskTabKey("tc-1"),
      desktopTabKey("tc-1"),
      SESSION_TREE_TAB_KEY,
    ];
    expect(new Set(keys).size).toBe(keys.length);
  });
});

describe("工作区首页 tab 身份", () => {
  it("单例键固定，且不会参与产物预览合并", () => {
    const home = {
      kind: "workspace-home",
      key: WORKSPACE_HOME_TAB_KEY,
    } as unknown as WorkspaceTab;

    expect(isWorkspaceHomeTab(home)).toBe(true);
    expect(workspaceTabKey(home)).toBe(WORKSPACE_HOME_TAB_KEY);
    expect(tabPreviewFileKey(home)).toBe("");
  });
});

describe("upsertWorkspaceTab：同一个文件只留一个预览 tab", () => {
  /** 产出 `out/page.html` 的工具任务（自动跟随会为它开一个任务 tab） */
  const htmlTask = (id: string) =>
    ({
      id,
      messageType: "tool_result",
      toolName: "Write",
        fileInfo: [
          {
            fileName: "page.html",
            relativePath: "out/page.html",
            resourceKey: "workspace/out/page.html",
            domainUrl: "http://x/preview/s/out/page.html",
            ossUrl: "http://x/download/s/out/page.html",
          },
        ],
    }) as unknown as CHAT.Task;

  const taskTab = (id: string): WorkspaceTab =>
    ({
      kind: "task",
      key: taskTabKey(id),
      taskKey: id,
      title: "page.html",
      fallbackTask: htmlTask(id),
    }) as unknown as WorkspaceTab;

  const fileTab = (openedAt: number): WorkspaceTab =>
    ({
      name: "page.html",
      type: "html",
      url: "http://x/preview/s/out/page.html",
      resourceKey: "workspace/out/page.html",
      relativePath: "out/page.html",
      openedAt,
    }) as unknown as WorkspaceTab;

  it("任务 tab 正预览同一文件时，文件 tab 就地顶替它（不新增、不跳位）", () => {
    // 关键回归：打开会话时流式自动跟随开了任务 tab 展示刚产出的文件，用户再点
    // 「打开文件」不该出现两个内容相同的 tab。
    const other = {
      name: "a.md",
      resourceKey: "workspace/a.md",
    } as unknown as WorkspaceTab;
    const next = upsertWorkspaceTab([taskTab("t-1"), other], fileTab(1));

    expect(next).toHaveLength(2);
    expect(next.map((tab) => workspaceTabKey(tab))).toEqual([
      "out/page.html",
      "workspace/a.md",
    ]);
    expect(isTaskTab(next[0])).toBe(false);
  });

  it("反过来也成立：文件 tab 已开着时，任务 tab 顶替它（同样只剩一个预览）", () => {
    const next = upsertWorkspaceTab([fileTab(1)], taskTab("t-1"));
    expect(next).toHaveLength(1);
    expect(isTaskTab(next[0])).toBe(true);
    expect(workspaceTabKey(next[0])).toBe("task:t-1");
  });

  it("预览别的文件的任务 tab 与文件 tab 并存", () => {
    const otherTask = {
      kind: "task",
      key: taskTabKey("t-2"),
      taskKey: "t-2",
      title: "other",
      fallbackTask: {
        id: "t-2",
        messageType: "tool_result"
      },
    } as unknown as WorkspaceTab;
    expect(upsertWorkspaceTab([otherTask], fileTab(1))).toHaveLength(2);
  });

  it("同一个文件重复打开仍然只有一个 tab（幂等）", () => {
    const once = upsertWorkspaceTab([], fileTab(1));
    const twice = upsertWorkspaceTab(once, fileTab(2));
    expect(twice).toHaveLength(1);
    expect(workspaceTabKey(twice[0])).toBe("out/page.html");
  });

  it("同一个任务重复打开仍然只有一个 tab（幂等）", () => {
    const first = upsertWorkspaceTab([], {
      ...taskTab("t-1"),
      openedAt: 111,
    } as WorkspaceTab);
    const second = upsertWorkspaceTab(first, {
      ...taskTab("t-1"),
      openedAt: 222,
    } as WorkspaceTab);
    expect(second).toHaveLength(1);
    expect(workspaceTabKey(second[0])).toBe("task:t-1");
    // 本函数只做「位置合并」：tab 对象整体用最新的那个。
    // 「重开不刷新 openedAt」由 ActionView 的 `openedAtFor` 负责。
    expect((second[0] as { openedAt?: number }).openedAt).toBe(222);
  });

  it("source tab 不受影响：补丁是另一种视图，允许与文件 tab 并存", () => {
    const patch = {
      kind: "source",
      key: "patch:out/page.html:h1",
      source: {
        type: "patch",
        title: "page.html",
        patch: "@@ -1 +1 @@"
      },
    } as unknown as WorkspaceTab;
    const next = upsertWorkspaceTab([patch], fileTab(1));
    expect(next).toHaveLength(2);
    expect(isSourceTab(next[0])).toBe(true);
  });

  it("tabPreviewFileKey：文件 tab 是它自己，任务 tab 是主产物，其余为空串", () => {
    expect(tabPreviewFileKey(fileTab(1))).toBe("out/page.html");
    expect(tabPreviewFileKey(taskTab("t-1"))).toBe("out/page.html");
    expect(tabPreviewFileKey({
      kind: "session-tree",
      key: "session-tree"
    } as WorkspaceTab)).toBe("");
  });

  it("taskTabPrimaryFileKey 只对任务 tab 生效，拿不到文件时是空串", () => {
    expect(taskTabPrimaryFileKey(taskTab("t-1"))).toBe("out/page.html");
    expect(taskTabPrimaryFileKey(fileTab(1))).toBe("");
    expect(
      taskTabPrimaryFileKey({
        kind: "task",
        key: taskTabKey("t-9"),
        taskKey: "t-9",
        title: "无产物任务",
        fallbackTask: {
          id: "t-9",
          messageType: "tool_result"
        },
      } as unknown as WorkspaceTab)
    ).toBe("");
  });
});
