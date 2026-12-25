export type DeepSearchCardItemKind = "result" | "query";

export type DeepSearchCardItem = {
  name: string;
  pageContent: string;
  url: string;
  kind?: DeepSearchCardItemKind;
  interactive?: boolean;
  metaLabel?: string;
  faviconUrl?: string;
  publishedDate?: string;
};

export type DeepSearchChapterView = {
  chapterId?: string;
  title: string;
  summary?: string;
  iterations?: DeepSearchIterationView[];
  stopReason?: string;
  summaryVersion?: number;
};

export type DeepSearchIterationView = {
  round: number;
  sufficient?: boolean;
  gaps: string[];
  queries: string[];
  addedSources: DeepSearchIterationSource[];
  droppedSourceIds: string[];
  editApplied?: boolean;
  baseVersion?: number;
  summaryVersion?: number;
  ops: DeepSearchIterationOp[];
};

export type DeepSearchIterationSource = {
  id?: string;
  title: string;
  url: string;
};

export type DeepSearchIterationOp = {
  action: "replace" | "delete" | string;
  reason: string;
  before: string;
  after: string;
};

export type DeepSearchStage = "extend" | "search" | "chapter_summary" | "report";

export type DeepSearchPreviewStage = Exclude<DeepSearchStage, "report">;

export type DeepSearchPreviewModel = {
  stage: DeepSearchPreviewStage;
  query: string;
  statusLabel: string;
  description: string;
  loading: boolean;
  interactive: boolean;
  resultCount: number;
  queries?: string[];
  chapters?: DeepSearchChapterView[];
  hasSummary?: boolean;
  summary?: string;
  summaryStreaming?: boolean;
  sources?: DeepSearchCardItem[];
};

/** 时间线卡片模型。报告阶段也使用同一张卡，不切换组件树。 */
export type DeepSearchTimelineCardModel = Omit<
  DeepSearchPreviewModel,
  "stage"
> & {
  stage: DeepSearchStage;
};

export type DeepSearchChapterWorkspaceModel = {
  chapterId?: string;
  title: string;
  summary: string;
  sources: DeepSearchCardItem[];
  order?: number;
  isStreaming?: boolean;
  iterations?: DeepSearchIterationView[];
  stopReason?: string;
  summaryVersion?: number;
  /** 活动时间线数据；章节页只含本章。 */
  activity?: DeepSearchActivityModel;
};

/**
 * 活动时间线里的一章：只带渲染时间线需要的真实字段，
 * 迭代明细复用 DeepSearchIterationView，不另抄一份类型。
 */
export type DeepSearchActivityChapter = {
  title: string;
  order?: number;
  hasSummary?: boolean;
  iterations?: DeepSearchIterationView[];
  stopReason?: string;
  summaryVersion?: number;
};

/**
 * 「来源 / 活动」分栏里活动页的数据。
 *
 * 全部来自 deep_search display 的真实字段：没有耗时字段，
 * 所以活动页签不显示时长；reportState 只在报告阶段给出。
 */
export type DeepSearchActivityModel = {
  query?: string;
  stage?: DeepSearchStage;
  queries?: string[];
  chapters?: DeepSearchActivityChapter[];
  reportState?: "generating" | "done";
  isStreaming?: boolean;
};
