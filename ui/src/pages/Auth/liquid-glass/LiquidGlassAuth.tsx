import { useEffect, useRef, useState } from "react";
import type { FormEvent } from "react";
import { Link, useNavigate, useSearchParams } from "react-router-dom";

import {
  authApi,
  loadCurrentUser,
  type RegisterPayload,
} from "@/services/auth";
import { setAuthSession } from "@/stores/auth";
import { normalizeReturnUrl, ROUTES } from "@/router/routes";

import Loading from "@/components/ActionPanel/Loading";
import { InlineError } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { SpinnerSlot } from "@/components/ui/spinner";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import "./liquid-glass.css";

type LiquidGlassAuthProps = {
  mode: "login" | "register";
};

function getErrorMessage(error: unknown) {
  return error instanceof Error ? error.message : "请求失败，请稍后重试";
}

function buildAuthPath(path: string, returnUrl: string, registered = false) {
  const params = new URLSearchParams({ returnUrl });
  if (registered) {
    params.set("registered", "1");
  }
  return `${path}?${params.toString()}`;
}

export default function LiquidGlassAuth({ mode }: LiquidGlassAuthProps) {
  const [loginName, setLoginName] = useState("");
  const [nickname, setNickname] = useState("");
  const [password, setPassword] = useState("");
  const [confirmPassword, setConfirmPassword] = useState("");
  const [isLoading, setIsLoading] = useState(false);
  // 登录成功到首页 chunk 到位之间的挂起态：覆盖层明确反馈，
  // 不停留在旧表单装没反应（动效批次 D）。
  const [isEntering, setIsEntering] = useState(false);
  const [errorMessage, setErrorMessage] = useState("");
  const [passwordMismatch, setPasswordMismatch] = useState(false);
  const confirmPasswordRef = useRef<HTMLInputElement>(null);
  // 装饰脉冲后台停止：页面隐藏时暂停光斑动画，回来不补播。
  const [pageHidden, setPageHidden] = useState(
    () => typeof document !== "undefined" && document.hidden
  );
  useEffect(() => {
    const sync = () => setPageHidden(document.hidden);
    document.addEventListener("visibilitychange", sync);
    return () => document.removeEventListener("visibilitychange", sync);
  }, []);

  const [searchParams] = useSearchParams();
  const navigate = useNavigate();
  const isRegister = mode === "register";
  const returnUrl = normalizeReturnUrl(searchParams.get("returnUrl"));

  // 注册成功跳登录是同组件换 mode，挂起/加载态必须复位，
  // 否则登录表单按钮会卡在「登录中」。
  useEffect(() => {
    setIsLoading(false);
    setIsEntering(false);
    setErrorMessage("");
  }, [mode]);

  const inputClassName =
    "h-11 border-white/40 bg-white/10 placeholder:text-card-foreground/50 text-card-foreground focus-visible:bg-white/15";

  const handleSubmit = async (e: FormEvent) => {
    e.preventDefault();
    // 连点/重复回车不重复提交（按钮禁用之外再守一层）。
    if (isLoading || isEntering) return;
    setErrorMessage("");
    setPasswordMismatch(false);

    if (isRegister && password !== confirmPassword) {
      // 错误紧邻字段：确认密码标 invalid 并落焦点，输入保留。
      setPasswordMismatch(true);
      setErrorMessage("两次输入的密码不一致");
      confirmPasswordRef.current?.focus();
      return;
    }

    setIsLoading(true);

    // 成功离开登录页：先亮覆盖层并预载 Home chunk 再跳转，
    // URL 变化与画面变化之间不再有旧表单停留窗口；预载失败
    // 也照常跳，路由 Suspense 的品牌 Loading 兜底。
    const enterApp = async () => {
      setIsEntering(true);
      await import("@/pages/Home").catch(() => undefined);
      navigate(returnUrl, { replace: true });
    };

    try {
      if (isRegister) {
        const payload: RegisterPayload = {
          loginName: loginName.trim(),
          password,
          nickname: nickname.trim() || "",
        };
        const session = await authApi.register(payload);
        if (session?.accessToken) {
          setAuthSession(session.accessToken, session.user ?? null);
          await loadCurrentUser().catch(() => undefined);
          await enterApp();
          return;
        }
        navigate(buildAuthPath(ROUTES.LOGIN, returnUrl, true), {
          replace: true,
        });
        return;
      }

      await authApi.login({ loginName: loginName.trim(), password });
      await loadCurrentUser().catch(() => undefined);
      await enterApp();
    } catch (error) {
      setIsEntering(false);
      setErrorMessage(getErrorMessage(error));
    } finally {
      setIsLoading(false);
    }
  };

  const nextModePath = buildAuthPath(
    isRegister ? ROUTES.LOGIN : ROUTES.REGISTER,
    returnUrl
  );
  const registered = searchParams.get("registered") === "1";

  return (
    <div
      className="liquid-glass-scope relative flex min-h-screen items-center justify-center p-4"
      style={{
        backgroundImage: "url('/images/gradient-background.jpg')",
        backgroundSize: "cover",
        backgroundPosition: "center",
        backgroundRepeat: "no-repeat",
      }}
    >
      <div
        className="absolute inset-0 opacity-0"
        style={{
          background: "rgba(0, 0, 0, 0.15)",
        }}
      ></div>

      {/* Floating glass orbs for visual interest */}
      <div
        className="absolute inset-0 overflow-hidden pointer-events-none"
        data-orbs-paused={pageHidden || undefined}
      >
        <div className="liquid-glass-orb absolute top-1/4 left-1/4 w-32 h-32 rounded-full opacity-50 animate-pulse"></div>
        <div className="liquid-glass-orb absolute top-3/4 right-1/4 w-24 h-24 rounded-full opacity-40 animate-pulse delay-1000"></div>
        <div className="liquid-glass-orb absolute top-1/2 right-1/3 w-16 h-16 rounded-full opacity-45 animate-pulse delay-500"></div>
      </div>

      <div
        className="relative z-10 w-full max-w-md flex flex-col gap-6 rounded-2xl py-6"
        style={{
          background: "rgba(255, 255, 255, 0.25)",
          backdropFilter: "blur(40px) saturate(250%)",
          WebkitBackdropFilter: "blur(40px) saturate(250%)",
          border: "1px solid rgba(255, 255, 255, 0.4)",
          boxShadow:
            "0 32px 80px rgba(0, 0, 0, 0.3), 0 16px 64px rgba(255, 255, 255, 0.2), inset 0 3px 0 rgba(255, 255, 255, 0.6), inset 0 -1px 0 rgba(255, 255, 255, 0.3)",
        }}
      >
        <div className="text-center space-y-2 px-6">
          <div className="text-3xl font-bold font-sans text-card-foreground leading-none">
            {isRegister ? "创建账号" : "欢迎回来"}
          </div>
          <div className="text-sm text-card-foreground/70 font-sans">
            {isRegister ? "注册后即可开始使用 Cute" : "登录以继续使用 Cute"}
          </div>
        </div>

        <div className="space-y-6 px-6">
          {registered && !isRegister ? (
            <div
              className="rounded-xl px-4 py-3 text-sm font-sans text-card-foreground"
              style={{
                background: "rgba(255, 255, 255, 0.35)",
                border: "1px solid rgba(255, 255, 255, 0.5)",
              }}
            >
              账号创建成功，请登录继续。
            </div>
          ) : null}

          {errorMessage ? (
            <InlineError className="rounded-xl border border-destructive/25 bg-destructive/10 px-4 py-3 font-sans">
              {errorMessage}
            </InlineError>
          ) : null}

          <form onSubmit={handleSubmit} className="space-y-4">
            <div className="space-y-2">
              <Label
                htmlFor="loginName"
                className="text-ui-caption font-normal text-card-foreground font-sans"
              >
                账号
              </Label>
              <Input
                id="loginName"
                type="text"
                autoComplete="username"
                placeholder="请输入账号"
                value={loginName}
                onChange={(e) => setLoginName(e.target.value)}
                className={inputClassName}
                required
              />
            </div>

            {isRegister ? (
              <div className="space-y-2">
                <Label
                  htmlFor="nickname"
                  className="text-ui-caption font-normal text-card-foreground font-sans"
                >
                  昵称
                </Label>
                <Input
                  id="nickname"
                  type="text"
                  maxLength={40}
                  autoComplete="nickname"
                  placeholder="请输入昵称"
                  value={nickname}
                  onChange={(e) => setNickname(e.target.value)}
                  className={inputClassName}
                  required
                />
              </div>
            ) : null}

            <div className="space-y-2">
              <Label
                htmlFor="password"
                className="text-ui-caption font-normal text-card-foreground font-sans"
              >
                密码
              </Label>
              <Input
                id="password"
                type="password"
                autoComplete={isRegister ? "new-password" : "current-password"}
                placeholder="请输入密码"
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                className={inputClassName}
                required
              />
            </div>

            {isRegister ? (
              <div className="space-y-2">
                <Label
                  htmlFor="confirmPassword"
                  className="text-ui-caption font-normal text-card-foreground font-sans"
                >
                  确认密码
                </Label>
                <Input
                  ref={confirmPasswordRef}
                  id="confirmPassword"
                  type="password"
                  autoComplete="new-password"
                  placeholder="请再次输入密码"
                  value={confirmPassword}
                  onChange={(e) => {
                    setConfirmPassword(e.target.value);
                    setPasswordMismatch(false);
                  }}
                  className={inputClassName}
                  aria-invalid={passwordMismatch || undefined}
                  aria-describedby={passwordMismatch ? "confirmPassword-error" : undefined}
                  required
                />
                {passwordMismatch ? (
                  <p id="confirmPassword-error" role="alert" className="text-ui-sm text-destructive">
                    两次输入的密码不一致
                  </p>
                ) : null}
              </div>
            ) : null}

            <Button
              type="submit"
              size="lg"
              className="w-full font-semibold"
              disabled={isLoading || isEntering}
              aria-busy={isLoading || isEntering || undefined}
            >
              <SpinnerSlot pending={isLoading || isEntering} />
              {isEntering
                ? "正在进入..."
                : isLoading
                  ? isRegister
                    ? "提交中..."
                    : "登录中..."
                  : isRegister
                    ? "创建账号"
                    : "登 录"}
            </Button>
          </form>

          <div className="text-center">
            <span className="text-sm text-card-foreground/70 font-sans">
              {isRegister ? "已有账号？" : "还没有账号？"}
            </span>
            <Link
              className="ml-1 text-ui-base font-normal text-card-foreground font-sans underline-offset-4 hover:underline transition-colors"
              to={nextModePath}
            >
              {isRegister ? "登录" : "注册"}
            </Link>
          </div>
        </div>
      </div>

      {isEntering ? (
        <div className="absolute inset-0 z-20 flex items-center justify-center bg-background/60 backdrop-blur-sm">
          <Loading loading branded delayedEnter={false} className="h-full">
            正在进入 Cute…
          </Loading>
        </div>
      ) : null}
    </div>
  );
}
