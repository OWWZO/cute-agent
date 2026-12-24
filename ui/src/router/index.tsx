import React, { Suspense } from 'react';
import { createBrowserRouter, Navigate, useLocation } from 'react-router-dom';
import Layout from '@/layout/index';
// ⚠️ 必须直接 import，不要经 barrel 中转。
// 曾经的 `@/components` barrel 会 `export * from './ActionPanel'`，而 ActionPanel/index.ts
// 静态 import 了全部预览渲染器（含 MarkdownRenderer → react-markdown + remark-gfm），
// 仅为拿一个 Loading 就会把 markdown 解析器整条管线拖进首屏 chunk：
// 实测静态可达模块 273 → 24（详见 .workbuddy-ai/memory 的白屏诊断）。
// barrel 已删除，但这里的直接 import 习惯保留 —— 同样的坑会在任何新的
// barrel / 深层 re-export 上重现。
import Loading from '@/components/ActionPanel/Loading';
import { ROUTES, shouldShowProductHome } from './routes';
import { useAuthStore } from '@/stores/auth';
import RequireAuth from './RequireAuth';
import RequireAdmin from './RequireAdmin';

// 使用 React.lazy 懒加载组件
const Home = React.lazy(() => import('@/pages/Home'));
const Product = React.lazy(() => import('@/pages/Product'));
function HomeEntry() {
  const status = useAuthStore(state => state.status);
  const { search, hash } = useLocation();
  if (shouldShowProductHome(status, search, hash)) return <Product />;
  return <RequireAuth />;
}
const FeaturedConversations = React.lazy(
  () => import('@/pages/FeaturedConversations')
);
const FeaturedConversationDetail = React.lazy(
  () => import('@/pages/FeaturedConversationDetail')
);
const NotFound = React.lazy(() => import('@/components/NotFound'));
const AuthPage = React.lazy(() => import('@/pages/Auth'));
const OpenUiDemo = React.lazy(() => import('@/pages/OpenUiDemo'));
const HotspotAgentConnect = React.lazy(
  () => import('@/pages/Hotspot/Public/AgentConnect')
);
const HotspotPublicLayout = React.lazy(
  () => import('@/pages/Hotspot/Public/PublicLayout')
);
const HotspotHome = React.lazy(
  () => import('@/pages/Hotspot/Public/Home')
);
const HotspotAll = React.lazy(
  () => import('@/pages/Hotspot/Public/All')
);
const HotspotSearchBusy = React.lazy(
  () => import('@/pages/Hotspot/Public/SearchBusy')
);
const HotspotItemDetail = React.lazy(
  () => import('@/pages/Hotspot/Public/ItemDetail')
);
const HotspotHot = React.lazy(
  () => import('@/pages/Hotspot/Public/Hot')
);
const HotspotStories = React.lazy(
  () => import('@/pages/Hotspot/Public/Stories')
);
const HotspotStoryDetail = React.lazy(
  () => import('@/pages/Hotspot/Public/StoryDetail')
);
const HotspotReportLatest = React.lazy(
  () => import('@/pages/Hotspot/Public/ReportLatest')
);
const HotspotReportArchive = React.lazy(
  () => import('@/pages/Hotspot/Public/ReportArchive')
);
const HotspotReportDetail = React.lazy(
  () => import('@/pages/Hotspot/Public/ReportDetail')
);
const HotspotTopics = React.lazy(
  () => import('@/pages/Hotspot/Public/Topics')
);
const HotspotTopic = React.lazy(
  () => import('@/pages/Hotspot/Public/Topic')
);
const HotspotStarred = React.lazy(
  () => import('@/pages/Hotspot/Public/Starred')
);
const HotspotFeedback = React.lazy(
  () => import('@/pages/Hotspot/Public/Feedback')
);
const HotspotAbout = React.lazy(() =>
  import('@/pages/Hotspot/Public/StaticPages').then((m) => ({ default: m.AboutPage }))
);
const HotspotTerms = React.lazy(() =>
  import('@/pages/Hotspot/Public/StaticPages').then((m) => ({ default: m.TermsPage }))
);
const HotspotPrivacy = React.lazy(() =>
  import('@/pages/Hotspot/Public/StaticPages').then((m) => ({ default: m.PrivacyPage }))
);
const HotspotChangelog = React.lazy(() =>
  import('@/pages/Hotspot/Public/StaticPages').then((m) => ({ default: m.ChangelogPage }))
);
const HotspotMore = React.lazy(() =>
  import('@/pages/Hotspot/Public/StaticPages').then((m) => ({ default: m.MorePage }))
);
const HotspotAdminLayout = React.lazy(
  () => import('@/pages/Hotspot/Admin/AdminLayout')
);
const HotspotAdminSources = React.lazy(
  () => import('@/pages/Hotspot/Admin/Sources')
);
const HotspotAdminRuns = React.lazy(
  () => import('@/pages/Hotspot/Admin/Runs')
);
const HotspotAdminContent = React.lazy(
  () => import('@/pages/Hotspot/Admin/Content')
);
const HotspotAdminSettings = React.lazy(
  () => import('@/pages/Hotspot/Admin/Settings')
);
function TaskReviewRedirect() {
  const location = useLocation();
  const params = new URLSearchParams(location.search);
  params.set("view", "task-review");
  return <Navigate to={`${ROUTES.HOME}?${params.toString()}`} replace />;
}
// 深链预载：`?view=capabilities` 这类地址要先下 Home 块、渲染后才开始下
// 视图块，两段串行是首屏慢的主因。路由模块加载时就按 URL 里的 view
// 并行预载对应视图块（与 Home 内的 lazy 同一 import 说明符，同一 chunk）。
const workspaceViewLoaders: Record<string, () => Promise<unknown>> = {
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
if (typeof window !== 'undefined') {
  const initialView = new URLSearchParams(window.location.search).get('view');
  if (initialView && workspaceViewLoaders[initialView]) {
    void workspaceViewLoaders[initialView]();
  }
}

const TaskReviewDetail = React.lazy(
  () => import('@/pages/TaskReview/detail')
);

// OpenUI 混排协议的验证页：只在开发环境注册，不进生产产物。
const openUiDemoRoutes = import.meta.env.DEV
  ? [
    {
      path: ROUTES.OPENUI_DEMO,
      element: (
        <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
          <OpenUiDemo />
        </Suspense>
      ),
    },
  ]
  : [];

// 创建路由配置
const router = createBrowserRouter([
  {
    path: ROUTES.HOME,
    element: <Layout />,
    children: [
      {
        path: ROUTES.PRODUCT,
        element: (
          <Suspense fallback={<Loading loading branded className="h-full" />}>
            <Product />
          </Suspense>
        ),
      },
      {
        element: (
          <Suspense fallback={<Loading loading branded className="h-full" />}>
            <HomeEntry />
          </Suspense>
        ),
        children: [{ index: true, element: <Home /> }],
      },
      {
        path: ROUTES.LOGIN,
        element: (
          <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
            <AuthPage mode="login" />
          </Suspense>
        ),
      },
      {
        path: ROUTES.REGISTER,
        element: (
          <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
            <AuthPage mode="register" />
          </Suspense>
        ),
      },
      {
        path: ROUTES.FEATURED_CONVERSATIONS,
        element: (
          <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
            <FeaturedConversations />
          </Suspense>
        ),
      },
      {
        path: ROUTES.HOTSPOT_AGENT,
        element: (
          <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
            <HotspotAgentConnect />
          </Suspense>
        ),
      },
      {
        path: ROUTES.HOTSPOT,
        element: (
          <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
            <HotspotPublicLayout />
          </Suspense>
        ),
        children: [
          {
            index: true,
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotHome />
              </Suspense>
            ),
          },
          {
            path: 'all',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotAll />
              </Suspense>
            ),
          },
          {
            path: 'all/search-busy',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotSearchBusy />
              </Suspense>
            ),
          },
          {
            path: 'search-busy',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotSearchBusy />
              </Suspense>
            ),
          },
          {
            path: 'items/:id',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotItemDetail />
              </Suspense>
            ),
          },
          {
            path: 'items/:id/original',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotItemDetail original />
              </Suspense>
            ),
          },
          {
            path: 'hot',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotHot />
              </Suspense>
            ),
          },
          {
            path: 'stories',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotStories />
              </Suspense>
            ),
          },
          {
            path: 'stories/page/:page',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotStories />
              </Suspense>
            ),
          },
          {
            path: 'story/:publicId',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotStoryDetail />
              </Suspense>
            ),
          },
          {
            path: 'daily',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotReportLatest kind="daily" />
              </Suspense>
            ),
          },
          {
            path: 'daily/archive',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotReportArchive />
              </Suspense>
            ),
          },
          {
            path: 'daily/:key',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotReportDetail kind="daily" />
              </Suspense>
            ),
          },
          {
            path: 'weekly',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotReportLatest kind="weekly" />
              </Suspense>
            ),
          },
          {
            path: 'weekly/:key',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotReportDetail kind="weekly" />
              </Suspense>
            ),
          },
          {
            path: 'monthly',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotReportLatest kind="monthly" />
              </Suspense>
            ),
          },
          {
            path: 'monthly/:key',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotReportDetail kind="monthly" />
              </Suspense>
            ),
          },
          {
            path: 'topics',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotTopics />
              </Suspense>
            ),
          },
          {
            path: 'topics/:slug',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotTopic />
              </Suspense>
            ),
          },
          {
            path: 'topics/:slug/page/:page',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotTopic />
              </Suspense>
            ),
          },
          {
            path: 'starred',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotStarred />
              </Suspense>
            ),
          },
          {
            path: 'feedback',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotFeedback />
              </Suspense>
            ),
          },
          {
            path: 'about',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotAbout />
              </Suspense>
            ),
          },
          {
            path: 'terms',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotTerms />
              </Suspense>
            ),
          },
          {
            path: 'privacy',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotPrivacy />
              </Suspense>
            ),
          },
          {
            path: 'changelog',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotChangelog />
              </Suspense>
            ),
          },
          {
            path: 'more',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotMore />
              </Suspense>
            ),
          },
        ],
      },
      {
        element: <RequireAuth />,
        children: [
          {
            path: ROUTES.FEATURED_CONVERSATION_DETAIL,
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <FeaturedConversationDetail />
              </Suspense>
            ),
          },
          // 工作台只有一套导航：Home 页内切换。旧地址保留为入口，
          // 统一落到 `/?view=<key>`，避免同一批页面存在两套路由模型。
          {
            path: ROUTES.WORKSPACE,
            element: <Navigate to={ROUTES.WORKSPACE_MRAG} replace />,
          },
          {
            path: ROUTES.WORKSPACE_MRAG,
            element: <Navigate to={`${ROUTES.HOME}?view=mrag`} replace />,
          },
          {
            path: ROUTES.WORKSPACE_IMAGE_GENERATION,
            element: <Navigate to={`${ROUTES.HOME}?view=image-generation`} replace />,
          },
          {
            // SOP 已下线（2026-12-18）：旧地址回首页，不落 404
            path: "/workspace/sop",
            element: <Navigate to={ROUTES.HOME} replace />,
          },
          {
            path: ROUTES.WORKSPACE_SUB_AGENTS,
            element: <Navigate to={`${ROUTES.HOME}?view=sub-agents`} replace />,
          },
          {
            path: ROUTES.WORKSPACE_MODELS,
            element: <Navigate to={`${ROUTES.HOME}?view=models`} replace />,
          },
          {
            path: ROUTES.WORKSPACE_CAPABILITIES,
            element: <Navigate to={`${ROUTES.HOME}?view=capabilities`} replace />,
          },
          {
            path: ROUTES.TASK_REVIEW,
            element: <TaskReviewRedirect />,
          },
          {
            path: ROUTES.TASK_REVIEW_DETAIL,
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <TaskReviewDetail />
              </Suspense>
            ),
          },
        ],
      },
      {
        element: <RequireAdmin />,
        children: [
          {
            path: ROUTES.WORKSPACE_HOTSPOT,
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotAdminLayout />
              </Suspense>
            ),
            children: [
              {
                index: true,
                element: <Navigate to={ROUTES.WORKSPACE_HOTSPOT_SOURCES} replace />,
              },
              {
                path: 'sources',
                element: (
                  <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                    <HotspotAdminSources />
                  </Suspense>
                ),
              },
              {
                path: 'runs',
                element: (
                  <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                    <HotspotAdminRuns />
                  </Suspense>
                ),
              },
              {
                path: 'content',
                element: (
                  <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                    <HotspotAdminContent />
                  </Suspense>
                ),
              },
              {
                path: 'settings',
                element: (
                  <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                    <HotspotAdminSettings />
                  </Suspense>
                ),
              },
            ],
          },
        ],
      },
      {
        path: ROUTES.NOT_FOUND,
        element: (
          <Suspense fallback={<Loading loading={true} branded className="h-full"/>}>
            <NotFound />
          </Suspense>
        ),
      },
    ],
  },
  // 开发用的 OpenUI 验证页（不挂 Layout / 不要求登录）
  ...openUiDemoRoutes,
  // 重定向所有未匹配的路由到 404 页面
  {
    path: '*',
    element: <Navigate to={ROUTES.NOT_FOUND} replace />,
  },
]);

export default router;
