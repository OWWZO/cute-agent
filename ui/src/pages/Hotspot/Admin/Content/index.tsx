import { useCallback, useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Textarea } from "@/components/ui/textarea";
import { AdminApiError, hotspotAdminApi } from "@/services/hotspot/adminApi";
import {
  AdminLoading,
  AdminNotice,
  AdminPanel,
  AdminTable,
  errorMessage,
  formatAdminTime,
  Pager,
  StatusBadge,
} from "../shared";

type Row = Record<string, unknown>;

export interface ContentData {
  page: number;
  pageSize: number;
  total: number;
  rows: Row[];
}

export interface OverrideForm {
  title: string;
  summary: string;
  reason: string;
  category: string;
  tags: string;
  score: string;
  selected: boolean;
  suppressOriginal: boolean;
}

export const EMPTY_OVERRIDE_FORM: OverrideForm = {
  title: "",
  summary: "",
  reason: "",
  category: "",
  tags: "",
  score: "",
  selected: false,
  suppressOriginal: false,
};

export function ContentContent({
  data,
  chain,
  loading,
  error,
  conflict,
  opReason,
  form,
  factPublicId,
  storyId,
  intoStoryId,
  onQuery,
  onPage,
  onOpenChain,
  onReload,
  onOpReason,
  onForm,
  onSaveOverride,
  onClearOverride,
  onVisibility,
  onSeo,
  onRerun,
  onDetach,
  onFactPublicId,
  onMove,
  onRegroup,
  onStoryId,
  onIntoStoryId,
  onMergeStory,
  onRewriteDigest,
}: {
  data: ContentData | null;
  chain: Row | null;
  loading: boolean;
  error: string | null;
  conflict: string | null;
  opReason: string;
  form: OverrideForm;
  factPublicId: string;
  storyId: string;
  intoStoryId: string;
  onQuery: (patch: { q?: string; state?: string; selected?: string; visibility?: string }) => void;
  onPage: (page: number) => void;
  onOpenChain: (id: string) => void;
  onReload: () => void;
  onOpReason: (value: string) => void;
  onForm: (patch: Partial<OverrideForm>) => void;
  onSaveOverride: () => void;
  onClearOverride: () => void;
  onVisibility: (visibility: string) => void;
  onSeo: (indexed: boolean) => void;
  onRerun: (step: string) => void;
  onDetach: () => void;
  onFactPublicId: (value: string) => void;
  onMove: () => void;
  onRegroup: () => void;
  onStoryId: (value: string) => void;
  onIntoStoryId: (value: string) => void;
  onMergeStory: () => void;
  onRewriteDigest: () => void;
}) {
  const article = (chain?.article ?? {}) as Row;
  const publication = (chain?.publication ?? {}) as Row;
  const override = (chain?.override ?? {}) as Row;
  const analyses = Array.isArray(chain?.analyses) ? (chain!.analyses as Row[]) : [];
  const membership = Array.isArray(chain?.membership) ? (chain!.membership as Row[]) : [];
  const visibility = String(publication.visibility ?? override.visibility ?? "");
  const overrideVersion = Number(override.version ?? 0);

  return (
    <div className="flex flex-col gap-4">
      {error ? <AdminNotice onRetry={onReload}>{error}</AdminNotice> : null}
      {conflict ? <AdminNotice>版本冲突：{conflict}</AdminNotice> : null}

      <AdminPanel
        title="内容搜索"
        actions={
          <div className="flex flex-wrap items-center gap-2">
            <Input
              className="h-8 w-44 text-ui-caption"
              placeholder="标题 / id / URL"
              aria-label="搜索内容"
              onChange={(event) => onQuery({ q: event.target.value })}
            />
            <select
              aria-label="处理状态"
              className="h-8 rounded-lg border border-card-border bg-background px-2 text-ui-caption"
              onChange={(event) => onQuery({ state: event.target.value })}
              defaultValue=""
            >
              <option value="">全部状态</option>
              {["new", "analyzed", "skipped", "failed", "blocked"].map((state) => (
                <option key={state} value={state}>{state}</option>
              ))}
            </select>
            <select
              aria-label="可见性"
              className="h-8 rounded-lg border border-card-border bg-background px-2 text-ui-caption"
              onChange={(event) => onQuery({ visibility: event.target.value })}
              defaultValue=""
            >
              <option value="">全部可见性</option>
              {["public", "summary-only", "withdrawn"].map((value) => (
                <option key={value} value={value}>{value}</option>
              ))}
            </select>
            <select
              aria-label="是否精选"
              className="h-8 rounded-lg border border-card-border bg-background px-2 text-ui-caption"
              onChange={(event) => onQuery({ selected: event.target.value })}
              defaultValue=""
            >
              <option value="">精选不限</option>
              <option value="true">已精选</option>
              <option value="false">未精选</option>
            </select>
          </div>
        }
      >
        {loading && !data ? (
          <AdminLoading />
        ) : (
          <AdminTable
            head={["资料", "处理", "归组", "可见性", "精选", "分数", "发现时间", "操作"]}
            rows={(data?.rows ?? []).map((row) => [
              <div key="t">
                <div className="font-semibold">{String(row.publicTitle ?? row.title ?? row.id)}</div>
                <div className="text-ui-sm text-foreground-subtle">{String(row.id)}</div>
              </div>,
              <StatusBadge key="p" value={String(row.processingState ?? "")} />,
              <StatusBadge key="g" value={String(row.groupingStatus ?? "")} />,
              String(row.visibility ?? ""),
              row.selected ? "是" : "否",
              String(row.score ?? "—"),
              formatAdminTime(String(row.discoveredAt ?? "")),
              <Button key="open" type="button" size="xs" variant="outline" onClick={() => onOpenChain(String(row.id))}>
                诊断
              </Button>,
            ])}
          />
        )}
        {data ? (
          <div className="mt-3">
            <Pager page={data.page} pageSize={data.pageSize} total={data.total} onPage={onPage} />
          </div>
        ) : null}
      </AdminPanel>

      {chain ? (
        <AdminPanel
          title={`全链路：${String(article.title ?? "")}`}
          actions={
            <div className="flex flex-wrap items-center gap-2">
              <Input
                className="h-8 w-40 text-ui-caption"
                placeholder="操作原因（必填）"
                aria-label="内容操作原因"
                value={opReason}
                onChange={(event) => onOpReason(event.target.value)}
              />
              <Button type="button" size="xs" variant="outline" onClick={onReload}>
                刷新
              </Button>
            </div>
          }
        >
          <div className="grid gap-3 sm:grid-cols-2">
            <div className="rounded-lg border border-card-border bg-background p-3 text-ui-caption">
              <p>处理：{String(article.processingState ?? "")} · 错误：{String(article.processingError ?? "—")}</p>
              <p>归组：{String(article.groupingStatus ?? "")} · 错误：{String(article.groupingError ?? "—")}</p>
              <p>公开状态：{String(publication.visibility ?? "—")} · 精选：{publication.selected ? "是" : "否"} · SEO 收录：{publication.indexable ? "是" : "否"}</p>
              <p>摘要：{String(publication.summary ?? "—")}</p>
              <p>归组成员：{membership.length === 0 ? "无" : membership.map((m) => `${String(m.factPublicId ?? m.factId)}(${String(m.role ?? "")}${m.manual ? ",人工" : ""})`).join("、")}</p>
            </div>
            <div className="rounded-lg border border-card-border bg-background p-3 text-ui-caption text-foreground-subtle">
              <p>分析记录 {analyses.length} 条</p>
              {analyses.slice(0, 3).map((item) => (
                <p key={String(item.id)}>
                  #{String(item.id)} {String(item.origin ?? "")} {String(item.model ?? "")} 分 {String(item.score ?? "—")} · {String(item.titleZh ?? "")}
                </p>
              ))}
            </div>
          </div>

          <h3 className="mb-1 mt-4 text-ui-caption font-semibold text-foreground">
            人工字段覆盖（当前版本 {overrideVersion}）
          </h3>
          <div className="grid gap-2 sm:grid-cols-2">
            <Input placeholder="标题" aria-label="覆盖标题" value={form.title} onChange={(e) => onForm({ title: e.target.value })} />
            <Input placeholder="分类" aria-label="覆盖分类" value={form.category} onChange={(e) => onForm({ category: e.target.value })} />
            <Input placeholder="标签（逗号分隔）" aria-label="覆盖标签" value={form.tags} onChange={(e) => onForm({ tags: e.target.value })} />
            <Input placeholder="分数 0~100" aria-label="覆盖分数" value={form.score} onChange={(e) => onForm({ score: e.target.value })} />
            <Textarea className="sm:col-span-2" rows={2} placeholder="摘要" aria-label="覆盖摘要" value={form.summary} onChange={(e) => onForm({ summary: e.target.value })} />
            <Textarea className="sm:col-span-2" rows={2} placeholder="推荐理由" aria-label="覆盖理由" value={form.reason} onChange={(e) => onForm({ reason: e.target.value })} />
          </div>
          <div className="mt-2 flex flex-wrap items-center gap-3 text-ui-caption text-foreground">
            <label className="flex items-center gap-1">
              <input type="checkbox" checked={form.selected} onChange={(e) => onForm({ selected: e.target.checked })} />
              人工精选
            </label>
            <label className="flex items-center gap-1">
              <input type="checkbox" checked={form.suppressOriginal} onChange={(e) => onForm({ suppressOriginal: e.target.checked })} />
              仅摘要（不展示原文）
            </label>
            <Button type="button" size="sm" onClick={onSaveOverride}>保存人工覆盖</Button>
            <Button type="button" size="sm" variant="outline" onClick={onClearOverride}>清空覆盖字段</Button>
          </div>

          <h3 className="mb-1 mt-4 text-ui-caption font-semibold text-foreground">可见性与 SEO</h3>
          <div className="flex flex-wrap items-center gap-2 text-ui-caption">
            <span>当前：{visibility || "public"}</span>
            <Button type="button" size="xs" variant="outline" onClick={() => onVisibility("public")}>公开</Button>
            <Button type="button" size="xs" variant="outline" onClick={() => onVisibility("summary-only")}>仅摘要</Button>
            <Button type="button" size="xs" variant="danger-ghost" onClick={() => onVisibility("withdrawn")}>撤回</Button>
            <Button type="button" size="xs" variant="outline" onClick={() => onSeo(true)}>允许搜索收录</Button>
            <Button type="button" size="xs" variant="outline" onClick={() => onSeo(false)}>禁止搜索收录</Button>
          </div>

          <h3 className="mb-1 mt-4 text-ui-caption font-semibold text-foreground">重跑步骤</h3>
          <div className="flex flex-wrap items-center gap-2 text-ui-caption">
            {[
              ["extract", "重抽正文"],
              ["analyze", "重新分析"],
              ["group", "重新归组"],
              ["presentation", "重算公开投影"],
            ].map(([step, label]) => (
              <Button key={step} type="button" size="xs" variant="outline" onClick={() => onRerun(step)}>
                {label}
              </Button>
            ))}
          </div>

          <h3 className="mb-1 mt-4 text-ui-caption font-semibold text-foreground">归组纠正与事件</h3>
          <div className="flex flex-wrap items-center gap-2 text-ui-caption">
            <Button type="button" size="xs" variant="outline" onClick={onDetach}>保持独立</Button>
            <Input className="h-8 w-44 text-ui-caption" placeholder="事实 publicId" aria-label="事实 publicId" value={factPublicId} onChange={(e) => onFactPublicId(e.target.value)} />
            <Button type="button" size="xs" variant="outline" onClick={onMove}>移到事实</Button>
            <Button type="button" size="xs" variant="outline" onClick={onRegroup}>显式重新归组</Button>
          </div>
          <div className="mt-2 flex flex-wrap items-center gap-2 text-ui-caption">
            <Input className="h-8 w-28 text-ui-caption" placeholder="事件 ID" aria-label="事件 ID" value={storyId} onChange={(e) => onStoryId(e.target.value)} />
            <Input className="h-8 w-28 text-ui-caption" placeholder="并入事件 ID" aria-label="并入事件 ID" value={intoStoryId} onChange={(e) => onIntoStoryId(e.target.value)} />
            <Button type="button" size="xs" variant="outline" onClick={onMergeStory}>合并事件</Button>
            <Button type="button" size="xs" variant="outline" onClick={onRewriteDigest}>重写综述</Button>
          </div>
        </AdminPanel>
      ) : (
        <AdminNotice tone="info">选择上方一条资料后，可查看全链路并执行人工更正、撤回、重跑或归组纠正。</AdminNotice>
      )}
    </div>
  );
}

