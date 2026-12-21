import { describe, expect, it } from "vitest";

import {
  hasWorkspaceSurface,
  isWorkspaceTaskContentReady,
  resolveAutoFollowTabKind,
  resolveTaskWorkspaceTarget,
  shouldAutoFollowWorkspaceTask,
  shouldCollapseWorkspaceAfterIntent,
} from "./workspaceTabSentinel";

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
