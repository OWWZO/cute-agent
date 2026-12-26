export const ROUTES = {
  HOME: "/",
  PRODUCT: "/product",
  LOGIN: "/login",
  REGISTER: "/register",
  FEATURED_CONVERSATIONS: "/featured-conversations",
  FEATURED_CONVERSATION_DETAIL: "/featured-conversations/:featuredId",
  WORKSPACE: "/workspace",
  WORKSPACE_MRAG: "/workspace/mrag",
  WORKSPACE_IMAGE_GENERATION: "/workspace/image-generation",
  WORKSPACE_SUB_AGENTS: "/workspace/sub-agents",
  WORKSPACE_MODELS: "/workspace/models",
  WORKSPACE_CAPABILITIES: "/workspace/capabilities",
  TASK_REVIEW: "/task-review",
  TASK_REVIEW_DETAIL: "/task-review/:jobId",
  HOTSPOT: "/hotspot",
  HOTSPOT_EN: "/hotspot/en",
  HOTSPOT_ALL: "/hotspot/all",
  HOTSPOT_SEARCH_BUSY: "/hotspot/search-busy",
  HOTSPOT_ALL_SEARCH_BUSY: "/hotspot/all/search-busy",
  HOTSPOT_ITEM_DETAIL: "/hotspot/items/:id",
  HOTSPOT_ITEM_ORIGINAL: "/hotspot/items/:id/original",
  HOTSPOT_HOT: "/hotspot/hot",
  HOTSPOT_STORIES: "/hotspot/stories",
  HOTSPOT_STORIES_PAGE: "/hotspot/stories/page/:page",
  HOTSPOT_STORY_DETAIL: "/hotspot/story/:publicId",
  HOTSPOT_DAILY: "/hotspot/daily",
  HOTSPOT_DAILY_ARCHIVE: "/hotspot/daily/archive",
  HOTSPOT_DAILY_DETAIL: "/hotspot/daily/:key",
  HOTSPOT_WEEKLY: "/hotspot/weekly",
  HOTSPOT_WEEKLY_DETAIL: "/hotspot/weekly/:key",
  HOTSPOT_MONTHLY: "/hotspot/monthly",
  HOTSPOT_MONTHLY_DETAIL: "/hotspot/monthly/:key",
  HOTSPOT_TOPICS: "/hotspot/topics",
  HOTSPOT_TOPIC: "/hotspot/topics/:slug",
  HOTSPOT_TOPIC_PAGE: "/hotspot/topics/:slug/page/:page",
  HOTSPOT_STARRED: "/hotspot/starred",
  HOTSPOT_AGENT: "/hotspot/agent",
  HOTSPOT_ABOUT: "/hotspot/about",
  HOTSPOT_FEEDBACK: "/hotspot/feedback",
  HOTSPOT_MORE: "/hotspot/more",
  HOTSPOT_CHANGELOG: "/hotspot/changelog",
  HOTSPOT_TERMS: "/hotspot/terms",
  HOTSPOT_PRIVACY: "/hotspot/privacy",
  WORKSPACE_HOTSPOT: "/workspace/hotspot",
  WORKSPACE_HOTSPOT_SOURCES: "/workspace/hotspot/sources",
  WORKSPACE_HOTSPOT_RUNS: "/workspace/hotspot/runs",
  WORKSPACE_HOTSPOT_CONTENT: "/workspace/hotspot/content",
  WORKSPACE_HOTSPOT_SETTINGS: "/workspace/hotspot/settings",
  OPENUI_DEMO: "/openui-demo",
  NOT_FOUND: "*",
} as const;

export function shouldShowProductHome(authStatus: string, search: string, hash: string) {
  return authStatus === "anonymous" && !search && !hash;
}

const CONTROL_CHAR_RE = /[\u0000-\u001f\u007f]/u;

function decodePathRepeatedly(path: string): string | null {
  let decoded = path;
  for (let index = 0; index < 8; index += 1) {
    try {
      const next = decodeURIComponent(decoded);
      if (next === decoded) {
        return decoded;
      }
      decoded = next;
    } catch {
      return null;
    }
  }
  return null;
}

export function normalizeReturnUrl(value: string | null | undefined) {
  if (!value || !value.startsWith("/") || value.startsWith("//") || value.includes("\\")) {
    return ROUTES.HOME;
  }

  const path = value.split(/[?#]/u, 1)[0] ?? "";
  const decodedPath = decodePathRepeatedly(path);
  if (
    decodedPath === null ||
    decodedPath.startsWith("//") ||
    decodedPath.includes("\\") ||
    CONTROL_CHAR_RE.test(decodedPath)
  ) {
    return ROUTES.HOME;
  }

  try {
    const currentOrigin =
      typeof window === "undefined" ? "http://localhost" : window.location.origin;
    const resolved = new URL(value, currentOrigin);
    if (resolved.origin !== new URL(currentOrigin).origin) {
      return ROUTES.HOME;
    }
  } catch {
    return ROUTES.HOME;
  }

  return value;
}

export function buildLoginPath(returnUrl: string) {
  const params = new URLSearchParams({ returnUrl: normalizeReturnUrl(returnUrl) });
  return `${ROUTES.LOGIN}?${params.toString()}`;
}

export function buildFeaturedConversationDetailPath(featuredId: string) {
  return ROUTES.FEATURED_CONVERSATION_DETAIL.replace(
    ":featuredId",
    encodeURIComponent(featuredId)
  );
}

function hotspotPrefix(): string {
  if (typeof window === "undefined") {
    return "";
  }
  return window.location.pathname === ROUTES.HOTSPOT_EN ||
    window.location.pathname.startsWith(`${ROUTES.HOTSPOT_EN}/`)
    ? ROUTES.HOTSPOT_EN
    : "";
}

export function buildHotspotItemPath(id: string) {
  const path = ROUTES.HOTSPOT_ITEM_DETAIL.replace(":id", encodeURIComponent(id));
  const prefix = hotspotPrefix();
  return prefix ? `${prefix}${path.replace(/^\/hotspot/, "")}` : path;
}

export function buildHotspotStoryPath(publicId: string) {
  const path = ROUTES.HOTSPOT_STORY_DETAIL.replace(
    ":publicId",
    encodeURIComponent(publicId)
  );
  const prefix = hotspotPrefix();
  return prefix ? `${prefix}${path.replace(/^\/hotspot/, "")}` : path;
}

export function buildHotspotTopicPath(slug: string, page?: number) {
  const prefix = hotspotPrefix();
  if (page && page > 1) {
    const path = ROUTES.HOTSPOT_TOPIC_PAGE.replace(":slug", encodeURIComponent(slug)).replace(
      ":page",
      String(page)
    );
    return prefix ? `${prefix}${path.replace(/^\/hotspot/, "")}` : path;
  }
  const path = ROUTES.HOTSPOT_TOPIC.replace(":slug", encodeURIComponent(slug));
  return prefix ? `${prefix}${path.replace(/^\/hotspot/, "")}` : path;
}

/**
 * 路由进场淡入只在真正首次进入该路径时播（动效批次 D）。
 * 返回已访问路径不再重播上浮；seen 由调用方持有（模块级 Set）。
 */
export function shouldPlayRouteEnter(pathname: string, seen: Set<string>) {
  if (seen.has(pathname)) {
    return false;
  }
  seen.add(pathname);
  return true;
}
