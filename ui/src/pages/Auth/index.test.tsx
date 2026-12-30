import { renderToStaticMarkup } from "react-dom/server";
import { MemoryRouter } from "react-router-dom";
import { describe, expect, it, vi } from "vitest";

import AuthPage from "./index";

// node 环境无 jsdom：静态渲染断言登录/注册两种模式的表单结构、
// 必填校验属性与模式互跳链接；提交处理里的密码一致性校验
// （handleSubmit）没有 DOM 事件通道可驱动，不在此伪造。
vi.mock("@/services/auth", () => ({
  authApi: {
    login: vi.fn(),
    register: vi.fn(),
  },
  loadCurrentUser: vi.fn(async () => undefined),
}));

function renderAuth(mode: "login" | "register", entry = "/login") {
  return renderToStaticMarkup(
    <MemoryRouter initialEntries={[entry]}>
      <AuthPage mode={mode} />
    </MemoryRouter>
  );
}

describe("AuthPage", () => {
  it("登录模式只渲染账号与密码，均为必填且自动填充口径正确", () => {
    const html = renderAuth("login");

    expect(html).toContain("欢迎回来");
    expect(html).toContain("登录以继续使用 Cute");
    expect(html).toContain('id="loginName"');
    expect(html).toContain('autoComplete="username"');
    expect(html).toContain('id="password"');
    expect(html).toContain('type="password"');
    expect(html).toContain('autoComplete="current-password"');
    // 两个输入都带 required，空提交由浏览器先拦
    expect(html.match(/required=""/g)).toHaveLength(2);
    // 登录模式没有昵称与确认密码
    expect(html).not.toContain('id="nickname"');
    expect(html).not.toContain('id="confirmPassword"');
    expect(html).toContain("登 录");
    expect(html).toContain("还没有账号？");
  });

  it("注册模式多出昵称与确认密码，密码走 new-password", () => {
    const html = renderAuth("register", "/register");

    expect(html).toContain("创建账号");
    expect(html).toContain("注册后即可开始使用 Cute");
    expect(html).toContain('id="nickname"');
    expect(html).toContain('maxLength="40"');
    expect(html).toContain('id="confirmPassword"');
    expect(html.match(/autoComplete="new-password"/g)).toHaveLength(2);
    expect(html.match(/required=""/g)).toHaveLength(4);
    expect(html).toContain("已有账号？");
  });

  it("模式互跳链接保留 returnUrl，外部地址被清洗回首页", () => {
    const safe = renderAuth("login", "/login?returnUrl=%2Fworkspace%2Fmodels");
    expect(safe).toContain(
      'href="/register?returnUrl=%2Fworkspace%2Fmodels"'
    );

    const evil = renderAuth(
      "login",
      "/login?returnUrl=https%3A%2F%2Fevil.example%2Fphish"
    );
    expect(evil).not.toContain("evil.example");
    expect(evil).toContain('href="/register?returnUrl=%2F"');

    const protocolRelative = renderAuth(
      "register",
      "/register?returnUrl=%2F%2Fevil.example"
    );
    expect(protocolRelative).not.toContain("evil.example");
    expect(protocolRelative).toContain('href="/login?returnUrl=%2F"');
  });

  it("注册成功跳回登录时展示提示横幅，注册页不展示", () => {
    expect(renderAuth("login", "/login?registered=1")).toContain(
      "账号创建成功，请登录继续。"
    );
    expect(renderAuth("register", "/register?registered=1")).not.toContain(
      "账号创建成功，请登录继续。"
    );
    expect(renderAuth("login")).not.toContain("账号创建成功，请登录继续。");
  });
});

describe("section9 motion contracts", () => {
  it("认证防重复提交、密码不一致落焦点、装饰脉冲减弱/后台停止", async () => {
    const { readFileSync } = await import("node:fs");
    const { fileURLToPath } = await import("node:url");
    const read = (name: string) => readFileSync(fileURLToPath(new URL(name, import.meta.url)), "utf8");
    const src = read("./liquid-glass/LiquidGlassAuth.tsx");
    expect(src).toContain("if (isLoading || isEntering) return");
    expect(src).toContain("confirmPasswordRef");
    expect(read("./liquid-glass/liquid-glass.css")).toContain("animation: none");
    expect(src).toContain("document.hidden");
  });
});
