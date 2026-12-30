import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { renderToStaticMarkup } from "react-dom/server";
import { MemoryRouter } from "react-router-dom";
import { beforeEach, describe, expect, it, vi } from "vitest";


import CapabilityLibrary from "./index";

// 本仓库 vitest 跑在 node 环境（无 jsdom，见 utils.test.ts 的说明），
// 页面级冒烟统一用 renderToStaticMarkup 断言首屏结构；useEffect 里的
// refresh 不会在静态渲染时执行，所以这里看到的是加载骨架首屏
// （空状态要等 refresh 落定后才出现，静态渲染看不到）。
// 服务层全部 mock，避免导入 axios 链路、也避免测试真的发请求。

// 静态渲染走 useSyncExternalStore 的 server snapshot，zustand setState
// 改不动首屏；用可控 mock 切换管理员/普通用户，判定逻辑与真实
// isAdminUser 一致（role 去空格转大写等于 ADMIN）。
const authMock = vi.hoisted(() => ({
  user: null as { account: string; role: string } | null,
}));

vi.mock("@/stores/auth", () => ({
  useAuth: () => ({
    status: authMock.user ? "authenticated" : "anonymous",
    accessToken: null,
    user: authMock.user,
  }),
  isAdminUser: (user?: { role?: string } | null) =>
    (user === undefined ? authMock.user : user)?.role?.trim().toUpperCase() ===
    "ADMIN",
}));

vi.mock("@/services/catalog", () => ({
  catalogApi: {
    listCapabilities: vi.fn(async () => ({ skills: [], mcps: [] })),
    parseSkillPackage: vi.fn(),
    uploadSkill: vi.fn(),
    createSkill: vi.fn(),
    importSkill: vi.fn(),
    createMcp: vi.fn(),
  },
}));

vi.mock("@/services/skillAdmin", () => ({
  skillAdminApi: {
    list: vi.fn(async () => []),
    parsePackage: vi.fn(),
    upload: vi.fn(),
    create: vi.fn(),
    importUrl: vi.fn(),
    remove: vi.fn(),
  },
}));

vi.mock("@/services/mcpAdmin", () => ({
  mcpAdminApi: {
    list: vi.fn(async () => []),
    create: vi.fn(),
    update: vi.fn(),
    remove: vi.fn(),
    listPrompts: vi.fn(async () => []),
    runtimeStatus: vi.fn(async () => null),
    getPrompt: vi.fn(),
    completePromptArgument: vi.fn(),
  },
}));

vi.mock("@/components/ui/confirm-dialog", () => ({
  confirm: vi.fn(),
}));

vi.mock("sonner", () => ({
  toast: { error: vi.fn(), success: vi.fn(), warning: vi.fn() },
}));

function renderLibrary(embedded = true) {
  return renderToStaticMarkup(
    <MemoryRouter>
      <CapabilityLibrary embedded={embedded} />
    </MemoryRouter>
  );
}

describe("CapabilityLibrary", () => {
  beforeEach(() => {
    authMock.user = null;
  });

  it("管理员首屏渲染标题、技能/MCP 页签与三种安装入口", () => {
    authMock.user = { account: "admin", role: "ADMIN" };

    const html = renderLibrary();

    expect(html).toContain("能力库");
    expect(html).toContain("管理可被会话启用的技能包与 MCP 连接器");
    expect(html).toContain('role="tablist"');
    expect(html).toContain('aria-label="能力类型"');
    // 默认落在技能页签，MCP 页签未选中
    expect(html).toMatch(/aria-selected="true"[^>]*>[\s\S]*?技能/);
    expect(html).toMatch(/aria-selected="false"[^>]*>[\s\S]*?MCP/);
    expect(html).toContain("技能包");
    expect(html).toContain("上传 zip");
    expect(html).toContain("粘贴新建");
    expect(html).toContain("在线导入");
    expect(html).toContain('aria-label="刷新能力库"');
    // 首帧是骨架而不是空状态：数据没回来前不闪「暂无技能」
    expect(html).toContain("cute-skeleton");
    expect(html).not.toContain("暂无技能。上传 zip");
  });

  it("普通用户走只读口径：说明是查看版，首帧骨架不闪空状态", () => {
    authMock.user = { account: "alice", role: "USER" };

    const html = renderLibrary();

    expect(html).toContain("查看当前可用的技能包与 MCP 连接器。");
    expect(html).toContain("查看已注册技能的名称、说明和来源。");
    expect(html).toContain("cute-skeleton");
    expect(html).not.toContain("暂无可查看的技能。");
    expect(html).not.toContain("暂无技能。上传 zip");
  });

  it("未登录同样按只读渲染，不误开管理口径", () => {
    const html = renderLibrary();

    expect(html).toContain("查看当前可用的技能包与 MCP 连接器。");
    expect(html).not.toContain("管理可被会话启用的技能包");
  });

  it("非 embedded 时保留返回首页入口，embedded 时隐藏", () => {
    expect(renderLibrary(false)).toContain('aria-label="返回首页"');
    expect(renderLibrary(true)).not.toContain('aria-label="返回首页"');
  });

  it("资源行按钮不与主内容重叠：主区可收缩、窄容器单列", () => {
    // 能力库嵌在侧栏右侧时视口仍宽、面板却窄：按视口断点的两列
    // 会把 MCP 行开关+按钮挤到主内容上。断点必须看容器宽度，
    // 且主区 flex 可收缩、动作区可换行不被压缩。
    const css = readFileSync(
      fileURLToPath(new URL("../../styles/workspace-admin.css", import.meta.url)),
      "utf8"
    );
    expect(css).toMatch(/\.workspace-admin-body-inner\s*\{[^}]*container-type:\s*inline-size/);
    expect(css).toMatch(/@container\s*\(max-width:\s*760px\)\s*\{[^}]*\.workspace-admin-resource-grid\s*\{[^}]*grid-template-columns:\s*minmax\(0,\s*1fr\)/s);
    expect(css).toMatch(/\.workspace-admin-resource-main\s*\{[^}]*flex:\s*1 1 auto/);
    expect(css).toMatch(/\.workspace-admin-resource-actions\s*\{[^}]*flex-wrap:\s*wrap/);
  });
});

describe("section9 motion contracts", () => {
  it("能力库刷新/Prompt 有守卫，零结果可清搜索", () => {
    const src = readFileSync(fileURLToPath(new URL("./index.tsx", import.meta.url)), "utf8");
    expect(src).toContain("refreshSeqRef");
    expect(src).toContain("promptSeqRef");
    expect(src).toContain("清除搜索");
  });
});
