import { lazy, memo, Suspense, useEffect } from "react";
import { Outlet, useLocation, useNavigate } from "react-router-dom";
import { ConstantProvider } from "@/hooks";
import * as constants from "@/utils/constants";
// Toaster/ConfirmDialogHost 懒加载：静态 import 会把 sonner +
// alert-dialog（radix barrel）拖进入口链，冷加载骨架被上千模块请求拖住。
// 两者都是浮层、不挡首屏内容：各自 Suspense fallback=null，Outlet 不等它们。
// sonner 支持 Toaster 订阅前先 toast（订阅时回放），confirm 状态在
// store 里保留，宿主晚挂载也不会丢框。
const Toaster = lazy(() =>
  import("@/components/ui/sonner").then((m) => ({ default: m.Toaster }))
);
const ConfirmDialogHost = lazy(() =>
  import("@/components/ui/confirm-dialog").then((m) => ({
    default: m.ConfirmDialogHost,
  }))
);
import {
  AUTH_SESSION_EXPIRED_EVENT,
  type AuthSessionExpiredDetail,
} from "@/services/authSessionExpired";
import {
  buildLoginPath,
  resolveDocumentTitle,
  ROUTES,
} from "@/router/routes";

// Layout 组件：应用的主要布局结构
const Layout: CuteType.FC = memo(() => {
  const location = useLocation();
  const navigate = useNavigate();

  // 标签标题跟随路由：离开 AI热点回工作台时清掉 SEO 残留标题。
  // 待处理角标 `(n)` 前缀保留，由侧栏计数 effect 继续维护。
  useEffect(() => {
    const title = resolveDocumentTitle(location.pathname, location.search);
    if (!title) return;
    const badge = document.title.match(/^\(\d+\)\s*/)?.[0] || "";
    document.title = `${badge}${title}`;
  }, [location.pathname, location.search]);

  useEffect(() => {
    const onAuthSessionExpired = (event: Event) => {
      if (
        location.pathname === ROUTES.LOGIN ||
        location.pathname === ROUTES.REGISTER
      ) {
        return;
      }

      const detail = (event as CustomEvent<AuthSessionExpiredDetail>).detail;
      const returnUrl =
        detail?.returnUrl ||
        `${location.pathname}${location.search}${location.hash}`;
      navigate(buildLoginPath(returnUrl), { replace: true });
    };

    window.addEventListener(AUTH_SESSION_EXPIRED_EVENT, onAuthSessionExpired);
    return () => {
      window.removeEventListener(
        AUTH_SESSION_EXPIRED_EVENT,
        onAuthSessionExpired
      );
    };
  }, [location, navigate]);

  return (
    <>
      {/* 中性浮层：状态靠图标与文案区分，不再整块染色 */}
      <Suspense fallback={null}>
        <Toaster position="top-center" />
      </Suspense>
      <Suspense fallback={null}>
        <ConfirmDialogHost />
      </Suspense>
      {/* 暂时只有静态的 */}
      <ConstantProvider value={constants}>
        <Outlet />
      </ConstantProvider>
    </>
  );
});

Layout.displayName = "Layout";

export default Layout;
