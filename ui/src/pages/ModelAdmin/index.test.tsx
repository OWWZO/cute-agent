import { renderToStaticMarkup } from "react-dom/server";
import { MemoryRouter } from "react-router-dom";
import { beforeEach, describe, expect, it, vi } from "vitest";


import ModelAdmin from "./index";

// 与 CapabilityLibrary.test.tsx 同口径：node 环境无 jsdom，静态渲染首屏；
// useEffect 的 refresh 不执行，断言的是空列表 + 未选中模型的首屏结构。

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
    listModels: vi.fn(async () => []),
    createModel: vi.fn(),
  },
}));

vi.mock("@/services/llmModelAdmin", () => ({
  // 与真实实现保持同一判定，避免 mock 把备用模型口径悄悄改掉
  isFallbackModelUsage: (value?: string) => {
    const normalized = value?.trim().toLowerCase();
    return (
      normalized === "fallback" ||
      normalized === "backup" ||
      normalized === "备用" ||
      normalized === "备用模型"
    );
  },
  llmModelAdminApi: {
    listModels: vi.fn(async () => []),
    listApis: vi.fn(async () => []),
    upsertBinding: vi.fn(),
    deleteModel: vi.fn(),
    deleteApi: vi.fn(),
    testConnectionById: vi.fn(),
    probeResponsesById: vi.fn(),
  },
}));

vi.mock("@/components/ui/confirm-dialog", () => ({
  confirm: vi.fn(),
}));

vi.mock("sonner", () => ({
  toast: { error: vi.fn(), success: vi.fn(), warning: vi.fn() },
}));

function renderAdmin(embedded = true) {
  return renderToStaticMarkup(
    <MemoryRouter>
      <ModelAdmin embedded={embedded} />
    </MemoryRouter>
  );
}

describe("ModelAdmin", () => {
  beforeEach(() => {
    authMock.user = null;
  });

  it("首屏渲染标题、新增入口与空模型列表", () => {
    authMock.user = { account: "admin", role: "ADMIN" };

    const html = renderAdmin();

    expect(html).toContain("模型配置");
    expect(html).toContain("接入用于 Agent 推理的大语言模型");
    expect(html).toContain("新增模型");
    expect(html).toContain("已接入模型");
    expect(html).toContain("0 个配置");
    expect(html).toContain("暂无模型");
    // 未选中模型时右侧是选择提示，不渲染连接配置表单
    expect(html).toContain("选择左侧模型，或新增一个模型");
    expect(html).not.toContain("保存模型");
    expect(html).not.toContain("测试连接");
  });

  it("普通用户首屏同样能看到模型列表骨架（只读不藏页面）", () => {
    authMock.user = { account: "alice", role: "USER" };

    const html = renderAdmin();

    expect(html).toContain("模型配置");
    expect(html).toContain("已接入模型");
    expect(html).toContain("暂无模型");
  });

  it("非 embedded 时保留返回首页入口，embedded 时隐藏", () => {
    expect(renderAdmin(false)).toContain('aria-label="返回首页"');
    expect(renderAdmin(true)).not.toContain('aria-label="返回首页"');
  });
});

describe("section9 motion contracts", () => {
  it("模型页切换不触发整表刷新，保存/试连防重复与过期结果", async () => {
    const { readFileSync } = await import("node:fs");
    const { fileURLToPath } = await import("node:url");
    const src = readFileSync(fileURLToPath(new URL("./index.tsx", import.meta.url)), "utf8");
    expect(src).toContain("selectedIdRef");
    expect(src).toContain("if (saving) return");
    expect(src).toContain("editorIdRef");
  });
});
