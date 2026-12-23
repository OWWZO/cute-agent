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
import { ROUTES } from './routes';
import { useAuthStore } from '@/stores/auth';
import RequireAuth from './RequireAuth';

// 使用 React.lazy 懒加载组件
const Home = React.lazy(() => import('@/pages/Home'));
const Product = React.lazy(() => import('@/pages/Product'));
function HomeEntry() {
  const anonymous = useAuthStore(state => state.status === 'anonymous');
  const { search, hash } = useLocation();
  if (anonymous && !search && !hash) return <Product />;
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
