import type {
  DeepSearchCardItem,
  DeepSearchChapterView,
  DeepSearchChapterWorkspaceModel,
  DeepSearchIterationOp,
  DeepSearchIterationSource,
  DeepSearchIterationView,
  DeepSearchPreviewModel,
  DeepSearchStage,
  DeepSearchTimelineCardModel,
} from "@/types/deepSearch";

const DEEP_SEARCH_STAGES: DeepSearchStage[] = [
  "extend",
  "search",
  "chapter_summary",
  "report",
];

export function isDeepSearchStage(value: unknown): value is DeepSearchStage {
  return typeof value === "string" && DEEP_SEARCH_STAGES.includes(value as DeepSearchStage);
}

export function resolveDeepSearchStage(
  stage: unknown,
  fallbackStage?: unknown
): DeepSearchStage {
  // 优先使用当前事件的 stage，再回退到兼容字段；最终固定为 search，避免未知值让 UI 卡在空状态。
  if (isDeepSearchStage(stage)) {
    return stage;
  }
  if (isDeepSearchStage(fallbackStage)) {
    return fallbackStage;
  }
  return "search";
}

export function normalizeDeepSearchQueries(value: unknown): string[] {
  // 后端可能返回单个字符串或数组，统一成去空白、去空项的数组供标题和卡片复用。
  let rawQueries: unknown[];
  if (Array.isArray(value)) {
    rawQueries = value;
  } else if (value === null || value === undefined) {
    rawQueries = [];
  } else {
    rawQueries = [value];
  }

  return rawQueries
    .map((item) => String(item ?? "").trim())
    .filter(Boolean);
}

export function formatDeepSearchQueryText(
  value: unknown,
  separator = " / "
): string {
  return normalizeDeepSearchQueries(value).join(separator);
}

export function resolveDeepSearchActionText(
  stage: unknown,
  isFinal?: boolean
): string {
  const normalizedStage = resolveDeepSearchStage(stage);

  if (normalizedStage === "report") {
    return isFinal ? "总结完成" : "正在总结";
  }
  if (normalizedStage === "chapter_summary") {
    return "章节完成";
  }
  if (normalizedStage === "search") {
    return "搜索完成";
  }
  return "正在搜索";
}

export function resolveDeepSearchTitle(
  stage: unknown,
  queries: unknown
): string {
  const normalizedStage = resolveDeepSearchStage(stage);
  const queryText = formatDeepSearchQueryText(queries);

  if (normalizedStage === "report") {
    return queryText || "研究报告";
  }
  if (normalizedStage === "chapter_summary") {
    return queryText ? `章节：${queryText}` : "章节研究";
  }
  if (normalizedStage === "extend") {
    return queryText ? `搜索中：${queryText}` : "正在搜索";
  }
  if (normalizedStage === "search") {
    return queryText ? `检索：${queryText}` : "网页检索";
  }
  return queryText ? `深度搜索：${queryText}` : "深度搜索";
}

export function buildDeepSearchExtendMarkdown(queries: unknown): string {
  const normalizedQueries = normalizeDeepSearchQueries(queries);

  if (!normalizedQueries.length) {
    return "正在拆解搜索方向，请稍候查看检索结果。";
  }

  return [
    "## 正在搜索",
    "",
    "已完成查询分解，接下来会依次检索这些方向：",
    "",
    ...normalizedQueries.map((item) => `- ${item}`),
  ].join("\n");
}

export function shouldRenderDeepSearchPreview(stage: unknown): boolean {
  const normalizedStage = resolveDeepSearchStage(stage);
  return (
    normalizedStage === "extend" ||
    normalizedStage === "search" ||
    normalizedStage === "chapter_summary"
  );
}

export function shouldRenderDeepSearchTimelineCard(stage: unknown): boolean {
  // 报告也留在时间线卡片树里；点击后仍由右侧工作区统一打开 Markdown/文件预览。
  return isDeepSearchStage(resolveDeepSearchStage(stage));
}

export function shouldRenderDeepSearchWorkspace(stage: unknown): boolean {
  const normalizedStage = resolveDeepSearchStage(stage);
  return (
    normalizedStage === "search" ||
    normalizedStage === "chapter_summary" ||
    normalizedStage === "report"
  );
}

function formatCountLabel(count: number, unit: string): string {
  if (count <= 0) {
    return "";
  }
  return `${count} ${unit}`;
}

