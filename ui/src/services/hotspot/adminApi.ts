import axios from "axios";
import { getAccessToken } from "@/stores/auth";
import { refreshAccessToken } from "@/services/authTransport";
import { resolveServiceBaseUrl } from "@/utils/origin";

export class AdminApiError extends Error {
  readonly status: number;
  readonly code: string;

  constructor(status: number, code: string, message: string) {
    super(message);
    this.name = "AdminApiError";
    this.status = status;
    this.code = code;
  }
}

const client = axios.create({
  baseURL: resolveServiceBaseUrl(SERVICE_BASE_URL),
  timeout: 15000,
  withCredentials: true,
});

function authHeaders(): Record<string, string> {
  const token = getAccessToken();
  return token ? { Authorization: `Bearer ${token}` } : {};
}

interface Envelope<T> {
  code?: string | number;
  info?: string;
  msg?: string;
  data?: T;
}

const STATUS_TEXT: Record<number, string> = {
  400: "请求参数不正确",
  401: "登录状态已失效",
  403: "当前账号无权访问该接口",
  404: "资源不存在",
  409: "版本冲突，请刷新后重试",
  413: "请求内容过大",
};

async function send<T>(
  method: "get" | "post" | "patch" | "put" | "delete",
  url: string,
  options: { params?: Record<string, unknown>; data?: unknown; responseType?: "json" | "blob" } = {},
  retried = false
): Promise<T> {
  const response = await client.request<Envelope<T>>({
    method,
    url,
    params: options.params,
    data: options.data,
    responseType: options.responseType === "blob" ? "blob" : "json",
    headers: authHeaders(),
    validateStatus: () => true,
  });
  if (response.status === 401 && !retried) {
    try {
      await refreshAccessToken();
      return send<T>(method, url, options, true);
    } catch {
      throw new AdminApiError(401, "HTTP_401", "登录状态已失效，请重新登录");
    }
  }
  if (response.status >= 200 && response.status < 300) {
    if (options.responseType === "blob") {
      return response.data as unknown as T;
    }
    const body = response.data;
    if (body && (body.code === "0000" || body.code === 200)) {
      return body.data as T;
    }
    throw new AdminApiError(response.status, String(body?.code ?? "UNKNOWN"),
      body?.info || body?.msg || "请求失败");
  }
  const body = (response.data ?? {}) as Envelope<T>;
  throw new AdminApiError(
    response.status,
    String(body.code ?? `HTTP_${response.status}`),
    body.info || body.msg || STATUS_TEXT[response.status] || `请求失败（${response.status}）`
  );
}

const get = <T>(url: string, params?: Record<string, unknown>) => send<T>("get", url, { params });
const post = <T>(url: string, data?: unknown) => send<T>("post", url, { data: data ?? {} });
const patch = <T>(url: string, data?: unknown) => send<T>("patch", url, { data: data ?? {} });
const put = <T>(url: string, data?: unknown) => send<T>("put", url, { data: data ?? {} });
const del = <T>(url: string, data?: unknown) => send<T>("delete", url, { data: data ?? {} });

export interface AdminSource {
  id: string;
  name: string;
  kind: string;
  config: unknown;
  tags: unknown;
  ownerEntityId?: string | null;
  tier: string;
  selectionClass?: string | null;
  participationMode: string;
  signalGroupId?: string | null;
  uses?: unknown;
  intervalMinutes: number;
  siteFulltext: boolean;
  syndicateFulltext: boolean;
  enabled: boolean;
  health: string;
  failCount: number;
  lastFetchAt?: string | null;
  lastOkAt?: string | null;
  lastError?: string | null;
  nextFetchAt?: string | null;
  updatedAt?: string | null;
}

export interface AdminJob {
  id: number;
  queue: string;
  dedupeKey?: string | null;
  priority: number;
  status: string;
  attempts: number;
  maxAttempts: number;
  availableAt?: string | null;
  lockedBy?: string | null;
  lastError?: string | null;
  createdAt?: string | null;
  updatedAt?: string | null;
  finishedAt?: string | null;
}

const BASE = "/api/hotspot/admin";

