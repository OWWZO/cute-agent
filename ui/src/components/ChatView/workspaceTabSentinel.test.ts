import { describe, expect, it } from "vitest";

import type { WorkspaceItem } from "@/conversation/render/workspaceItem";
import {
  hasWorkspaceSurface,
  isWorkspaceTaskContentReady,
  resolveAutoFollowTabKind,
  resolveTaskPrimaryFile,
  resolveTaskWorkspaceTarget,
  resolveSessionWorkspaceOpenState,
  resolveWorkspaceTabReport,
  shouldAutoFollowWorkspaceTask,
  shouldCollapseWorkspaceAfterIntent,
} from "./workspaceTabSentinel";

describe("resolveSessionWorkspaceOpenState", () => {
  it("切会话首帧不用上一会话的打开状态顶出文件树", () => {
    expect(
      resolveSessionWorkspaceOpenState({
        stateSessionKey: "session-a",
        sessionKey: "session-b",
        openRequested: true,
        homeExplicit: true,
        origin: "explicit",
        storedOpen: false,
      })
    ).toEqual({ openRequested: false, homeExplicit: false, origin: null });
  });

  it("切到存档为打开的会话时首帧即恢复打开", () => {
    expect(
      resolveSessionWorkspaceOpenState({
        stateSessionKey: "session-a",
        sessionKey: "session-b",
        openRequested: false,
        homeExplicit: false,
        origin: null,
        storedOpen: true,
      })
    ).toEqual({ openRequested: true, homeExplicit: true, origin: "explicit" });
  });

  it("同会话沿用当前状态", () => {
    expect(
      resolveSessionWorkspaceOpenState({
        stateSessionKey: "session-a",
        sessionKey: "session-a",
        openRequested: true,
        homeExplicit: false,
        origin: "auto",
        storedOpen: false,
      })
    ).toEqual({ openRequested: true, homeExplicit: false, origin: "auto" });
  });
});

describe("hasWorkspaceSurface", () => {
  it("collapses when there is neither a tab nor an open request", () => {
    expect(
      hasWorkspaceSurface({
        workspaceHasTabs: false,
        hasPendingOpenIntent: false,
        workspaceOpenRequested: false,
        hasOpenRequestedPlan: false,
      })
    ).toBe(false);
  });

  it("keeps the workspace for restored tabs, a pending tab, or an open request", () => {
    expect(
      hasWorkspaceSurface({
        workspaceHasTabs: true,
        hasPendingOpenIntent: false,
        workspaceOpenRequested: false,
        hasOpenRequestedPlan: false,
      })
    ).toBe(true);
    expect(
      hasWorkspaceSurface({
        workspaceHasTabs: false,
        hasPendingOpenIntent: true,
        workspaceOpenRequested: false,
        hasOpenRequestedPlan: false,
      })
    ).toBe(true);
    expect(
      hasWorkspaceSurface({
        workspaceHasTabs: false,
        hasPendingOpenIntent: false,
        workspaceOpenRequested: true,
        hasOpenRequestedPlan: false,
      })
    ).toBe(true);
  });
});

