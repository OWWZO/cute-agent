import { Link, Navigate, Outlet, useLocation } from "react-router-dom";
import Loading from "@/components/ActionPanel/Loading";
import { buttonVariants } from "@/components/ui/button-variants";
import { isAdminUser, useAuth } from "@/stores/auth";
import { buildLoginPath, ROUTES } from "./routes";

export default function RequireAdmin() {
  const auth = useAuth();
  const location = useLocation();
  const returnUrl = `${location.pathname}${location.search}${location.hash}`;

  if (auth.status === "initializing") {
    return <Loading loading branded className="h-full" />;
  }
  if (auth.status !== "authenticated") {
    return <Navigate to={buildLoginPath(returnUrl)} replace />;
  }
  if (!isAdminUser(auth.user)) {
    return (
      <div className="mx-auto flex max-w-[var(--container-reading)] flex-col items-center gap-4 px-4 py-24 text-center">
        <h1 className="text-ui-lg font-semibold text-foreground">需要管理员权限</h1>
        <p className="text-ui-caption text-foreground-subtle">
          当前账号无权访问 AI热点后台，请使用管理员账号登录。
        </p>
        <Link
          to={ROUTES.HOTSPOT}
          data-slot="button"
          data-variant="outline"
          data-size="sm"
          className={buttonVariants({ variant: "outline", size: "sm" })}
        >返回 AI热点</Link>
      </div>
    );
  }
  return <Outlet />;
}
