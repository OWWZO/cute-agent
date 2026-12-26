export type ChannelKey = "all" | "news" | "x" | "firstParty";

export interface ProblemBody {
  type?: string;
  title?: string;
  status?: number;
  detail?: string;
  code?: string;
  requestId?: string;
  retryAfter?: number;
}

export interface SourceRef {
  id?: string | null;
  name: string;
}

export interface StoryRef {
  publicId: string;
  title: string;
  indexable?: boolean | null;
}

export interface SameEvent {
  id: string;
  title: string;
}

export interface FeedItemSummary {
  id: string;
  title: string;
  summary: string | null;
  reason: string | null;
  source: SourceRef;
  publishedAt: string | null;
  timelineAt: string | null;
  category: string | null;
  tags: string[];
  score: number | null;
  selected: boolean;
  channel: "news" | "x";
  x: null | Record<string, unknown>;
  sameEvent?: SameEvent | null;
  group?: GroupInfo | null;
  developments?: GroupReport[] | null;
}

export interface GroupInfo {
  factId: string | null;
  alsoFactIds?: string[];
  additionalSourceCount: number;
  reportCount: number;
  memberIds?: string[];
}

export interface GroupReport {
  id: string;
  title: string;
  source: SourceRef;
  timelineAt: string | null;
  originalUrl: string | null;
}

export interface TimelineCard {
  key: string;
  anchorAt: string | null;
  item: FeedItemSummary;
  group: GroupInfo | null;
  developments?: GroupReport[];
}

export interface HotParticipant {
  sourceId?: string | null;
  name: string;
  kind: "editorial" | "signal";
  iconUrl?: string | null;
}

export interface HotStripEntry {
  rank: number;
  title: string;
  heat: number;
  trend: string;
  storyPublicId: string | null;
  itemId: string | null;
  participants: HotParticipant[];
  participantCount: number;
}

export interface TimelineResponse {
  filters: { channel: ChannelKey; category: string | null; tag: string | null };
  cards: TimelineCard[];
  nextCursor: string | null;
  hot: HotStripEntry[] | null;
  dayCounts: Record<string, number>;
}

export interface PoolResponse {
  filters: {
    channel: ChannelKey;
    category: string | null;
    tag: string | null;
    q: string | null;
    tab: "time" | "relevance";
  };
  items: FeedItemSummary[];
  tagTopics?: Record<string, string>;
  page: number;
  pageCount: number;
  total: number;
  todayCount: number;
  freshness: string;
}

export interface ItemBody {
  zh: string | null;
  original: string | null;
  zhKind: "translation" | "original" | null;
  complete: boolean;
}

export interface SiteItemDetail extends Omit<FeedItemSummary, "x"> {
  originalTitle: string | null;
  links: { original: string | null; aihot: string };
  publishedDay: string | null;
  discoveredAt: string | null;
  story: StoryRef | null;
  readingMode: "full" | "summary-only";
  author: string | null;
  body: ItemBody | null;
  outline: Array<{ id: string; text: string; level: number }>;
  relatedStories: StoryRef[];
  topics: Array<{ slug: string; name: string }>;
  tagTopics: Record<string, string>;
  daily: { key: string; lead: boolean } | null;
  indexable: boolean;
  googleNoindex: boolean;
  markdownAvailable: boolean;
  group: GroupInfo | null;
  developments?: GroupReport[];
  followups?: StoryFollowupsResponse | null;
  hasTranslation: boolean;
  bodyLanguage: "zh" | "original";
  mentions: Array<Record<string, unknown>>;
}

export interface StoryReportView {
  id: string;
  title: string;
  summary: string | null;
  source: SourceRef & { firstParty: boolean };
  publishedAt: string | null;
  selected: boolean;
}

export interface StoryDetail {
  publicId: string;
  title: string;
  status: "active" | "watching" | "settled";
  reportCount: number;
  sourceCount: number;
  firstReportAt: string | null;
  latestAt: string | null;
  digest: string | null;
  digestUpdatedAt: string | null;
  summary: string | null;
  excerpt: { itemId?: string; text: string; sourceId?: string; sourceName: string } | null;
  latest: string | null;
  latestReportId: string | null;
  whyHot: {
    participants48h: number;
    newParticipants6h: number;
    recentReports24h: number;
    observationComplete: boolean;
    rank: number | null;
  };
  developments: Array<{
    factId: string;
    title: string;
    firstReportAt: string | null;
    reportCount: number;
    representative: StoryReportView;
  }>;
  officialReports: StoryReportView[];
  timeline: StoryReportView[];
  heat: Array<{ hour: string; heat: number; participants: number }>;
  related: Array<StoryRef & { relation: string }>;
  topics: Array<{ slug: string; name: string }>;
  mentions: Array<Record<string, unknown>>;
}