function normalizeDeepSearchDocs(value: unknown): MESSAGE.Doc[] {
  if (!Array.isArray(value)) {
    return [];
  }

  // 某些阶段按 query 分组返回二维数组，先展平再去重，避免 UI 绑定后端分组形态。
  return value.reduce<MESSAGE.Doc[]>((result, item) => {
    if (Array.isArray(item)) {
      item.forEach((doc) => {
        if (doc && typeof doc === "object") {
          result.push(doc as MESSAGE.Doc);
        }
      });
      return result;
    }

    if (item && typeof item === "object") {
      result.push(item as MESSAGE.Doc);
    }
    return result;
  }, []);
}

function normalizeDeepSearchChapters(value: unknown): DeepSearchChapterView[] {
  if (!value) {
    return [];
  }
  const items = Array.isArray(value)
    ? value
    : typeof value === "object"
      ? Object.values(value as Record<string, unknown>)
      : [];
  const seen = new Set<string>();
  const chapters: DeepSearchChapterView[] = [];
  for (const item of items) {
    if (!item || typeof item !== "object") {
      continue;
    }
    const source = item as Record<string, unknown>;
    const title =
      String(source.title || source.chapterTitle || source.chapterContent || "").trim();
    const summary = String(
      source.summary || source.chapterSummary || source.content || ""
    ).trim();
    if (!title && !summary) {
      continue;
    }
    const chapterId = String(source.chapterId || source.id || "").trim() || undefined;
    const key = `${chapterId || ""}|${title || summary}`;
    if (seen.has(key)) {
      continue;
    }
    seen.add(key);
    chapters.push({
      chapterId,
      title: title || summary,
      summary: summary || undefined,
      iterations: normalizeDeepSearchIterations(source.iterations),
      stopReason: String(source.stopReason || "").trim() || undefined,
      summaryVersion:
        typeof source.summaryVersion === "number"
          ? source.summaryVersion
          : undefined,
    });
  }
  return chapters;
}

function normalizeIterationSource(value: unknown): DeepSearchIterationSource | null {
  if (!value || typeof value !== "object") {
    return null;
  }
  const source = value as Record<string, unknown>;
  const title = String(source.title || "").trim();
  const url = String(source.url || "").trim();
  if (!title && !url) {
    return null;
  }
  return {
    id: String(source.id || "").trim() || undefined,
    title: title || url,
    url,
  };
}

function normalizeIterationOp(value: unknown): DeepSearchIterationOp | null {
  if (!value || typeof value !== "object") {
    return null;
  }
  const op = value as Record<string, unknown>;
  const reason = String(op.reason || "").trim();
  const before = String(op.before || "").trim();
  const after = String(op.after || "").trim();
  if (!reason && !before && !after) {
    return null;
  }
  return {
    action: String(op.action || "").trim() || "replace",
    reason,
    before,
    after,
  };
}

/**
 * 后端 `iterations` 是可选字段；任何缺项都退化为空数组，
 * 未知 stopReason 保留原值由 UI 做短标签兜底，不能抛错。
 */
export function normalizeDeepSearchIterations(
  value: unknown
): DeepSearchIterationView[] {
  if (!Array.isArray(value)) {
    return [];
  }
  const iterations: DeepSearchIterationView[] = [];
  for (const item of value) {
    if (!item || typeof item !== "object") {
      continue;
    }
    const source = item as Record<string, unknown>;
    const round = Number(source.round);
    if (!Number.isFinite(round) || round <= 0) {
      continue;
    }
    const review =
      source.review && typeof source.review === "object"
        ? (source.review as Record<string, unknown>)
        : {};
    const search =
      source.search && typeof source.search === "object"
        ? (source.search as Record<string, unknown>)
        : {};
    const edit =
      source.edit && typeof source.edit === "object"
        ? (source.edit as Record<string, unknown>)
        : {};
    const addedSources = Array.isArray(search.addedSources)
      ? search.addedSources
          .map(normalizeIterationSource)
          .filter((entry): entry is DeepSearchIterationSource => Boolean(entry))
      : [];
    const ops = Array.isArray(edit.ops)
      ? edit.ops
          .map(normalizeIterationOp)
          .filter((entry): entry is DeepSearchIterationOp => Boolean(entry))
      : [];
    iterations.push({
      round,
      sufficient:
        typeof review.sufficient === "boolean" ? review.sufficient : undefined,
      gaps: Array.isArray(review.gaps)
        ? review.gaps
            .map((gap) => String(gap ?? "").trim())
            .filter(Boolean)
        : [],
      queries: Array.isArray(search.queries)
        ? search.queries
            .map((query) => String(query ?? "").trim())
            .filter(Boolean)
        : [],
      addedSources,
      droppedSourceIds: Array.isArray(search.droppedSourceIds)
        ? search.droppedSourceIds
            .map((id) => String(id ?? "").trim())
            .filter(Boolean)
        : [],
      editApplied:
        typeof edit.applied === "boolean" ? edit.applied : undefined,
      baseVersion:
        typeof edit.baseVersion === "number" ? edit.baseVersion : undefined,
      summaryVersion:
        typeof edit.summaryVersion === "number"
          ? edit.summaryVersion
          : undefined,
      ops,
    });
  }
  iterations.sort((left, right) => left.round - right.round);
  return iterations;
}