export default function ContentPage() {
  const [data, setData] = useState<ContentData | null>(null);
  const [chain, setChain] = useState<Row | null>(null);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [conflict, setConflict] = useState<string | null>(null);
  const [query, setQuery] = useState({ q: "", state: "", selected: "", visibility: "", page: 1 });
  const [opReason, setOpReason] = useState("人工更正");
  const [form, setForm] = useState<OverrideForm>(EMPTY_OVERRIDE_FORM);
  const [factPublicId, setFactPublicId] = useState("");
  const [storyId, setStoryId] = useState("");
  const [intoStoryId, setIntoStoryId] = useState("");

  const load = useCallback(async (nextQuery = query) => {
    setLoading(true);
    setError(null);
    try {
      const result = await hotspotAdminApi.content.search({
        q: nextQuery.q || undefined,
        state: nextQuery.state || undefined,
        selected: nextQuery.selected || undefined,
        visibility: nextQuery.visibility || undefined,
        page: nextQuery.page,
        pageSize: 20,
      });
      setData(result);
    } catch (e) {
      setError(errorMessage(e));
    } finally {
      setLoading(false);
    }
  }, [query]);

  useEffect(() => {
    void load();
  }, [load]);

  const loadChain = useCallback(async (id: string) => {
    setSelectedId(id);
    const result = await hotspotAdminApi.content.chain(id);
    setChain(result);
    const override = (result.override ?? {}) as Row;
    const fields = (override.fields ?? {}) as Row;
    setForm({
      title: String(fields.title ?? ""),
      summary: String(fields.summary ?? ""),
      reason: String(fields.reason ?? ""),
      category: String(fields.category ?? ""),
      tags: Array.isArray(fields.tags) ? (fields.tags as unknown[]).join(",") : String(fields.tags ?? ""),
      score: fields.score == null ? "" : String(fields.score),
      selected: fields.selected === true,
      suppressOriginal: fields.suppressOriginal === true,
    });
  }, []);

  async function action(run: () => Promise<unknown>, reloadChain = true) {
    setError(null);
    setConflict(null);
    try {
      await run();
      await load();
      if (reloadChain && selectedId) {
        await loadChain(selectedId);
      }
    } catch (e) {
      if (e instanceof AdminApiError && e.status === 409) {
        setConflict(e.message);
      } else {
        setError(errorMessage(e));
      }
    }
  }

  const currentOverrideVersion = Number(((chain?.override ?? {}) as Row).version ?? 0);

  function fieldsPayload() {
    const fields: Record<string, unknown> = {};
    if (form.title.trim()) fields.title = form.title.trim();
    if (form.summary.trim()) fields.summary = form.summary.trim();
    if (form.reason.trim()) fields.reason = form.reason.trim();
    if (form.category.trim()) fields.category = form.category.trim();
    if (form.tags.trim()) fields.tags = form.tags.split(",").map((tag) => tag.trim()).filter(Boolean);
    if (form.score.trim()) fields.score = Number(form.score);
    fields.selected = form.selected;
    fields.suppressOriginal = form.suppressOriginal;
    return fields;
  }

  return (
    <ContentContent
      data={data}
      chain={chain}
      loading={loading}
      error={error}
      conflict={conflict}
      opReason={opReason}
      form={form}
      factPublicId={factPublicId}
      storyId={storyId}
      intoStoryId={intoStoryId}
      onQuery={(patch) => {
        const next = { ...query, ...patch, page: 1 };
        setQuery(next);
        void load(next);
      }}
      onPage={(page) => {
        const next = { ...query, page };
        setQuery(next);
        void load(next);
      }}
      onOpenChain={(id) => void action(() => loadChain(id), false)}
      onReload={() => void action(async () => undefined)}
      onOpReason={setOpReason}
      onForm={(patch) => setForm((current) => ({ ...current, ...patch }))}
      onSaveOverride={() => {
        if (!selectedId) return;
        void action(() => hotspotAdminApi.content.override(selectedId, {
          version: currentOverrideVersion,
          fields: fieldsPayload(),
          reason: opReason,
        }));
      }}
      onClearOverride={() => {
        if (!selectedId) return;
        void action(() => hotspotAdminApi.content.override(selectedId, {
          version: currentOverrideVersion,
          clear: ["title", "summary", "reason", "category", "tags", "score", "selected", "suppressOriginal"],
          reason: opReason,
        }));
      }}
      onVisibility={(visibility) => {
        if (!selectedId) return;
        void action(() => hotspotAdminApi.content.visibility(selectedId, {
          visibility,
          version: currentOverrideVersion,
          reason: opReason,
        }));
      }}
      onSeo={(indexed) => {
        if (!selectedId) return;
        void action(() => hotspotAdminApi.content.seo(selectedId, { indexed, reason: opReason }));
      }}
      onRerun={(step) => {
        if (!selectedId) return;
        const requestId = `${step}-${Date.now()}`;
        void action(() => hotspotAdminApi.content.rerun(selectedId, {
          step,
          requestId,
          reason: opReason,
        }));
      }}
      onDetach={() => {
        if (!selectedId) return;
        void action(() => hotspotAdminApi.content.detach(selectedId, opReason));
      }}
      onFactPublicId={setFactPublicId}
      onMove={() => {
        if (!selectedId) return;
        void action(() => hotspotAdminApi.content.move(selectedId, factPublicId, opReason));
      }}
      onRegroup={() => {
        if (!selectedId) return;
        const requestId = `regroup-${Date.now()}`;
        void action(() => hotspotAdminApi.content.regroup(selectedId, requestId, opReason));
      }}
      onStoryId={setStoryId}
      onIntoStoryId={setIntoStoryId}
      onMergeStory={() => {
        const oldId = Number(storyId);
        const targetId = Number(intoStoryId);
        if (!oldId || !targetId) return;
        void action(() => hotspotAdminApi.content.mergeStory(oldId, targetId, opReason));
      }}
      onRewriteDigest={() => {
        const id = Number(storyId);
        if (!id) return;
        void action(() => hotspotAdminApi.content.rewriteDigest(id, opReason));
      }}
    />
  );
}