export const hotspotAdminApi = {
  sources: {
    list: (params: Record<string, unknown> = {}) =>
      get<{ page: number; pageSize: number; total: number; rows: AdminSource[]; stats: { total: number; enabled: number; degraded: number; failing: number }; useLabels: string[] }>(`${BASE}/sources`, params),
    detail: (id: string) =>
      get<{ source: AdminSource; fetchRuns: Array<Record<string, unknown>>; recentArticles: Array<Record<string, unknown>>; articleCount: number; audit: Array<Record<string, unknown>> }>(`${BASE}/sources/${encodeURIComponent(id)}`),
    previewDraft: (body: Record<string, unknown>) =>
      post<{ elapsedMs: number; count: number; items: Array<Record<string, unknown>> }>(`${BASE}/sources/preview`, body),
    previewSaved: (id: string) =>
      post<{ elapsedMs: number; count: number; items: Array<Record<string, unknown>> }>(`${BASE}/sources/${encodeURIComponent(id)}/preview`),
    create: (body: Record<string, unknown>) => post<AdminSource>(`${BASE}/sources`, body),
    patch: (id: string, body: Record<string, unknown>) =>
      patch<AdminSource>(`${BASE}/sources/${encodeURIComponent(id)}`, body),
    fetchNow: (id: string, reason: string) =>
      post<{ jobId: number | null; status: string | null }>(`${BASE}/sources/${encodeURIComponent(id)}/fetch`, { reason }),
    remove: (id: string, reason: string) =>
      del<{ deleted: boolean }>(`${BASE}/sources/${encodeURIComponent(id)}`, { reason }),
  },
  runs: {
    overview: () => get<Record<string, unknown>>(`${BASE}/runs/overview`),
    jobs: (params: Record<string, unknown> = {}) =>
      get<{ page: number; pageSize: number; total: number; rows: AdminJob[] }>(`${BASE}/jobs`, params),
    retryJob: (id: number, reason: string) =>
      post<AdminJob>(`${BASE}/jobs/${id}/retry`, { reason }),
    requeueFailed: (group: string | null, reason: string) =>
      post<{ requeued: number }>(`${BASE}/jobs/requeue-failed`, { group, reason }),
    workers: () => get<Array<Record<string, unknown>>>(`${BASE}/workers`),
  },
  content: {
    search: (params: Record<string, unknown> = {}) =>
      get<{ page: number; pageSize: number; total: number; rows: Array<Record<string, unknown>> }>(`${BASE}/content/search`, params),
    chain: (id: string) => get<Record<string, unknown>>(`${BASE}/content/${encodeURIComponent(id)}/chain`),
    override: (id: string, body: Record<string, unknown>) =>
      post<Record<string, unknown>>(`${BASE}/content/${encodeURIComponent(id)}/override`, body),
    visibility: (id: string, body: Record<string, unknown>) =>
      post<Record<string, unknown>>(`${BASE}/content/${encodeURIComponent(id)}/visibility`, body),
    seo: (id: string, body: Record<string, unknown>) =>
      post<Record<string, unknown>>(`${BASE}/content/${encodeURIComponent(id)}/seo`, body),
    rerun: (id: string, body: Record<string, unknown>) =>
      post<Record<string, unknown>>(`${BASE}/content/${encodeURIComponent(id)}/rerun`, body),
    detach: (id: string, reason: string) =>
      post<Record<string, unknown>>(`${BASE}/content/${encodeURIComponent(id)}/grouping/detach`, { reason }),
    move: (id: string, factPublicId: string, reason: string) =>
      post<Record<string, unknown>>(`${BASE}/content/${encodeURIComponent(id)}/grouping/move`, { factPublicId, reason }),
    regroup: (id: string, requestId: string, reason: string) =>
      post<Record<string, unknown>>(`${BASE}/content/${encodeURIComponent(id)}/grouping/regroup`, { requestId, reason }),
    mergeStory: (storyId: number, intoStoryId: number, reason: string) =>
      post<Record<string, unknown>>(`${BASE}/stories/${storyId}/merge`, { intoStoryId, reason }),
    rewriteDigest: (storyId: number, reason: string) =>
      post<Record<string, unknown>>(`${BASE}/stories/${storyId}/digest/rewrite`, { reason }),
  },
  settings: {
    overview: () => get<Record<string, unknown>>(`${BASE}/settings`),
    budgets: () => get<Array<Record<string, unknown>>>(`${BASE}/budgets`),
    patchBudget: (service: string, body: Record<string, unknown>) =>
      patch<Record<string, unknown>>(`${BASE}/budgets/${encodeURIComponent(service)}`, body),
    notifyTargets: () => get<Array<Record<string, unknown>>>(`${BASE}/notifications/targets`),
    patchNotifyTarget: (key: string, enabled: boolean, reason: string) =>
      patch<Record<string, unknown>>(`${BASE}/notifications/targets/${encodeURIComponent(key)}`, { enabled, reason }),
    uploadContact: (slot: string, file: File, reason: string) => {
      const form = new FormData();
      form.append("file", file);
      form.append("reason", reason);
      return put<Record<string, unknown>>(`${BASE}/settings/contact/${slot}`, form);
    },
  },
  models: {
    overview: (days = 7) => get<Record<string, unknown>>(`${BASE}/models`, { days }),
    switchModel: (capability: string, model: string | null, reason: string) =>
      patch<Record<string, unknown>>(`${BASE}/models/${encodeURIComponent(capability)}`, { model, reason }),
  },
  evaluations: {
    runs: () => get<Array<Record<string, unknown>>>(`${BASE}/evaluations/runs`),
    run: (id: number) => get<Record<string, unknown>>(`${BASE}/evaluations/runs/${id}`),
    importRun: (body: Record<string, unknown>) => post<Record<string, unknown>>(`${BASE}/evaluations/import`, body),
  },
  feedback: {
    list: (params: Record<string, unknown> = {}) =>
      get<{ page: number; pageSize: number; total: number; rows: Array<Record<string, unknown>> }>(`${BASE}/feedback`, params),
    patch: (id: number, body: Record<string, unknown>) =>
      patch<Record<string, unknown>>(`${BASE}/feedback/${id}`, body),
    banEmail: (id: number, reason: string) =>
      post<Record<string, unknown>>(`${BASE}/feedback/${id}/ban-email`, { reason }),
    createBan: (body: Record<string, unknown>) => post<Record<string, unknown>>(`${BASE}/feedback/bans`, body),
    deleteBan: (sourceHash: string) => del<Record<string, unknown>>(`${BASE}/feedback/bans/${encodeURIComponent(sourceHash)}`),
    screenshot: (id: number) => send<Blob>("get", `${BASE}/feedback/${id}/screenshot`, { responseType: "blob" }),
    remove: (id: number, reason: string) => del<Record<string, unknown>>(`${BASE}/feedback/${id}`, { reason }),
  },
};
