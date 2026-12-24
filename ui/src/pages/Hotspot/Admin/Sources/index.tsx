import { useCallback, useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Textarea } from "@/components/ui/textarea";
import { AdminApiError, hotspotAdminApi, type AdminSource } from "@/services/hotspot/adminApi";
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

export interface SourcesData {
  page: number;
  pageSize: number;
  total: number;
  rows: AdminSource[];
  stats: { total: number; enabled: number; degraded: number; failing: number };
}

export interface SourceDraft {
  id: string;
  name: string;
  kind: string;
  configText: string;
  intervalMinutes: number;
  enabled: boolean;
  reason: string;
}

export const EMPTY_SOURCE_DRAFT: SourceDraft = {
  id: "",
  name: "",
  kind: "rss",
  configText: '{\n  "feedUrl": "https://example.com/feed.xml"\n}',
  intervalMinutes: 30,
  enabled: true,
  reason: "",
};

export function SourcesContent({
  data,
  loading,
  error,
  conflict,
  draft,
  editing,
  preview,
  detail,
  onQuery,
  onPage,
  onDraftChange,
  onSubmit,
  onCancelEdit,
  onEdit,
  onDetail,
  onPreviewDraft,
  onPreviewSaved,
  onFetchNow,
  onDelete,
  onClearPreview,
}: {
  data: SourcesData | null;
  loading: boolean;
  error: string | null;
  conflict: string | null;
  draft: SourceDraft;
  editing: AdminSource | null;
  preview: { elapsedMs: number; count: number; items: Array<Record<string, unknown>> } | null;
  detail: { source: AdminSource; fetchRuns: Array<Record<string, unknown>>; recentArticles: Array<Record<string, unknown>>; articleCount: number } | null;
  onQuery: (patch: { q?: string; kind?: string; enabled?: string }) => void;
  onPage: (page: number) => void;
  onDraftChange: (patch: Partial<SourceDraft>) => void;
  onSubmit: () => void;
  onCancelEdit: () => void;
  onEdit: (source: AdminSource) => void;
  onDetail: (id: string) => void;
  onPreviewDraft: () => void;
  onPreviewSaved: (id: string) => void;
  onFetchNow: (id: string) => void;
  onDelete: (id: string) => void;
  onClearPreview: () => void;
}) {
  return (
    <div className="flex flex-col gap-4">
      {error ? <AdminNotice>{error}</AdminNotice> : null}
      {conflict ? <AdminNotice>版本冲突：{conflict}</AdminNotice> : null}

      <AdminPanel
        title="信源列表"
        actions={
          <div className="flex flex-wrap items-center gap-2">
            <Input
              className="h-8 w-40 text-ui-caption"
              placeholder="搜索 id 或名称"
              aria-label="搜索信源"
              onChange={(event) => onQuery({ q: event.target.value })}
            />
            <select
              aria-label="信源类型"
              className="h-8 rounded-lg border border-card-border bg-background px-2 text-ui-caption"
              onChange={(event) => onQuery({ kind: event.target.value })}
              defaultValue=""
            >
              <option value="">全部类型</option>
              {["rss", "web_list", "json_list", "x_search", "mp_account", "external"].map((kind) => (
                <option key={kind} value={kind}>{kind}</option>
              ))}
            </select>
            <select
              aria-label="启用状态"
              className="h-8 rounded-lg border border-card-border bg-background px-2 text-ui-caption"
              onChange={(event) => onQuery({ enabled: event.target.value })}
              defaultValue=""
            >
              <option value="">全部状态</option>
              <option value="true">启用</option>
              <option value="false">停用</option>
            </select>
            <Button type="button" size="sm" variant="outline" onClick={() => onDetail("")}>
              刷新
            </Button>
          </div>
        }
      >
        {data ? (
          <p className="mb-2 text-ui-sm text-foreground-subtle">
            共 {data.stats.total} 个信源 · 启用 {data.stats.enabled} · 降级 {data.stats.degraded} · 失败 {data.stats.failing}
          </p>
        ) : null}
        {loading && !data ? (
          <AdminLoading />
        ) : (
          <AdminTable
            head={["信源", "类型", "状态", "健康", "频率", "上次成功", "操作"]}
            rows={(data?.rows ?? []).map((source) => [
              <div key="name">
                <div className="font-semibold">{source.name}</div>
                <div className="text-ui-sm text-foreground-subtle">{source.id}</div>
              </div>,
              source.kind,
              <StatusBadge key="enabled" value={source.enabled ? "enabled" : "paused"} />,
              <span key="health" title={source.lastError ?? undefined}>
                <StatusBadge value={source.health} />
              </span>,
              `${source.intervalMinutes} 分钟`,
              formatAdminTime(source.lastOkAt),
              <div key="actions" className="flex flex-wrap gap-1">
                <Button type="button" size="xs" variant="outline" onClick={() => onDetail(source.id)}>
                  详情
                </Button>
                <Button type="button" size="xs" variant="outline" onClick={() => onEdit(source)}>
                  编辑
                </Button>
                <Button type="button" size="xs" variant="outline" onClick={() => onPreviewSaved(source.id)}>
                  试抓
                </Button>
                <Button type="button" size="xs" variant="outline" onClick={() => onFetchNow(source.id)}>
                  立即抓取
                </Button>
                <Button type="button" size="xs" variant="danger-ghost" onClick={() => onDelete(source.id)}>
                  删除
                </Button>
              </div>,
            ])}
          />
        )}
        {data ? (
          <div className="mt-3">
            <Pager page={data.page} pageSize={data.pageSize} total={data.total} onPage={onPage} />
          </div>
        ) : null}
      </AdminPanel>

      <AdminPanel
        title={editing ? `编辑信源：${editing.id}` : "新建信源"}
        actions={
          editing ? (
            <Button type="button" size="xs" variant="ghost" onClick={onCancelEdit}>
              取消编辑
            </Button>
          ) : null
        }
      >
        <div className="grid gap-3 sm:grid-cols-2">
          <label className="flex flex-col gap-1 text-ui-caption text-foreground-subtle">
            ID
            <Input
              value={draft.id}
              disabled={Boolean(editing)}
              placeholder="字母、数字、下划线、连字符"
              onChange={(event) => onDraftChange({ id: event.target.value })}
            />
          </label>
          <label className="flex flex-col gap-1 text-ui-caption text-foreground-subtle">
            名称
            <Input value={draft.name} onChange={(event) => onDraftChange({ name: event.target.value })} />
          </label>
          <label className="flex flex-col gap-1 text-ui-caption text-foreground-subtle">
            类型
            <select
              className="h-9 rounded-lg border border-card-border bg-background px-2 text-ui-caption text-foreground"
              value={draft.kind}
              onChange={(event) => onDraftChange({ kind: event.target.value })}
            >
              {["rss", "web_list", "json_list", "x_search", "mp_account", "external"].map((kind) => (
                <option key={kind} value={kind}>{kind}</option>
              ))}
            </select>
          </label>
          <label className="flex flex-col gap-1 text-ui-caption text-foreground-subtle">
            抓取间隔（分钟）
            <Input
              type="number"
              min={1}
              value={draft.intervalMinutes}
              onChange={(event) => onDraftChange({ intervalMinutes: Number(event.target.value) || 30 })}
            />
          </label>
          <label className="flex flex-col gap-1 text-ui-caption text-foreground-subtle sm:col-span-2">
            配置 JSON
            <Textarea
              rows={6}
              className="font-mono text-ui-sm"
              value={draft.configText}
              onChange={(event) => onDraftChange({ configText: event.target.value })}
            />
          </label>
          <label className="flex flex-col gap-1 text-ui-caption text-foreground-subtle sm:col-span-2">
            操作原因（必填，进入审计）
            <Input value={draft.reason} onChange={(event) => onDraftChange({ reason: event.target.value })} />
          </label>
        </div>
        <div className="mt-3 flex flex-wrap items-center gap-2">
          <Button type="button" size="sm" onClick={onSubmit}>
            {editing ? "保存修改" : "创建信源"}
          </Button>
          <Button type="button" size="sm" variant="outline" onClick={onPreviewDraft}>
            试抓草稿（不落库）
          </Button>
        </div>
        {preview ? (
          <div className="mt-3 rounded-lg border border-card-border bg-background p-3">
            <p className="text-ui-caption text-foreground-subtle">
              试抓完成：{preview.count} 条，耗时 {preview.elapsedMs}ms
              <Button type="button" size="xs" variant="ghost" className="ml-2" onClick={onClearPreview}>
                关闭
              </Button>
            </p>
            <ul className="mt-2 space-y-1 text-ui-sm text-foreground">
              {preview.items.map((item, index) => (
                <li key={index}>{String(item.title ?? "")} · {String(item.url ?? "")}</li>
              ))}
            </ul>
          </div>
        ) : null}
      </AdminPanel>

      {detail ? (
        <AdminPanel
          title={`信源详情：${detail.source.name}`}
          actions={
            <div className="flex flex-wrap gap-1">
              <Button type="button" size="xs" variant="outline" onClick={() => onPreviewSaved(detail.source.id)}>
                试抓
              </Button>
              <Button type="button" size="xs" variant="outline" onClick={() => onFetchNow(detail.source.id)}>
                立即抓取
              </Button>
            </div>
          }
        >
          <p className="mb-2 text-ui-caption text-foreground-subtle">
            类型 {detail.source.kind} · 参与方式 {detail.source.participationMode} · 历史资料 {detail.articleCount} 条
          </p>
          <h3 className="mb-1 text-ui-caption font-semibold text-foreground">最近抓取</h3>
          <AdminTable
            head={["开始", "结束", "状态", "发现", "新增", "错误"]}
            empty="暂无抓取记录"
            rows={detail.fetchRuns.map((run) => [
              formatAdminTime(String(run.startedAt ?? "")),
              formatAdminTime(String(run.finishedAt ?? "")),
              <StatusBadge key="s" value={String(run.status ?? "")} />,
              String(run.foundCount ?? 0),
              String(run.newCount ?? 0),
              String(run.error ?? "—"),
            ])}
          />
          <h3 className="mb-1 mt-3 text-ui-caption font-semibold text-foreground">最近资料</h3>
          <AdminTable
            head={["标题", "处理状态", "归组", "发现时间"]}
            empty="暂无资料"
            rows={detail.recentArticles.map((article) => [
              String(article.title ?? article.id ?? ""),
              String(article.processingState ?? ""),
              String(article.groupingStatus ?? ""),
              formatAdminTime(String(article.discoveredAt ?? "")),
            ])}
          />
        </AdminPanel>
      ) : null}
    </div>
  );
}