describe("shouldAutoFollowWorkspaceTask", () => {
  const base = {
    workspaceVisible: false,
    showAction: true,
    hasLiveTask: true,
    userClosedWorkspace: false,
    hasTabs: false,
    streamLoading: true,
    isCurrentTurn: true,
    contentReady: true,
    allowDuringStream: true,
  };

  it("工作区收起 + 流里有可渲染任务 → 自动跟随（展开并开一个真实 tab）", () => {
    expect(shouldAutoFollowWorkspaceTask(base)).toBe(true);
  });

  it("工作区已经可见 → 不动，不抢用户正在看的 tab", () => {
    expect(
      shouldAutoFollowWorkspaceTask({
        ...base,
        workspaceVisible: true
      })
    ).toBe(false);
  });

  it("本轮用户手动关过工作区 → 不弹回", () => {
    expect(
      shouldAutoFollowWorkspaceTask({
        ...base,
        userClosedWorkspace: true
      })
    ).toBe(false);
  });

  it("改图出新图 → 工作区已可见/有 tab 也自动切到新图", () => {
    expect(
      shouldAutoFollowWorkspaceTask({
        ...base,
        workspaceVisible: true,
        hasTabs: true,
        switchToNewImage: true,
      })
    ).toBe(true);
  });

  it("普通工具文件运行中不自动跟随 → 不展开", () => {
    expect(
      shouldAutoFollowWorkspaceTask({
        ...base,
        allowDuringStream: false,
      })
    ).toBe(false);
    expect(
      shouldAutoFollowWorkspaceTask({
        workspaceVisible: false,
        showAction: true,
        hasLiveTask: true,
        userClosedWorkspace: false,
        hasTabs: false,
        streamLoading: true,
        isCurrentTurn: true,
        contentReady: true,
      })
    ).toBe(false);
  });

  it("改图出新图但用户手动关过工作区 → 不弹回", () => {
    expect(
      shouldAutoFollowWorkspaceTask({
        ...base,
        workspaceVisible: true,
        hasTabs: true,
        userClosedWorkspace: true,
        switchToNewImage: true,
      })
    ).toBe(false);
  });

  it("还有 tab → 不需要自动跟随兜底", () => {
    expect(shouldAutoFollowWorkspaceTask({
      ...base,
      hasTabs: true
    })).toBe(false);
  });

  it("非运行态 / 非当前轮 / 内容未就绪 → 不展开（避免空面板横移）", () => {
    expect(
      shouldAutoFollowWorkspaceTask({ ...base, streamLoading: false })
    ).toBe(false);
    expect(
      shouldAutoFollowWorkspaceTask({ ...base, isCurrentTurn: false })
    ).toBe(false);
    expect(
      shouldAutoFollowWorkspaceTask({ ...base, contentReady: false })
    ).toBe(false);
  });

  it("没有流式意图或没有可渲染任务 → 不展开（避免空白面板）", () => {
    expect(shouldAutoFollowWorkspaceTask({
      ...base,
      showAction: false
    })).toBe(
      false
    );
    expect(shouldAutoFollowWorkspaceTask({
      ...base,
      hasLiveTask: false
    })).toBe(
      false
    );
  });
});

describe("resolveAutoFollowTabKind", () => {
  it("有可预览主产物 → 文件 tab（tab 上是文件名，不是工具名）", () => {
    // 关键回归：自动跟随原本一律开任务 tab，tab 标题是工具名（`bash`），
    // 而内容其实是那个文件的预览 —— 用户看到的「文件名不对」就是这个。
    expect(
      resolveAutoFollowTabKind({
        messageType: "tool_result",
        hasPrimaryFile: true,
      })
    ).toBe("file");
  });

  it("没有产物 → 任务 tab（标题用工具名）", () => {
    expect(
      resolveAutoFollowTabKind({
        messageType: "tool_result",
        hasPrimaryFile: false,
      })
    ).toBe("task");
  });

  it("问数任务即使有 CSV 产物也保持任务 tab，展示流式面板", () => {
    expect(
      resolveAutoFollowTabKind({
        messageType: "tool_result",
        toolName: "run_sql",
        hasPrimaryFile: true,
      })
    ).toBe("task");
  });

  it("深搜过程阶段即便带内部文件也保持任务 tab", () => {
    expect(
      resolveAutoFollowTabKind({
        messageType: "deep_search",
        resultMessageType: "search",
        hasPrimaryFile: true,
      })
    ).toBe("task");
  });

  it("深搜最终报告有主文件时开文件 tab", () => {
    expect(
      resolveAutoFollowTabKind({
        messageType: "deep_search",
        resultMessageType: "report",
        hasPrimaryFile: true,
      })
    ).toBe("file");
  });

  it("深搜最终报告缺少文件时仍回退任务 tab", () => {
    expect(
      resolveAutoFollowTabKind({
        messageType: "deep_search",
        resultMessageType: "report",
        hasPrimaryFile: false,
      })
    ).toBe("task");
  });

  it("点击报告卡与自动跟随共用同一个文件目标判定", () => {
    const target = resolveTaskWorkspaceTarget({
      messageType: "deep_search",
      resultMessageType: "report",
      hasPrimaryFile: true,
    });

    expect(target).toBe(
      resolveAutoFollowTabKind({
        messageType: "deep_search",
        resultMessageType: "report",
        hasPrimaryFile: true,
      })
    );
    expect(target).toBe("file");
  });
});

