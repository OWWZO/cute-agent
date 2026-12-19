import { describe, expect, it } from "vitest";

import {
  hasWorkspaceSurface,
  resolveAutoFollowTabKind,
  resolveTaskWorkspaceTarget,
  shouldAutoFollowWorkspaceTask,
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
