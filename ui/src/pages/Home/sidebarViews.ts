import { ROUTES } from "@/router/routes";

/**
 * 侧栏视图的唯一定义处。
 *
 * 工作台模块（mrag / …）只有一套导航：Home 页内切换。
 * `/workspace/*` 旧路由保留为重定向入口，落到 `/?view=<key>`，
 * 因此 view 与 URL 必须由这里统一换算，避免两套模型各写一份枚举。
 */
export const SIDEBAR_VIEWS = [
  "chat",
  "mrag",
  "image-generation",
  "sub-agents",
  "models",
  "capabilities",
  "tools",
  "featured",
  "channels",
  "task-review",
] as const;

export type SidebarView = (typeof SIDEBAR_VIEWS)[number];

/**
 * 导航按使用频率分组（P2）：高频工作空间在前，智能体配置居中，
 * 会话复盘类靠后、与下方会话列表同区。分组只决定侧栏排布，
 * view 枚举与 URL 换算不变；新增 view 必须落进且只落进一组
 * （sidebarViews.test 全覆盖断言防漏）。
 */
export const SIDEBAR_NAV_GROUPS = [
  {
    key: "workspace",
    label: "工作空间",
    views: ["chat", "mrag", "image-generation", "featured"],
  },
  {
    key: "agents",
    label: "智能体",
    views: ["sub-agents", "models", "capabilities", "tools", "channels"],
  },
  {
    // 组名不能叫「会话」：正下方就是会话列表头「会话」，
    // 连着两行同名分不清哪组是哪组。
    key: "sessions",
    label: "复盘",
    views: ["task-review"],
  },
] as const satisfies readonly {
  key: string;
  label: string;
  views: readonly SidebarView[];
}[];

const VIEW_QUERY_KEY = "view";
const DEFAULT_SIDEBAR_VIEW: SidebarView = "chat";

export const isSidebarView = (value: string | null): value is SidebarView =>
  value !== null && (SIDEBAR_VIEWS as readonly string[]).includes(value);

/** 从 query 还原视图；非法或缺省都回落到对话页。 */
export const readViewFromSearch = (searchParams: URLSearchParams): SidebarView => {
  const view = searchParams.get(VIEW_QUERY_KEY);
  return isSidebarView(view) ? view : DEFAULT_SIDEBAR_VIEW;
};

/** 对话页不带 query，其余视图统一挂在 `?view=` 上。 */
export const buildHomeViewPath = (view: SidebarView): string => {
  if (view === DEFAULT_SIDEBAR_VIEW) {
    return ROUTES.HOME;
  }
  const searchParams = new URLSearchParams({ [VIEW_QUERY_KEY]: view });
  return `${ROUTES.HOME}?${searchParams.toString()}`;
};

/**
 * 工作区视图保活上限（动效批次 D）：已访问视图保留挂载切插槽，
 * 保滚动与内部状态；只留 N 个，超限淘汰最早挂载者（卸载），
 * 避免 9 个视图的定时器/监听/内存无限累积。对话视图不在此列，
 * 由 Home 常驻插槽单独保活。
 * 顺序必须稳定：回访不重排——重排会移动插槽 DOM 节点，
 * 浏览器随即重置其后代滚动位置，保活就白做了（ego 实测）。
 */
export const MAX_KEPT_WORKSPACE_VIEWS = 4;

export function nextKeptWorkspaceViews(
  kept: readonly SidebarView[],
  view: SidebarView,
  max: number = MAX_KEPT_WORKSPACE_VIEWS
): SidebarView[] {
  if (view === DEFAULT_SIDEBAR_VIEW || kept.includes(view)) {
    return [...kept];
  }
  return [...kept, view].slice(-max);
}