const STOP_REASON_LABELS: Record<string, string> = {
  SUFFICIENT: "证据充分，停止补搜",
  NO_ACTION: "没有可执行的补搜动作",
  NO_NEW_EVIDENCE: "补搜未带来新证据",
  EDIT_NOOP: "编辑计划无实际改动",
  NO_SUCCESSFUL_EDIT: "多轮改写均未成功",
  MAX_ROUNDS: "达到轮次上限",
  EMPTY_SUMMARY: "章节没有可用总结",
};

/** 停止原因 → 中文短标签；未知值原样返回，不能吞掉后端新枚举。 */
export function deepSearchStopReasonLabel(value: unknown): string {
  const reason = String(value || "").trim();
  if (!reason) {
    return "";
  }
  return STOP_REASON_LABELS[reason] || reason;
}

export function buildDeepSearchResultItems(value: unknown): DeepSearchCardItem[] {
  const docs = normalizeDeepSearchDocs(value);
  const seen = new Set<string>();

  // URL 和标题共同作为展示去重键；相同 URL 的不同标题仍保留，避免丢失来源上下文。
  return docs.reduce<DeepSearchCardItem[]>((result, doc, index) => {
    const url = String(doc.link || "").trim();
    const name = String(doc.title || doc.link || `搜索结果 ${index + 1}`).trim();
    const key = `${url}|${name}`;
    if (seen.has(key)) {
      return result;
    }
    seen.add(key);
    const faviconUrl = String(doc.faviconUrl || "").trim() || undefined;
    const publishedDate =
      String(doc.publishedDate || "").trim().toLowerCase() === "unknown"
        ? undefined
        : String(doc.publishedDate || "").trim() || undefined;
    result.push({
      name,
      pageContent: String(doc.content || "").trim(),
      url,
      kind: "result",
      interactive: Boolean(url),
      faviconUrl,
      publishedDate,
    });
    return result;
  }, []);
}

type DeepSearchResultMapLike = {
  messageType?: string;
  /** 服务端摊平的阶段载荷；`stage.messageType` 才是 extend/search/report。 */
  stage?: unknown;
  deepSearchStage?: string;
  chapterSummary?: string;
  chapterTitle?: string;
  chapterContent?: string;
  chapterOrder?: number;
  chapterStreaming?: boolean;
  iterations?: unknown;
  stopReason?: string;
  summaryVersion?: number;
  answer?: string;
  query?: string;
  queries?: unknown;
  isFinal?: boolean;
  chapters?: unknown;
  searchResult?: {
    query?: string[];
    docs?: unknown;
  };
};

/** 任务行的 `messageType` 是行类型（deep_search），阶段类型在 `stage` 载荷里。 */
function resolveStageType(task: DeepSearchResultMapLike): string {
  const stage = task.stage;
  if (stage && typeof stage === "object") {
    const messageType = (stage as Record<string, unknown>).messageType;
    if (isDeepSearchStage(messageType)) {
      return messageType;
    }
  }
  // 旧卡片把阶段直接写在任务 messageType 上。
  if (isDeepSearchStage(task.messageType)) {
    return task.messageType;
  }
  return task.deepSearchStage || "";
}

