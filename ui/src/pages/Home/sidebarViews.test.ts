import { describe, expect, it } from "vitest";

import {
  buildHomeViewPath,
  isSidebarView,
  nextKeptWorkspaceViews,
  readViewFromSearch,
  SIDEBAR_NAV_GROUPS,
  SIDEBAR_VIEWS,
} from "./sidebarViews";

describe("sidebarViews", () => {
  it("reads a known view from query", () => {
    expect(readViewFromSearch(new URLSearchParams("view=mrag"))).toBe("mrag");
    expect(readViewFromSearch(new URLSearchParams("view=sub-agents"))).toBe("sub-agents");
  });

  it("falls back to chat for missing or unknown view", () => {
    expect(readViewFromSearch(new URLSearchParams(""))).toBe("chat");
    expect(readViewFromSearch(new URLSearchParams("view=nope"))).toBe("chat");
  });

  it("builds chat without query and other views with it", () => {
    expect(buildHomeViewPath("chat")).toBe("/");
    expect(buildHomeViewPath("models")).toBe("/?view=models");
  });

  it("guards unknown view values", () => {
    expect(isSidebarView("tools")).toBe(true);
    expect(isSidebarView("channels")).toBe(true);
    expect(isSidebarView("unknown")).toBe(false);
    expect(isSidebarView(null)).toBe(false);
  });

  it("groups every view exactly once, workspace first", () => {
    const grouped = SIDEBAR_NAV_GROUPS.flatMap((group) => [...group.views]);
    expect([...grouped].sort()).toEqual([...SIDEBAR_VIEWS].sort());
    expect(new Set(grouped).size).toBe(grouped.length);
    // 最后一组紧挨下方会话列表头「会话」，组名不能再叫「会话」，
    // 否则侧栏连着两行同名（任务复盘组 + 会话列表）。
    expect(SIDEBAR_NAV_GROUPS.map((group) => group.label)).toEqual([
      "工作空间",
      "智能体",
      "复盘",
    ]);
  });

  it("keeps visited workspace views in stable order, chat excluded", () => {
    let kept = nextKeptWorkspaceViews([], "mrag");
    kept = nextKeptWorkspaceViews(kept, "image-generation");
    kept = nextKeptWorkspaceViews(kept, "models");
    // 回访不重排：重排移动 DOM 节点会重置滚动（ego 实测）
    kept = nextKeptWorkspaceViews(kept, "mrag");
    expect(kept).toEqual(["mrag", "image-generation", "models"]);
    kept = nextKeptWorkspaceViews(kept, "chat");
    expect(kept).toEqual(["mrag", "image-generation", "models"]);
    // 超上限淘汰最早挂载者
    kept = nextKeptWorkspaceViews(kept, "tools");
    kept = nextKeptWorkspaceViews(kept, "featured");
    expect(kept).toEqual(["image-generation", "models", "tools", "featured"]);
    expect(kept).not.toContain("mrag");
  });

  it("round-trips the channels view", () => {
    expect(readViewFromSearch(new URLSearchParams("view=channels"))).toBe("channels");
    expect(buildHomeViewPath("channels")).toBe("/?view=channels");
  });
});