describe("isWorkspaceTaskContentReady", () => {
  it("主产物已进 catalog → 就绪", () => {
    expect(
      isWorkspaceTaskContentReady({
        status: "running",
        displayKind: "artifacts",
        hasPrimaryFile: true,
        hasDisplayContent: false,
      })
    ).toBe(true);
  });

  it("任务成功且 display 有内容 → 就绪；运行中普通任务未就绪", () => {
    expect(
      isWorkspaceTaskContentReady({
        status: "ok",
        displayKind: "artifacts",
        hasPrimaryFile: false,
        hasDisplayContent: true,
      })
    ).toBe(true);
    expect(
      isWorkspaceTaskContentReady({
        status: "running",
        displayKind: "artifacts",
        hasPrimaryFile: false,
        hasDisplayContent: true,
      })
    ).toBe(false);
  });

  it("深搜 / 浏览器过程面板运行中有内容即可开", () => {
    expect(
      isWorkspaceTaskContentReady({
        status: "running",
        kind: "deep_search",
        displayKind: "deep_search",
        hasPrimaryFile: false,
        hasDisplayContent: true,
      })
    ).toBe(true);
    expect(
      isWorkspaceTaskContentReady({
        status: "running",
        displayKind: "browser",
        hasPrimaryFile: false,
        hasDisplayContent: true,
      })
    ).toBe(true);
    expect(
      isWorkspaceTaskContentReady({
        status: "running",
        kind: "deep_search",
        displayKind: "deep_search",
        hasPrimaryFile: false,
        hasDisplayContent: false,
      })
    ).toBe(false);
  });
});

describe("shouldCollapseWorkspaceAfterIntent", () => {
  const base = {
    hasPendingOpenIntent: false,
    workspaceOpenRequested: true,
    explicitHome: false,
    awaitingTabReport: false,
    reportedTabCount: 0,
    onlyHomeTab: false,
  };

  it("intent 已消费且 tab 确认为 0 / 只剩首页 → 收起", () => {
    expect(shouldCollapseWorkspaceAfterIntent(base)).toBe(true);
    expect(
      shouldCollapseWorkspaceAfterIntent({
        ...base,
        reportedTabCount: 1,
        onlyHomeTab: true,
      })
    ).toBe(true);
  });

  it("等 tab 上报 / intent 未消费 / 显式首页 / 有内容 tab → 不收起", () => {
    expect(
      shouldCollapseWorkspaceAfterIntent({ ...base, awaitingTabReport: true })
    ).toBe(false);
    expect(
      shouldCollapseWorkspaceAfterIntent({
        ...base,
        reportedTabCount: null,
      })
    ).toBe(false);
    expect(
      shouldCollapseWorkspaceAfterIntent({
        ...base,
        hasPendingOpenIntent: true,
      })
    ).toBe(false);
    expect(
      shouldCollapseWorkspaceAfterIntent({
        ...base,
        reportedTabCount: 1,
        onlyHomeTab: true,
        explicitHome: true,
      })
    ).toBe(false);
    expect(
      shouldCollapseWorkspaceAfterIntent({ ...base, reportedTabCount: 2 })
    ).toBe(false);
  });
});

describe("resolveWorkspaceTabReport：只认消费后的上报", () => {
  it("intent 未消费时的旧 count 上报不采信（点两下才打开的竞态）", () => {
    expect(
      resolveWorkspaceTabReport({
        awaitingSeq: 3,
        pendingIntentSeq: 3,
        consumedIntentSeq: 0,
      })
    ).toBe("pending");
  });

  it("消费后的上报采信并结束等待", () => {
    expect(
      resolveWorkspaceTabReport({
        awaitingSeq: 3,
        pendingIntentSeq: 0,
        consumedIntentSeq: 3,
      })
    ).toBe("consumed");
  });

  it("过期序号的上报整份忽略，不覆盖已采信的 count", () => {
    // 新 intent（序号 4）已写入，旧 intent（序号 3）的消费上报迟到。
    expect(
      resolveWorkspaceTabReport({
        awaitingSeq: 4,
        pendingIntentSeq: 0,
        consumedIntentSeq: 3,
      })
    ).toBe("stale");
    expect(
      resolveWorkspaceTabReport({
        awaitingSeq: 4,
        pendingIntentSeq: 3,
        consumedIntentSeq: 0,
      })
    ).toBe("stale");
    // 等待中却没有任何序号：是 intent 写入前的旧上报。
    expect(
      resolveWorkspaceTabReport({
        awaitingSeq: 4,
        pendingIntentSeq: 0,
        consumedIntentSeq: 0,
      })
    ).toBe("stale");
  });

  it("没在等 intent 时的普通上报照常采信", () => {
    expect(
      resolveWorkspaceTabReport({
        awaitingSeq: 0,
        pendingIntentSeq: 0,
        consumedIntentSeq: 0,
      })
    ).toBe("untagged");
    // 等待已结束后的关 tab 上报仍带最近消费序号，照常采信。
    expect(
      resolveWorkspaceTabReport({
        awaitingSeq: 0,
        pendingIntentSeq: 0,
        consumedIntentSeq: 3,
      })
    ).toBe("consumed");
  });
});