/** 任务 → deep_search 阶段；行类型 `deep_search` 与阶段类型分开判断。 */
export function resolveTaskDeepSearchStage(
  task?: {
    messageType?: string;
    stage?: unknown;
    deepSearchStage?: string;
  } | null
): DeepSearchStage {
  return resolveDeepSearchStage(resolveStageType((task ?? {}) as DeepSearchResultMapLike));
}

export function resolveChapterSummary(resultMap?: DeepSearchResultMapLike | null): string {
  if (!resultMap) {
    return "";
  }
  return String(
    resultMap.chapterSummary ||
      (resolveDeepSearchStage(resolveStageType(resultMap)) === "chapter_summary"
        ? resultMap.answer
        : "") ||
      ""
  ).trim();
}

function resolveChapterPreviewDescription(
  resultCount: number,
  summaryStreaming: boolean
): string {
  if (resultCount && summaryStreaming) {
    return `${formatCountLabel(resultCount, "条来源")}，正在生成章节总结，点击查看右侧详情。`;
  }
  if (resultCount) {
    return `${formatCountLabel(resultCount, "条来源")}，含章节总结，点击查看右侧详情。`;
  }
  if (summaryStreaming) {
    return "章节总结生成中，点击查看右侧详情。";
  }
  return "章节总结已生成，点击查看右侧详情。";
}

export function buildDeepSearchPreviewModel(
  task: DeepSearchResultMapLike & {
    messageType?: string;
    isFinal?: boolean;
    status?: string;
  }
): DeepSearchPreviewModel | undefined {
  if (task.messageType !== "deep_search") {
    return undefined;
  }

  // extend/search/chapter_summary 生成左侧预览；report 交给右侧工作区渲染。
  const stage = resolveDeepSearchStage(resolveStageType(task));
  if (stage === "report") {
    return undefined;
  }

  const query =
    String(task.chapterTitle || "").trim() ||
    formatDeepSearchQueryText(task.searchResult?.query) ||
    String(task.query || "").trim() ||
    "未命名搜索方向";
  const chapterSummary = resolveChapterSummary(task);
  const resultItems = buildDeepSearchResultItems(task.searchResult?.docs);
  const resultCount = resultItems.length;
  const queries = normalizeDeepSearchQueries(
    task.searchResult?.query ?? task.queries ?? task.query
  );
  const chapters = normalizeDeepSearchChapters(task.chapters);
  const summaryStreaming = Boolean(task.chapterStreaming);

  if (stage === "extend" && !chapterSummary && resultCount === 0) {
    const status = String(task.status || "").toLowerCase();
    const stopped = ["cancelled", "canceled", "stopped", "failed", "error", "timeout"].includes(status);
    return {
      stage,
      query,
      statusLabel: stopped ? "已停止" : "正在搜索",
      description: stopped
        ? "本轮搜索已停止。"
        : "已完成查询分解，正在检索这个搜索方向。",
      loading: !stopped,
      interactive: false,
      resultCount: 0,
      queries,
      chapters,
      hasSummary: false,
      summaryStreaming: false,
      sources: [],
    };
  }

  if (stage === "chapter_summary" || chapterSummary) {
    return {
      stage: chapterSummary ? "chapter_summary" : stage,
      query,
      statusLabel: summaryStreaming ? "正在总结章节" : "章节完成",
      description: resolveChapterPreviewDescription(
        resultCount,
        summaryStreaming
      ),
      loading: summaryStreaming,
      interactive: true,
      resultCount,
      queries,
      chapters,
      hasSummary: true,
      summary: chapterSummary,
      summaryStreaming,
      sources: resultItems,
    };
  }

  const searchFinished = task.isFinal !== false;
  return {
    stage: "search",
    query,
    statusLabel: searchFinished ? "搜索完成" : "正在检索",
    description: searchFinished
      ? resultCount
        ? `${formatCountLabel(resultCount, "条来源")}，点击查看右侧详情。`
        : "暂无来源，点击查看右侧结果面板。"
      : resultCount
        ? `已找到 ${formatCountLabel(resultCount, "条来源")}，仍在并行检索其他方向。`
        : "正在并行检索多个搜索方向。",
    loading: !searchFinished,
    interactive: true,
    resultCount,
    queries,
    chapters,
    hasSummary: false,
    summaryStreaming: false,
    sources: resultItems,
  };
}