export default function SourcesPage() {
  const [data, setData] = useState<SourcesData | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [conflict, setConflict] = useState<string | null>(null);
  const [query, setQuery] = useState({ q: "", kind: "", enabled: "", page: 1 });
  const [draft, setDraft] = useState<SourceDraft>(EMPTY_SOURCE_DRAFT);
  const [editing, setEditing] = useState<AdminSource | null>(null);
  const [preview, setPreview] = useState<{ elapsedMs: number; count: number; items: Array<Record<string, unknown>> } | null>(null);
  const [detail, setDetail] = useState<{ source: AdminSource; fetchRuns: Array<Record<string, unknown>>; recentArticles: Array<Record<string, unknown>>; articleCount: number } | null>(null);

  const load = useCallback(async (nextQuery = query) => {
    setLoading(true);
    setError(null);
    try {
      const result = await hotspotAdminApi.sources.list({
        q: nextQuery.q || undefined,
        kind: nextQuery.kind || undefined,
        enabled: nextQuery.enabled || undefined,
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

  function parseConfig(): Record<string, unknown> | null {
    try {
      const parsed = JSON.parse(draft.configText);
      if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
        throw new Error("config 必须是对象");
      }
      return parsed as Record<string, unknown>;
    } catch (e) {
      setError(`配置 JSON 无法解析：${errorMessage(e)}`);
      return null;
    }
  }

  async function runAction(action: () => Promise<void>) {
    setError(null);
    setConflict(null);
    try {
      await action();
    } catch (e) {
      if (e instanceof AdminApiError && e.status === 409) {
        setConflict(e.message);
      } else {
        setError(errorMessage(e));
      }
    }
  }

  async function submit() {
    const config = parseConfig();
    if (!config) {
      return;
    }
    await runAction(async () => {
      if (editing) {
        await hotspotAdminApi.sources.patch(editing.id, {
          version: editing.updatedAt,
          reason: draft.reason,
          patch: {
            name: draft.name,
            kind: draft.kind,
            config,
            intervalMinutes: draft.intervalMinutes,
            enabled: draft.enabled,
          },
        });
      } else {
        await hotspotAdminApi.sources.create({
          id: draft.id,
          name: draft.name,
          kind: draft.kind,
          config,
          intervalMinutes: draft.intervalMinutes,
          enabled: draft.enabled,
          reason: draft.reason,
        });
      }
      setEditing(null);
      setDraft(EMPTY_SOURCE_DRAFT);
      await load();
      if (detail) {
        setDetail(await hotspotAdminApi.sources.detail(detail.source.id));
      }
    });
  }

  async function openDetail(id: string) {
    if (!id) {
      await load();
      return;
    }
    await runAction(async () => {
      setDetail(await hotspotAdminApi.sources.detail(id));
    });
  }

  async function previewSaved(id: string) {
    await runAction(async () => {
      setPreview(await hotspotAdminApi.sources.previewSaved(id));
    });
  }

  async function previewDraft() {
    const config = parseConfig();
    if (!config) {
      return;
    }
    await runAction(async () => {
      setPreview(await hotspotAdminApi.sources.previewDraft({
        id: draft.id || "preview",
        name: draft.name || "preview",
        kind: draft.kind,
        config,
      }));
    });
  }

  return (
    <SourcesContent
      data={data}
      loading={loading}
      error={error}
      conflict={conflict}
      draft={draft}
      editing={editing}
      preview={preview}
      detail={detail}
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
      onDraftChange={(patch) => setDraft((current) => ({ ...current, ...patch }))}
      onSubmit={() => void submit()}
      onCancelEdit={() => {
        setEditing(null);
        setDraft(EMPTY_SOURCE_DRAFT);
      }}
      onEdit={(source) => {
        setEditing(source);
        setDraft({
          id: source.id,
          name: source.name,
          kind: source.kind,
          configText: JSON.stringify(source.config ?? {}, null, 2),
          intervalMinutes: source.intervalMinutes,
          enabled: source.enabled,
          reason: "",
        });
      }}
      onDetail={(id) => void openDetail(id)}
      onPreviewDraft={() => void previewDraft()}
      onPreviewSaved={(id) => void previewSaved(id)}
      onFetchNow={(id) => void runAction(async () => {
        await hotspotAdminApi.sources.fetchNow(id, "manual fetch");
        await load();
      })}
      onDelete={(id) => void runAction(async () => {
        await hotspotAdminApi.sources.remove(id, "delete unused source");
        if (detail?.source.id === id) {
          setDetail(null);
        }
        await load();
      })}
      onClearPreview={() => setPreview(null)}
    />
  );
}
