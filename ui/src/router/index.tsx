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
import { ROUTES, markRouteEntered, planRouteEnter } from './routes';
import RequireAuth from './RequireAuth';
import RequireAdmin from './RequireAdmin';
import { loadHome, loadHotspotItemDetail, workspaceViewLoaders } from './preload';

// 使用 React.lazy 懒加载组件
const Home = React.lazy(loadHome);
// 产品展示页（pages/Product）暂不启用，组件保留原地不删；
// 恢复时重新懒加载挂到 ROUTES.PRODUCT，并恢复匿名访客的首页分流。
// 当前 / 与 /product 都直达 RequireAuth：已登录进工作台，未登录跳登录。
const FeaturedConversations = React.lazy(
  () => import('@/pages/FeaturedConversations')
);
const FeaturedConversationDetail = React.lazy(
  () => import('@/pages/FeaturedConversationDetail')
);
const NotFound = React.lazy(() => import('@/components/NotFound'));
const MemoryPage = React.lazy(() => import('@/pages/Memory'));
const AuthPage = React.lazy(() => import('@/pages/Auth'));
const HotspotAgentConnect = React.lazy(
  () => import('@/pages/Hotspot/Public/AgentConnect')
);
const HotspotPublicLayout = React.lazy(
  () => import('@/pages/Hotspot/Public/PublicLayout')
);
const HotspotEnglishEdition = React.lazy(
  () => import('@/pages/Hotspot/Public/EnglishEdition')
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
const HotspotItemDetail = React.lazy(loadHotspotItemDetail);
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
// 并行预载对应视图块（登记表在 ./preload，与 Home 内的 lazy 同一 chunk）。
if (typeof window !== 'undefined') {
  const initialView = new URLSearchParams(window.location.search).get('view');
  if (initialView && workspaceViewLoaders[initialView]) {
    void workspaceViewLoaders[initialView]();
  }
}


/**
 * 路由级视图进场（动效批5，批次 D 修订）：叶子路由统一
 * tab-content-enter（feedback 160ms fade + translateY(4px)，
 * reduced 收口见 motion-utilities），但只在真正首次进入该路径时
 * 播；不再用 key={pathname} 整树重挂——返回已访问路径瞬切，
 * 不重播上浮、不销毁插槽状态。布局路由（Home/HotspotPublicLayout/
 * HotspotAdminLayout）不包——包了会在子路由切换时连布局一起重挂；
 * Home 内视图已有自己的进场与保活插槽。
 */
const enteredRoutePaths = new Set<string>();
/** tab-content-enter 是 feedback 160ms；reduced 下动画收口为 opacity，
 * 无 animationend 的环境靠超时摘类，避免关掉减弱后补播。 */
const ROUTE_ENTER_CLEAR_MS = 320;
function RouteEnter({ children }: { children: React.ReactNode }) {
  const { pathname } = useLocation();
  const [enterState, setEnterState] = React.useState(() => ({
    pathname,
    play: planRouteEnter(pathname, enteredRoutePaths),
  }));
  // 同组件换参数（如详情 id 变化）不重挂：按新路径重新判定，
  // 已访问路径直接落位，首次路径才播。
  if (enterState.pathname !== pathname) {
    setEnterState({ pathname, play: planRouteEnter(pathname, enteredRoutePaths) });
  }
  const playEnter = enterState.pathname === pathname && enterState.play;
  React.useEffect(() => {
    // 提交到可见视图后才消费首次资格（Suspense 取消不误耗）。
    markRouteEntered(pathname, enteredRoutePaths);
    if (!playEnter) return;
    const timer = window.setTimeout(() => {
      setEnterState((prev) =>
        prev.pathname === pathname ? { pathname, play: false } : prev
      );
    }, ROUTE_ENTER_CLEAR_MS);
    return () => window.clearTimeout(timer);
  }, [pathname, playEnter]);
  return (
    <div
      className={`${playEnter ? "tab-content-enter " : ""}h-full min-h-0`}
      onAnimationEnd={(event) => {
        if (event.target === event.currentTarget) {
          setEnterState((prev) =>
            prev.pathname === pathname ? { pathname, play: false } : prev
          );
        }
      }}
    >
      {children}
    </div>
  );
}

const TaskReviewDetail = React.lazy(
  () => import('@/pages/TaskReview/detail')
);

const openUiDemoRoutes: never[] = [];

// 创建路由配置
const router = createBrowserRouter([
  {
    path: ROUTES.HOME,
    element: <Layout />,
    children: [
      {
        // 展示页暂不启用：旧地址回根路径，走工作台/登录链路
        path: ROUTES.PRODUCT,
        element: <Navigate to={ROUTES.HOME} replace />,
      },
      {
        element: (
          <Suspense fallback={<Loading loading branded className="h-full" />}>
            <RequireAuth />
          </Suspense>
        ),
        children: [
          { index: true, element: <Home /> },
          {
            path: ROUTES.MEMORY,
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <MemoryPage />
                </RouteEnter>
              </Suspense>
            ),
          },
        ],
      },
      {
        path: ROUTES.LOGIN,
        element: (
          <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
            <RouteEnter>
            <AuthPage mode="login" />
            </RouteEnter>
          </Suspense>
        ),
      },
      {
        path: ROUTES.REGISTER,
        element: (
          <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
            <RouteEnter>
            <AuthPage mode="register" />
            </RouteEnter>
          </Suspense>
        ),
      },
      {
        path: ROUTES.FEATURED_CONVERSATIONS,
        element: (
          <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
            <RouteEnter>
            <FeaturedConversations />
            </RouteEnter>
          </Suspense>
        ),
      },
      {
        path: ROUTES.HOTSPOT_AGENT,
        element: (
          <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
            <RouteEnter>
            <HotspotAgentConnect />
            </RouteEnter>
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
                <RouteEnter>
                <HotspotHome />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'all',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotAll />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'all/search-busy',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotSearchBusy />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'search-busy',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotSearchBusy />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'items/:id',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotItemDetail />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'items/:id/original',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotItemDetail original />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'hot',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotHot />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'stories',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotStories />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'stories/page/:page',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotStories />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'story/:publicId',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotStoryDetail />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'daily',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotReportLatest kind="daily" />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'daily/archive',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotReportArchive />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'daily/:key',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotReportDetail kind="daily" />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'weekly',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotReportLatest kind="weekly" />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'weekly/:key',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotReportDetail kind="weekly" />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'monthly',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotReportLatest kind="monthly" />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'monthly/:key',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotReportDetail kind="monthly" />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'topics',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotTopics />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'topics/:slug',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotTopic />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'topics/:slug/page/:page',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotTopic />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'starred',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotStarred />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'feedback',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotFeedback />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'about',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotAbout />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'terms',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotTerms />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'privacy',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotPrivacy />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'changelog',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotChangelog />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'more',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <RouteEnter>
                <HotspotMore />
                </RouteEnter>
              </Suspense>
            ),
          },
          {
            path: 'en/*',
            element: (
              <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                <HotspotEnglishEdition />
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
                <RouteEnter>
                <FeaturedConversationDetail />
                </RouteEnter>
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
                <RouteEnter>
                <TaskReviewDetail />
                </RouteEnter>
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
                    <RouteEnter>
                    <HotspotAdminSources />
                    </RouteEnter>
                  </Suspense>
                ),
              },
              {
                path: 'runs',
                element: (
                  <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                    <RouteEnter>
                    <HotspotAdminRuns />
                    </RouteEnter>
                  </Suspense>
                ),
              },
              {
                path: 'content',
                element: (
                  <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                    <RouteEnter>
                    <HotspotAdminContent />
                    </RouteEnter>
                  </Suspense>
                ),
              },
              {
                path: 'settings',
                element: (
                  <Suspense fallback={<Loading loading={true} branded className="h-full" />}>
                    <RouteEnter>
                    <HotspotAdminSettings />
                    </RouteEnter>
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
            <RouteEnter>
            <NotFound />
            </RouteEnter>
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
