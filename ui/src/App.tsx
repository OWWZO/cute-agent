import { useEffect, useLayoutEffect } from 'react';
import { RouterProvider } from 'react-router-dom';
import { MotionConfig } from 'motion/react';
import { Spinner } from '@/components/ui/spinner';
import router from './router';
// OpenUI 渲染器的样式。Tailwind v4 项目必须用 layered 入口（规则全包在 @layer openui 里），
// 否则它会以未分层样式出现、盖掉 Tailwind utilities。变量前缀 --openui-* / --iui-*，与现有主题无冲突。
import { restoreAuthSession } from '@/services/auth';
import { preloadHome } from './router/preload';
import { useAuthStore } from '@/stores/auth';
import { TimelineDebugPanel } from '@/components/ChatView/TimelineDebugPanel';

/** index.html 里首屏骨架屏的 id（见 ui/index.html 顶部注释）。 */
const BOOT_SKELETON_ID = 'boot-skeleton';

// App 组件：应用的根组件，设置全局配置和路由
const App: CuteType.FC = () => {
  // 根组件只关心登录状态；token / user 刷新不应让整个路由树重渲染。
  const status = useAuthStore((state) => state.status);

  // 骨架屏在 index.html 里、#root 之外，这里在 React 首次提交后同步摘掉：
  // useLayoutEffect 跑在 DOM 变更之后、浏览器绘制之前，所以不会闪一下空白。
  // 此处首帧要么是下面的 Spin、要么是路由内容，摘掉后一定立刻有东西可看。
  useLayoutEffect(() => {
    document.getElementById(BOOT_SKELETON_ID)?.remove();
  }, []);

  useEffect(() => {
    // Home chunk 与登录态恢复并行：不等 auth 门禁放行、路由渲染后
    // 才开始下载 Home。只在首页路径预载，热点/登录等深链不抢带宽。
    if (window.location.pathname === '/') {
      preloadHome();
    }
    void restoreAuthSession();
  }, []);

  // reducedMotion="user" 是 JS 动效的全局兜底：系统开启减弱动态时，
  // 所有 motion 组件的 transform/layout 位移统一停掉、只留 opacity，
  // 覆盖不到的时长收敛由 lib/motion 的 useEnterTransition/useSpring 补。
  return (
    <MotionConfig reducedMotion="user">
      {status === 'initializing' ? (
        <div className="flex min-h-screen items-center justify-center">
          <Spinner className="size-8" aria-label="正在恢复登录状态" />
        </div>
      ) : (
        <>
          <RouterProvider router={router} />
          <TimelineDebugPanel />
        </>
      )}
    </MotionConfig>
  );
};

export default App;