export interface StoriesArchiveResponse {
  entries: Array<{
    publicId: string;
    title: string;
    summary: string | null;
    status: "active" | "watching" | "settled";
    sourceCount: number;
    reportCount: number;
    firstReportAt: string | null;
    latestAt: string | null;
    topics: Array<{ slug: string; name: string }>;
  }>;
  page: number;
  pageCount: number;
  pageSize: number;
  total: number;
  latestAt: string | null;
}

export interface TopicGroup {
  key: string;
  name: string;
  blurb: string;
}

export interface TopicSummary {
  slug: string;
  name: string;
  group: string;
  definition: string;
  brand: { src: string | null; monogram: string; raster: boolean; fill?: boolean } | null;
  total: number;
  recent: number;
  indexable: boolean;
  latest: { id?: string; title: string; at: string } | null;
  groupName?: string;
  poolTotal?: number;
}

export interface TopicsResponse {
  groups: TopicGroup[];
  topics: TopicSummary[];
}

export interface TopicPage {
  topic: TopicSummary;
  modules: Record<string, unknown>;
  items: FeedItemSummary[];
  rows?: Array<{ anchorAt: string | null; group: GroupInfo | null; developments?: GroupReport[] }>;
  tagTopics?: Record<string, string>;
  page: number;
  pageCount: number;
  pageSize: number;
}

export interface SearchSuggestions {
  topics: Array<{ slug: string; name: string; group: string }>;
  hot: Array<{ rank: number; title: string; to: string }>;
}

export interface ReportCitation {
  itemId: string | null;
  title: string | null;
  summary: string | null;
  sourceId?: string | null;
  sourceName: string | null;
  sourceUrl?: string | null;
  sourceIconUrl?: string | null;
  firstParty: boolean;
  publishedAt: string | null;
  available: boolean;
  otherSources?: number | null;
  storyId?: string | null;
}

export interface ReportDetail {
  kind: "daily" | "weekly" | "monthly";
  key: string;
  issueNumber: number;
  title: string;
  generatedAt: string;
  windowStart?: string | null;
  windowEnd?: string | null;
  lead: { title: string; leadParagraph: string } | null;
  leadItemId: string | null;
  overview: string | null;
  highlights: ReportCitation[];
  sections: Array<{
    key?: string | null;
    label: string;
    summary: string | null;
    items: ReportCitation[];
  }>;
  flashes: ReportCitation[];
  cover: { url: string; width?: number | null; height?: number | null; caption?: string | null } | null;
  metrics: Record<string, number>;
  readingMinutes: number;
  prev: string | null;
  next: string | null;
  mentions: Array<Record<string, unknown>>;
}

export interface ReportIndexResponse {
  kind: "daily" | "weekly" | "monthly";
  items: Array<{ key: string; issueNumber: number; title: string | null; count: number }>;
}

export interface ReportNavigationResponse {
  items: Array<{ key: string; issueNumber: number; title?: string | null; count?: number }>;
}

export interface ReportLatestPage {
  index: Array<{ key: string; issueNumber: number; title?: string | null; count?: number }>;
  report: ReportDetail | null;
}

export interface SiteStats {
  sources: number;
  sourceKinds: Record<string, number>;
  items: number;
  selected: number;
  dailies: number;
  day: { collected: number; selected: number };
  sampleSources: Array<{ name: string; kind: string; heatOnly: boolean }>;
  latest: Array<{ id: string; title: string; source: string }>;
}

export interface HotResponse {
  computedAt: string | null;
  windowHours: number;
  entries: Array<{
    rank: number;
    story: StoryRef;
    heat: number;
    trend: string;
    trendPct: number | null;
    badges: string[];
    participantCount: number;
    sourceCount: number;
    sourceNames: string[];
    participants: HotParticipant[];
    spark: Array<number | null>;
    summary: string | null;
    latest: string | null;
    cover: { url: string; width?: number | null; height?: number | null } | null;
  }>;
}

export interface ChangelogRelease {
  id?: string | null;
  date: string;
  time: string;
  kind: string;
  title: string;
  body: string[];
  urgent?: boolean;
}

export interface ChangelogResponse {
  latestVersion: string;
  releases: ChangelogRelease[];
}

export interface GroupReportsResponse {
  factId: string;
  reports: GroupReport[];
}

export interface StoryFollowupsResponse {
  items: Array<{
    factId: string | null;
    representative: {
      id: string;
      title: string;
      source: SourceRef;
      timelineAt: string | null;
    };
  }>;
  more: boolean;
}

export type ItemAvailabilityMap = Record<
  string,
  { status: "public" | "summary-only" | "unavailable"; sourceName?: string | null; title?: string | null; summary?: string | null }
>;
