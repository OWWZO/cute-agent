import { describe, expect, it } from "vitest";

import {
  buildHotspotItemPath,
  buildHotspotStoryPath,
  buildHotspotTopicPath,
  normalizeReturnUrl,
  resolveDocumentTitle,
  ROUTES,
  markRouteEntered,
  planRouteEnter,
  shouldPlayRouteEnter,
  shouldShowProductHome,
} from "./routes";

describe("shouldShowProductHome", () => {
  it("仅在未登录且无工作区查询参数时展示产品首页", () => {
    expect(shouldShowProductHome("anonymous", "", "")).toBe(true);
    expect(shouldShowProductHome("authenticated", "", "")).toBe(false);
    expect(shouldShowProductHome("initializing", "", "")).toBe(false);
    expect(shouldShowProductHome("anonymous", "?view=models", "")).toBe(false);
    expect(shouldShowProductHome("anonymous", "", "#featured")).toBe(false);
  });
});

describe("normalizeReturnUrl", () => {
  it("保留普通站内路径、查询参数和 hash", () => {
    expect(normalizeReturnUrl("/workspace/mrag?tab=files#top")).toBe(
      "/workspace/mrag?tab=files#top"
    );
    expect(normalizeReturnUrl("/?q=100%")).toBe("/?q=100%");
  });

  it.each([
    "//evil.example",
    "/\\evil.example",
    "/%2F%2Fevil.example",
    "/%252F%252Fevil.example",
    "/%09/evil.example",
    "/%0A/evil.example",
  ])("拒绝可被 URL 解析器规范化为外站的返回地址：%s", (value) => {
    expect(normalizeReturnUrl(value)).toBe(ROUTES.HOME);
  });
});

describe("hotspot routes", () => {
  it("公开与后台路由挂在独立前缀下", () => {
    expect(ROUTES.HOTSPOT).toBe("/hotspot");
    expect(ROUTES.WORKSPACE_HOTSPOT_SOURCES).toBe("/workspace/hotspot/sources");
    expect(ROUTES.WORKSPACE_HOTSPOT_SETTINGS).toBe("/workspace/hotspot/settings");
  });

  it("动态路径会编码参数", () => {
    expect(buildHotspotItemPath("a/b c")).toBe("/hotspot/items/a%2Fb%20c");
    expect(buildHotspotStoryPath("story-1")).toBe("/hotspot/story/story-1");
    expect(buildHotspotTopicPath("open ai", 2)).toBe("/hotspot/topics/open%20ai/page/2");
    expect(buildHotspotTopicPath("open ai")).toBe("/hotspot/topics/open%20ai");
  });
});

describe("resolveDocumentTitle", () => {
  it("工作台标题与当前页面一致，不残留 AI热点标题", () => {
    expect(resolveDocumentTitle("/", "")).toBe("对话 · Cute");
    expect(resolveDocumentTitle("/", "?view=mrag")).toBe("MRAG · Cute");
    expect(resolveDocumentTitle("/", "?view=task-review")).toBe(
      "任务复盘 · Cute"
    );
    expect(resolveDocumentTitle("/login", "")).toBe("登录 · Cute");
  });

  it("AI热点公开页由 SEO 标题接管，路由层不覆盖", () => {
    expect(resolveDocumentTitle("/hotspot/all", "")).toBeNull();
    expect(resolveDocumentTitle("/hotspot", "")).toBeNull();
  });
});

describe("shouldPlayRouteEnter", () => {
  it("同一路径只首次播进场，返回不重播", () => {
    const seen = new Set<string>();
    expect(shouldPlayRouteEnter("/featured-conversations", seen)).toBe(true);
    expect(shouldPlayRouteEnter("/featured-conversations", seen)).toBe(false);
    expect(shouldPlayRouteEnter("/login", seen)).toBe(true);
    expect(shouldPlayRouteEnter("/login", seen)).toBe(false);
  });

  it("plan 不消费首次资格，提交后 mark 才消费（Suspense 取消/双调用不误耗）", () => {
    const seen = new Set<string>();
    expect(planRouteEnter("/login", seen)).toBe(true);
    expect(planRouteEnter("/login", seen)).toBe(true);
    expect(seen.size).toBe(0);
    markRouteEntered("/login", seen);
    expect(planRouteEnter("/login", seen)).toBe(false);
  });
});
