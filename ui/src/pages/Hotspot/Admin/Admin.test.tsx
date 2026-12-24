import { renderToStaticMarkup } from "react-dom/server";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { beforeEach, describe, expect, it, vi } from "vitest";

import RequireAdmin from "@/router/RequireAdmin";
import { SourcesContent, EMPTY_SOURCE_DRAFT } from "./Sources";
import { RunsContent } from "./Runs";
import { ContentContent, EMPTY_OVERRIDE_FORM } from "./Content";
import { SettingsContent } from "./Settings";

interface AuthStateMock {
  status: string;
  accessToken: null;
  user: { userId?: string; role?: string } | null;
}

const authMock = vi.hoisted(() => ({
  state: {
    status: "authenticated",
    accessToken: null,
    user: { userId: "admin", role: "ADMIN" },
  } as AuthStateMock,
}));

vi.mock("@/stores/auth", () => ({
  useAuth: () => authMock.state,
  isAdminUser: (user?: { role?: string } | null) =>
    (user === undefined ? authMock.state.user : user)?.role?.trim().toUpperCase() === "ADMIN",
}));

const noop = () => undefined;

describe("Hotspot Admin 页面", () => {
  beforeEach(() => {
    authMock.state = {
      status: "authenticated",
      accessToken: null,
      user: { userId: "admin", role: "ADMIN" },
    };
  });

  it("RequireAdmin 放行管理员、拦截非管理员、未登录跳转登录", () => {
    const adminHtml = renderToStaticMarkup(
      <MemoryRouter initialEntries={["/workspace/hotspot/sources"]}>
        <Routes>
          <Route element={<RequireAdmin />}>
            <Route path="/workspace/hotspot/sources" element={<div>后台内容</div>} />
          </Route>
        </Routes>
      </MemoryRouter>
    );
    expect(adminHtml).toContain("后台内容");

    authMock.state = {
      status: "authenticated",
      accessToken: null,
      user: { userId: "user", role: "USER" },
    };
    const forbiddenHtml = renderToStaticMarkup(
      <MemoryRouter initialEntries={["/workspace/hotspot/sources"]}>
        <Routes>
          <Route element={<RequireAdmin />}>
            <Route path="/workspace/hotspot/sources" element={<div>后台内容</div>} />
          </Route>
        </Routes>
      </MemoryRouter>
    );
    expect(forbiddenHtml).toContain("需要管理员权限");
    expect(forbiddenHtml).not.toContain("后台内容");

    authMock.state = { status: "anonymous", accessToken: null, user: null };
    const anonymousHtml = renderToStaticMarkup(
      <MemoryRouter initialEntries={["/workspace/hotspot/sources"]}>
        <Routes>
          <Route element={<RequireAdmin />}>
            <Route path="/workspace/hotspot/sources" element={<div>后台内容</div>} />
          </Route>
        </Routes>
      </MemoryRouter>
    );
    expect(anonymousHtml).not.toContain("后台内容");
  });

  it("Sources 页面展示列表、详情、试抓结果和版本冲突提示", () => {
    const html = renderToStaticMarkup(
      <SourcesContent
        data={{
          page: 1,
          pageSize: 20,
          total: 1,
          rows: [{
            id: "rss-openai",
            name: "OpenAI 博客",
            kind: "rss",
            config: { feedUrl: "https://example.com/feed.xml" },
            tags: [],
            tier: "T1",
            participationMode: "editorial",
            intervalMinutes: 30,
            siteFulltext: true,
            syndicateFulltext: false,
            enabled: true,
            health: "ok",
            failCount: 0,
          }],
          stats: { total: 1, enabled: 1, degraded: 0, failing: 0 },
        }}
        loading={false}
        error={null}
        conflict="信源已被其他人修改"
        draft={EMPTY_SOURCE_DRAFT}
        editing={null}
        preview={{ elapsedMs: 120, count: 1, items: [{ title: "新模型发布", url: "https://example.com/a" }] }}
        detail={null}
        onQuery={noop}
        onPage={noop}
        onDraftChange={noop}
        onSubmit={noop}
        onCancelEdit={noop}
        onEdit={noop}
        onDetail={noop}
        onPreviewDraft={noop}
        onPreviewSaved={noop}
        onFetchNow={noop}
        onDelete={noop}
        onClearPreview={noop}
      />
    );
    expect(html).toContain("OpenAI 博客");
    expect(html).toContain("版本冲突：信源已被其他人修改");
    expect(html).toContain("试抓完成：1 条");
    expect(html).toContain("新建信源");
  });

  it("Runs 页面展示队列积压与失败任务重试", () => {
    const html = renderToStaticMarkup(
      <RunsContent
        overview={{
          checkedAt: "2026-12-23T00:00:00Z",
          jobs: { pending: 2, running: 1, succeeded: 9, failed: 1, dead: 1 },
          processes: [{ role: "worker", alive: true, host: "local", pid: 1, lastHeartbeat: "2026-12-23T00:00:00Z" }],
          grouping: { pending: 3, failed: 1 },
          failedJobs: [{ id: 7, queue: "content.analyze", status: "dead", attempts: 5, maxAttempts: 5, lastError: "model timeout" }],
          queues: [{ queue: "content.analyze", status: "pending", count: 2, oldestAvailableAt: "2026-12-23T00:00:00Z" }],
          timeline: [],
          lagging: [],
          receipts: [],
          deliveries: [],
          errors: [],
          retrying: 1,
        }}
        jobs={{ page: 1, pageSize: 20, total: 0, rows: [] }}
        loading={false}
        error={null}
        reason="人工运维"
        group=""
        jobStatus=""
        onReason={noop}
        onGroup={noop}
        onJobStatus={noop}
        onReload={noop}
        onPage={noop}
        onRetryJob={noop}
        onRequeueFailed={noop}
      />
    );
    expect(html).toContain("model timeout");
    expect(html).toContain("失败任务");
    expect(html).toContain("批量重排队失败资料");
    expect(html).toContain("worker");
  });

  it("Content 页面未选资料时只读提示，选中后开放人工纠正", () => {
    const base = {
      data: { page: 1, pageSize: 20, total: 0, rows: [] },
      loading: false,
      error: null,
      conflict: null,
      opReason: "人工更正",
      form: EMPTY_OVERRIDE_FORM,
      factPublicId: "",
      storyId: "",
      intoStoryId: "",
      onQuery: noop,
      onPage: noop,
      onOpenChain: noop,
      onReload: noop,
      onOpReason: noop,
      onForm: noop,
      onSaveOverride: noop,
      onClearOverride: noop,
      onVisibility: noop,
      onSeo: noop,
      onRerun: noop,
      onDetach: noop,
      onFactPublicId: noop,
      onMove: noop,
      onRegroup: noop,
      onStoryId: noop,
      onIntoStoryId: noop,
      onMergeStory: noop,
      onRewriteDigest: noop,
    };
    const emptyHtml = renderToStaticMarkup(<ContentContent {...base} chain={null} />);
    expect(emptyHtml).toContain("选择上方一条资料");

    const chainHtml = renderToStaticMarkup(
      <ContentContent
        {...base}
        chain={{
          article: { title: "OpenAI 发布测试模型", processingState: "analyzed", groupingStatus: "complete" },
          publication: { visibility: "public", selected: true, indexable: true, summary: "摘要" },
          override: { version: 2, fields: { title: "人工标题" } },
          analyses: [{ id: 1, origin: "model", model: "gpt", score: 80, titleZh: "分析标题" }],
          membership: [{ factPublicId: "fact-1", role: "primary", manual: true }],
        }}
      />
    );
    expect(chainHtml).toContain("人工字段覆盖（当前版本 2）");
    expect(chainHtml).toContain("保存人工覆盖");
    expect(chainHtml).toContain("允许搜索收录");
    expect(chainHtml).toContain("保持独立");
    expect(chainHtml).toContain("合并事件");
  });

  it("Settings 页面展示预算、模型切换、通知目标和二维码上传", () => {
    const html = renderToStaticMarkup(
      <SettingsContent
        budgets={[{ service: "llm", perMinute: 60, perHour: 600, perDay: 5000, usedMinute: 2, usedHour: 10, usedDay: 30 }]}
        budgetsLoading={false}
        notifyTargets={[{ key: "feishu", purpose: "content", kind: "feishu_webhook", enabled: false, recentDeliveries: 0 }]}
        models={{
          capabilities: [{
            capability: "analysis",
            currentModel: "default",
            source: "default",
            usage: { calls: 3, succeeded: 2, failed: 1, unknown: 0, p50Ms: 100, p95Ms: 300, promptTokens: 1000, completionTokens: 200 },
          }],
          catalog: [{ modelId: "gpt-4o", modelName: "gpt-4o" }],
          history: [],
        }}
        contact={{ wechatQr: "wechatQr.png" }}
        error={null}
        reason="后台设置调整"
        budgetDrafts={{ llm: { perMinute: "60", perHour: "600", perDay: "5000" } }}
        modelDrafts={{}}
        onReason={noop}
        onBudgetDraft={noop}
        onSaveBudget={noop}
        onToggleTarget={noop}
        onModelDraft={noop}
        onSwitchModel={noop}
        onUploadContact={noop}
        onReload={noop}
      />
    );
    expect(html).toContain("付费服务预算");
    expect(html).toContain("llm");
    expect(html).toContain("analysis");
    expect(html).toContain("gpt-4o");
    expect(html).toContain("feishu");
    expect(html).toContain("微信 wechatQr.png");
  });
});
