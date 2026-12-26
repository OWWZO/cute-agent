import type {
  ChangelogResponse,
  GroupReportsResponse,
  HotResponse,
  ItemAvailabilityMap,
  PoolResponse,
  ProblemBody,
  ReportDetail,
  ReportIndexResponse,
  ReportLatestPage,
  ReportNavigationResponse,
  SearchSuggestions,
  SiteItemDetail,
  SiteStats,
  StoriesArchiveResponse,
  StoryDetail,
  StoryFollowupsResponse,
  TimelineResponse,
  TopicPage,
  TopicsResponse,
} from "./types";

const BASE = "/api/hotspot/site";

export class PublicApiError extends Error {
  readonly status: number;
  readonly code: string;
  readonly retryAfter: number | null;

  constructor(status: number, code: string, message: string, retryAfter?: number | null) {
    super(message);
    this.name = "PublicApiError";
    this.status = status;
    this.code = code;
    this.retryAfter = retryAfter ?? null;
  }
}

function query(params: Record<string, string | number | null | undefined>): string {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value === null || value === undefined || value === "") {
      continue;
    }
    search.set(key, String(value));
  }
  const text = search.toString();
  return text ? `?${text}` : "";
}

async function request<T>(
  path: string,
  signal?: AbortSignal,
  init?: { cache?: RequestCache }
): Promise<T> {
  const english =
    typeof window !== "undefined" &&
    (window.location.pathname === "/hotspot/en" ||
      window.location.pathname.startsWith("/hotspot/en/"));
  const localizedPath =
    english && !path.includes("lang=")
      ? `${path}${path.includes("?") ? "&" : "?"}lang=en`
      : path;
  const response = await fetch(`${BASE}${localizedPath}`, {
    headers: { Accept: "application/json" },
    signal,
    cache: init?.cache,
  });
  if (!response.ok) {
    throw await toApiError(response);
  }
  return (await response.json()) as T;
}

async function toApiError(response: Response): Promise<PublicApiError> {
  let body: ProblemBody = {};
  try {
    body = (await response.json()) as ProblemBody;
  } catch {
    body = {};
  }
  const retryAfterHeader = response.headers.get("Retry-After");
  const retryAfter = body.retryAfter ?? (retryAfterHeader ? Number(retryAfterHeader) : null);
  return new PublicApiError(
    response.status,
    body.code ?? (response.status === 410 ? "withdrawn" : "request_failed"),
    body.detail ?? body.title ?? "请求失败，请稍后再试",
    Number.isFinite(retryAfter) ? retryAfter : null
  );
}

export interface FeedbackUpload {
  content: string;
  email?: string;
  pageUrl?: string;
  screenshot?: File | null;
}

export const hotspotPublicApi = {
  meta: (signal?: AbortSignal) =>
    request<{ changelogVersion: string }>("/meta", signal),
  contact: (signal?: AbortSignal) =>
    request<{ wechatQr: string | null; feishuQr: string | null; makerAvatar: string | null }>(
      "/contact",
      signal
    ),
  changelog: (signal?: AbortSignal) => request<ChangelogResponse>("/changelog", signal),
  stats: (signal?: AbortSignal) => request<SiteStats>("/stats", signal),
  timeline: (
    params: { channel?: string; category?: string; tag?: string; cursor?: string; limit?: number },
    signal?: AbortSignal,
    opts?: { refresh?: boolean }
  ) =>
    request<TimelineResponse>(
      `/timeline${query({ ...params, refresh: opts?.refresh ? 1 : undefined })}`,
      signal,
      opts?.refresh ? { cache: "no-store" } : undefined
    ),
  pool: (
    params: {
      channel?: string;
      category?: string;
      tag?: string;
      q?: string;
      tab?: string;
      page?: number;
    },
    signal?: AbortSignal,
    opts?: { refresh?: boolean }
  ) =>
    request<PoolResponse>(
      `/pool${query({ ...params, refresh: opts?.refresh ? 1 : undefined })}`,
      signal,
      opts?.refresh ? { cache: "no-store" } : undefined
    ),
  item: (id: string, original = false, signal?: AbortSignal) =>
    request<SiteItemDetail>(
      `/items/${encodeURIComponent(id)}${original ? "/original" : ""}`,
      signal
    ),
  markdownUrl: (id: string) => `${BASE}/items/${encodeURIComponent(id)}/markdown`,
  hot: (signal?: AbortSignal) => request<HotResponse>("/hot", signal),
  stories: (page = 1, signal?: AbortSignal) =>
    request<StoriesArchiveResponse>(`/stories${query({ page })}`, signal),
  story: (publicId: string, signal?: AbortSignal) =>
    request<StoryDetail>(`/stories/${encodeURIComponent(publicId)}`, signal),
  followups: (publicId: string, exclude: string[] = [], signal?: AbortSignal) =>
    request<StoryFollowupsResponse>(
      `/stories/${encodeURIComponent(publicId)}/followups${query({ exclude: exclude.join(",") })}`,
      signal
    ),
  groupReports: (
    factId: string,
    params: { also?: string[]; channel?: string; category?: string; tag?: string } = {},
    signal?: AbortSignal
  ) =>
    request<GroupReportsResponse>(
      `/groups/${encodeURIComponent(factId)}/reports${query({
        also: params.also?.join(","),
        channel: params.channel,
        category: params.category,
        tag: params.tag,
      })}`,
      signal
    ),
  availability: (ids: string[], signal?: AbortSignal) =>
    request<ItemAvailabilityMap>(`/items/availability${query({ ids: ids.join(",") })}`, signal),
  topics: (signal?: AbortSignal) => request<TopicsResponse>("/topics", signal),
  topic: (slug: string, page = 1, signal?: AbortSignal) =>
    request<TopicPage>(`/topics/${encodeURIComponent(slug)}${query({ page })}`, signal),
  suggestions: (signal?: AbortSignal) =>
    request<SearchSuggestions>("/search/suggestions", signal),
  reportIndex: (kind: string, signal?: AbortSignal) =>
    request<ReportIndexResponse>(`/reports/${kind}`, signal),
  reportLatest: (kind: string, signal?: AbortSignal) =>
    request<ReportLatestPage>(`/reports/${kind}/latest-page`, signal),
  reportNavigation: (kind: string, key: string, signal?: AbortSignal) =>
    request<ReportNavigationResponse>(
      `/reports/${kind}/navigation/${encodeURIComponent(key)}`,
      signal
    ),
  reportMonth: (month: string, signal?: AbortSignal) =>
    request<ReportNavigationResponse>(`/reports/daily/months/${encodeURIComponent(month)}`, signal),
  report: (kind: string, key: string, signal?: AbortSignal) =>
    request<ReportDetail>(`/reports/${kind}/${encodeURIComponent(key)}`, signal),
  submitFeedback: async (
    input: FeedbackUpload,
    fetcher: typeof fetch = fetch
  ): Promise<{ id: number }> => {
    const form = new FormData();
    form.set("content", input.content);
    if (input.email) {
      form.set("email", input.email);
    }
    if (input.pageUrl) {
      form.set("pageUrl", input.pageUrl);
    }
    if (input.screenshot) {
      form.set("screenshot", input.screenshot);
    }
    const response = await fetcher(`${BASE}/feedback`, {
      method: "POST",
      body: form,
      headers: { Accept: "application/json" },
    });
    if (!response.ok) {
      throw await toApiError(response);
    }
    return (await response.json()) as { id: number };
  },
};