describe("resolveTaskPrimaryFile：主产物归一", () => {
  const catalogFile = (relativePath: string): CHAT.TFile => ({
    name: relativePath.split("/").pop() || relativePath,
    relativePath,
    url: `https://files.test/${relativePath}`,
    type: relativePath.split(".").pop() || "",
    size: 1,
  });
  const item = (partial: Partial<WorkspaceItem>): WorkspaceItem =>
    ({
      key: "row-1",
      toolCallId: "tc-1",
      toolName: "image_generation",
      status: "ok",
      inputText: "",
      outputText: "",
      output: [],
      display: { kind: "text" },
      errorMessage: "",
      truncated: false,
      kind: "artifacts",
      files: [],
      ...partial,
    }) as WorkspaceItem;

  it("artifacts homePath 经 catalog 精确命中成文件身份", () => {
    const primary = resolveTaskPrimaryFile({
      item: item({
        files: [{ name: "cat.jpg", path: "workspace/output/cat.jpg" }],
      }),
      catalogFiles: [catalogFile("workspace/output/cat.jpg")],
    });
    expect(primary.file?.relativePath).toBe("workspace/output/cat.jpg");
    expect(primary.primaryFileKey).toBe("workspace/output/cat.jpg");
  });

  it("artifacts 宿主绝对路径不再后缀猜测命中 catalog", () => {
    const primary = resolveTaskPrimaryFile({
      item: item({
        files: [{ name: "cat.jpg", path: "/home/user/workspace/output/cat.jpg" }],
      }),
      catalogFiles: [catalogFile("workspace/output/cat.jpg")],
    });
    expect(primary.file).toBeUndefined();
  });

  it("artifacts catalog 未命中时不开文件 tab，但 primaryFileKey 照常记录", () => {
    const primary = resolveTaskPrimaryFile({
      item: item({
        files: [{ name: "cat.jpg", path: "output/cat.jpg" }],
      }),
      catalogFiles: [],
    });
    expect(primary.file).toBeUndefined();
    expect(primary.primaryFileKey).toBe("output/cat.jpg");
  });

  it("table 的 CSV 是主产物身份（任务 tab 仍是主视图）", () => {
    const primary = resolveTaskPrimaryFile({
      item: item({
        toolName: "run_sql",
        kind: "table",
        display: {
          kind: "table",
          columns: [{ name: "id" }],
          rows: [["1"]],
          file: { name: "query.csv", path: "output/query.csv" },
        },
      }),
      catalogFiles: [catalogFile("output/query.csv")],
    });
    expect(primary.primaryFileKey).toBe("output/query.csv");
    expect(
      resolveTaskWorkspaceTarget({
        toolName: "run_sql",
        hasPrimaryFile: Boolean(primary.file),
      })
    ).toBe("task");
  });

  it("deep_search 只有最终报告认主产物，过程阶段不认", () => {
    const reportFile = catalogFile("reports/research.md");
    const report = resolveTaskPrimaryFile({
      item: item({
        toolName: "deep_search",
        kind: "deep_search",
        display: { kind: "deep_search", stage: "report", answer: "结论" },
      }),
      catalogFiles: [reportFile],
      deepSearchReportFile: reportFile,
    });
    expect(report.primaryFileKey).toBe("reports/research.md");
    expect(report.deepSearchStage).toBe("report");

    const searching = resolveTaskPrimaryFile({
      item: item({
        toolName: "deep_search",
        kind: "deep_search",
        status: "running",
        display: { kind: "deep_search", stage: "search", query: "问题" },
      }),
      catalogFiles: [reportFile],
      deepSearchReportFile: reportFile,
    });
    expect(searching.file).toBeUndefined();
    expect(searching.primaryFileKey).toBeUndefined();
    expect(searching.deepSearchStage).toBe("search");
  });
});
