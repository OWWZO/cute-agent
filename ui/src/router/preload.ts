// 工作区视图 chunk 预载登记表（架构降熵 P0 批次4 从 router/index.tsx 抽出）。
//
// 为什么单独成文件：components 里的 hover/focus 预取（如 MessageToolbar 预载
// 复盘视图、ModelPicker 预载模型管理）此前直接 import 页面模块，形成
// components→pages 反向边，被 ESLint 边界规则禁止。预载登记归 router 所有，
// components 只调 preloadWorkspaceView(view)，不再认识页面模块路径。
// import 说明符与 Home 内的 lazy 保持一致，仍是同一 chunk，不改变加载行为。
export const workspaceViewLoaders: Record<string, () => Promise<unknown>> = {
  mrag: () => import('@/pages/WorkspaceMRag'),
  'image-generation': () => import('@/pages/WorkspaceImageGeneration'),
  'sub-agents': () => import('@/pages/SubAgentAdmin'),
  models: () => import('@/pages/ModelAdmin'),
  capabilities: () => import('@/pages/CapabilityLibrary'),
  tools: () => import('@/pages/ToolCatalog'),
  featured: () => import('@/pages/FeaturedConversations'),
  channels: () => import('@/pages/ChannelAdmin'),
  'task-review': () => import('@/pages/TaskReview'),
};

/** 预载某个工作区视图 chunk；未知 view 直接 resolve，不抛错。 */
export function preloadWorkspaceView(view: string): Promise<unknown> {
  return workspaceViewLoaders[view]?.() ?? Promise.resolve();
}

/**
 * Home chunk 的唯一 loader：路由 React.lazy 与 App 冷启动预载共用，
 * 保证预载的和渲染时要的是同一个 chunk。App 在 restoreAuthSession
 * 的同时就触发预载，不再等登录态恢复、路由渲染后才开始下载 Home
 * （此前 auth 门禁与 Home lazy 串行，是骨架久挂的另一半根因）。
 */
export const loadHome = () => import("@/pages/Home");

export function preloadHome(): void {
  // 预载失败不抛：真正渲染时 React.lazy 会再发起请求并走 Suspense。
  void loadHome().catch(() => undefined);
}

/**
 * 热点详情 chunk 的唯一 loader：路由 React.lazy 与热点布局的
 * idle/意图预载共用。详情块冷加载时导航 transition 会把旧页
 * 留在屏上（URL 已变、页面滞后），预载后点击即切骨架/正文。
 */
export const loadHotspotItemDetail = () =>
  import("@/pages/Hotspot/Public/ItemDetail");

export function preloadHotspotItemDetail(): void {
  void loadHotspotItemDetail().catch(() => undefined);
}

export type PreloadTarget = "home" | "hotspot-item";

/** 热点页内链接的预载目标：返回工作台与条目详情，其余不预载。 */
export function preloadTargetForHref(href: string): PreloadTarget | null {
  if (!href.startsWith("/") || href.startsWith("//")) return null;
  const path = href.split(/[?#]/u, 1)[0] ?? "";
  if (path === "/") return "home";
  if (/^\/hotspot\/(en\/)?items\//u.test(path)) return "hotspot-item";
  return null;
}


/**
 * 延后到空闲再预载：热点首屏数据与渲染优先，预载不抢带宽；
 * 返回取消函数，布局卸载时调用。无 requestIdleCallback 时
 * 延后到期直接执行。
 */
export function scheduleIdlePreload(
  task: () => void,
  delayMs = 1200
): () => void {
  let idleId: number | null = null;
  const timer = globalThis.setTimeout(() => {
    if (typeof globalThis.requestIdleCallback === "function") {
      idleId = globalThis.requestIdleCallback(task, { timeout: 3000 });
    } else {
      task();
    }
  }, delayMs);
  return () => {
    globalThis.clearTimeout(timer);
    if (idleId !== null && typeof globalThis.cancelIdleCallback === "function") {
      globalThis.cancelIdleCallback(idleId);
    }
  };
}