export function buildDeepSearchTimelineCardModel(
  task: DeepSearchResultMapLike & { messageType?: string; isFinal?: boolean }
): DeepSearchTimelineCardModel | undefined {
  const preview = buildDeepSearchPreviewModel(task);
  if (preview) {
    return preview;
  }
  if (task.messageType !== "deep_search") {
    return undefined;
  }
  const stage = resolveDeepSearchStage(resolveStageType(task));
  if (stage !== "report") {
    return undefined;
  }
  const answer = String(task.answer || "").trim();
  const sources = buildDeepSearchResultItems(task.searchResult?.docs);
  const queries = normalizeDeepSearchQueries(
    task.searchResult?.query ?? task.queries ?? task.query
  );
  const chapters = normalizeDeepSearchChapters(task.chapters);
  return {
    stage,
    query:
      String(task.chapterTitle || "").trim() ||
      formatDeepSearchQueryText(task.searchResult?.query) ||
      String(task.query || "").trim() ||
      "研究报告",
    statusLabel: task.isFinal ? "报告完成" : "正在生成报告",
    description: task.isFinal
      ? "点击查看生成的 Markdown 研究报告。"
      : "报告生成中，点击查看最新内容。",
    loading: !task.isFinal,
    interactive: true,
    resultCount: sources.length,
    queries,
    chapters,
    hasSummary: Boolean(answer),
    summary: answer,
    summaryStreaming: !task.isFinal,
    sources,
  };
}

export function buildDeepSearchChapterWorkspaceModel(
  task: DeepSearchResultMapLike & { messageType?: string }
): DeepSearchChapterWorkspaceModel | undefined {
  if (task.messageType !== "deep_search") {
    return undefined;
  }
  const stage = resolveDeepSearchStage(resolveStageType(task));
  if (stage === "report" || stage === "extend") {
    return undefined;
  }

  const summary = resolveChapterSummary(task);
  const sources = buildDeepSearchResultItems(task.searchResult?.docs);
  if (!summary && sources.length === 0) {
    return undefined;
  }

  return {
    title:
      String(task.chapterTitle || "").trim() ||
      formatDeepSearchQueryText(task.searchResult?.query) ||
      "章节研究",
    summary,
    sources,
    order: task.chapterOrder,
    isStreaming: Boolean(task.chapterStreaming),
    iterations: normalizeDeepSearchIterations(task.iterations),
    stopReason: String(task.stopReason || "").trim() || undefined,
    summaryVersion:
      typeof task.summaryVersion === "number" ? task.summaryVersion : undefined,
  };
}

/** 来源 URL → 站点统计（按首次出现顺序，新站点追加在尾部便于亮起动画）。 */
export function deepSearchDomainStats(
  urls: string[]
): { host: string; count: number }[] {
  const order: string[] = [];
  const counts = new Map<string, number>();
  for (const raw of urls) {
    const url = String(raw || "").trim();
    if (!url) {
      continue;
    }
    let host = "";
    try {
      host = new URL(url.startsWith("http") ? url : `https://${url}`).hostname
        .replace(/^www\./, "")
        .toLowerCase();
    } catch {
      host = "";
    }
    if (!host) {
      continue;
    }
    if (!counts.has(host)) {
      order.push(host);
    }
    counts.set(host, (counts.get(host) ?? 0) + 1);
  }
  return order.map((host) => ({ host, count: counts.get(host) ?? 0 }));
}

/**
 * 章节迭代的真实计数：轮数、迭代新增来源（按 id/url 去重）、
 * 筛除来源（droppedSourceIds 去重）。没有迭代数据时全为 0，
 * 界面据此不展示，不拿总数冒充单章来源数。
 */
export function deepSearchChapterIterationStats(
  chapter: DeepSearchChapterView
): { rounds: number; addedSources: number; droppedSources: number } {
  const iterations = chapter.iterations ?? [];
  const added = new Set<string>();
  const dropped = new Set<string>();
  for (const iteration of iterations) {
    for (const source of iteration.addedSources ?? []) {
      const key = source.id || source.url;
      if (key) {
        added.add(key);
      }
    }
    for (const id of iteration.droppedSourceIds ?? []) {
      if (id) {
        dropped.add(id);
      }
    }
  }
  return {
    rounds: iterations.length,
    addedSources: added.size,
    droppedSources: dropped.size,
  };
}
