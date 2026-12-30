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
 * 热点详情「深度调研」入口：只带标题与原文链接回工作台，
 * 草稿文案由工作台按参数生成，避免整段 prompt 进 URL。
 */
export function buildDeepResearchPath(input: {
  title: string;
  sourceUrl?: string | null;
  english?: boolean;
}) {
  const parts = [
    "deepResearch=1",
    `title=${encodeURIComponent(input.title)}`,
  ];
  if (input.sourceUrl) parts.push(`source=${encodeURIComponent(input.sourceUrl)}`);
  if (input.english) parts.push("lang=en");
  return `${ROUTES.HOME}?${parts.join("&")}`;
}

export function parseDeepResearchParams(params: URLSearchParams) {
  if (params.get("deepResearch") !== "1") return null;
  const title = params.get("title")?.trim();
  if (!title) return null;
  const rawSource = params.get("source")?.trim() || null;
  let sourceUrl: string | null = null;
  if (rawSource) {
    try {
      const url = new URL(rawSource);
      if (url.protocol === "http:" || url.protocol === "https:") {
        sourceUrl = url.toString();
      }
    } catch {
      sourceUrl = null;
    }
  }
  const english = params.get("lang") === "en";
  const prompt = english
    ? `Please do deep research on this AI hot story: "${title}"${sourceUrl ? `\nOriginal: ${sourceUrl}` : ""}\nCross-check multiple sources, explain what happened, why it matters, what is disputed or uncertain, and give conclusions with evidence.`
    : `请深度调研这条 AI 热点：《${title}》${sourceUrl ? `\n原文：${sourceUrl}` : ""}\n请核对多方来源，讲清发生了什么、为什么重要、有哪些争议或不确定之处，并给出结论与依据。`;
  return { title, sourceUrl, english, prompt };
}

/**
 * 路由进场淡入只在真正首次进入该路径时播（动效批次 D）。
 * plan 只判定不消费：渲染期/Suspense 取消/StrictMode 双调用都不会
 * 误耗首次资格；视图真正提交到可见后由调用方 mark 消费。
 */
export function planRouteEnter(pathname: string, seen: Set<string>) {
  return !seen.has(pathname);
}

export function markRouteEntered(pathname: string, seen: Set<string>) {
  seen.add(pathname);
}

export function shouldPlayRouteEnter(pathname: string, seen: Set<string>) {
  const play = planRouteEnter(pathname, seen);
  if (play) markRouteEntered(pathname, seen);
  return play;
}

const HOME_VIEW_TITLES: Record<string, string> = {
  chat: "对话",
  mrag: "MRAG",
  "image-generation": "生图",
  "sub-agents": "子 Agent",
  models: "模型",
  capabilities: "能力库",
  channels: "机器人",
  tools: "工具",
  featured: "精品对话",
  "task-review": "任务复盘",
};

/**
 * 浏览器标签标题与当前页面一致。AI热点公开页的标题由 SEO
 * （applySeo）按内容设置，这里返回 null 不覆盖；其余页面必须
 * 主动落标题，否则从 AI热点切回工作台会残留「全部动态 · AI热点」。
 */
export function resolveDocumentTitle(
  pathname: string,
  search: string
): string | null {
  if (pathname === ROUTES.HOTSPOT || pathname.startsWith("/hotspot/")) {
    return null;
  }
  if (pathname === ROUTES.HOME) {
    const view = new URLSearchParams(search).get("view") || "chat";
    return `${HOME_VIEW_TITLES[view] || "对话"} · Cute`;
  }
  if (pathname === ROUTES.LOGIN) return "登录 · Cute";
  if (pathname === ROUTES.REGISTER) return "注册 · Cute";
  if (pathname === ROUTES.PRODUCT) return "Cute";
  if (pathname.startsWith(ROUTES.WORKSPACE_HOTSPOT)) {
    return "AI热点后台 · Cute";
  }
  if (pathname.startsWith("/featured-conversations")) return "精品对话 · Cute";
  if (pathname.startsWith("/task-review")) return "任务复盘 · Cute";
  return "Cute";
}
