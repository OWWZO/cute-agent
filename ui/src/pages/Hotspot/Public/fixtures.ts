import type {
  FeedItemSummary,
  PoolResponse,
  ReportDetail,
  SiteItemDetail,
  StoryDetail,
  TimelineResponse,
} from "@/services/hotspot/types";

const NOW = "2026-12-23T02:00:00.000Z";

export function feedItem(overrides: Partial<FeedItemSummary> = {}): FeedItemSummary {
  return {
    id: "item-1",
    title: "OpenAI 发布 GPT-5.2",
    summary: "摘要一",
    reason: "值得关注",
    source: { id: "source-1", name: "示例来源" },
    publishedAt: "2026-12-23T01:00:00.000Z",
    timelineAt: NOW,
    category: "ai-models",
    tags: ["OpenAI"],
    score: 86,
    selected: true,
    channel: "news",
    x: null,
    sameEvent: null,
    ...overrides,
  };
}

export function timeline(): TimelineResponse {
  return {
    filters: { channel: "all", category: null, tag: null },
    cards: [
      {
        key: "s10:2026-12-23",
        anchorAt: NOW,
        item: feedItem(),
        group: {
          factId: "fact-1",
          alsoFactIds: [],
          additionalSourceCount: 1,
          reportCount: 2,
          memberIds: ["item-1", "item-2"],
        },
        developments: [
          {
            id: "item-2",
            title: "Anthropic 更新模型",
            source: { id: "source-2", name: "第二来源" },
            timelineAt: "2026-12-23T01:30:00.000Z",
            originalUrl: "https://source.test/item-2",
          },
        ],
      },
    ],
    nextCursor: null,
    hot: [
      {
        rank: 1,
        title: "OpenAI 发布 GPT-5.2",
        heat: 88,
        trend: "up",
        storyPublicId: "story-1",
        itemId: "item-1",
        participants: [{ name: "示例来源", kind: "editorial" }],
        participantCount: 3,
      },
    ],
    dayCounts: { "2026-12-23": 1 },
  };
}

export function pool(): PoolResponse {
  return {
    filters: {
      channel: "all",
      category: null,
      tag: null,
      q: "OpenAI",
      tab: "relevance",
    },
    items: [feedItem()],
    tagTopics: { OpenAI: "openai" },
    page: 1,
    pageCount: 2,
    total: 45,
    todayCount: 7,
    freshness: NOW,
  };
}

export function itemDetail(overrides: Partial<SiteItemDetail> = {}): SiteItemDetail {
  return {
    id: "item-1",
    title: "OpenAI 发布 GPT-5.2",
    originalTitle: "OpenAI launches GPT-5.2",
    summary: "摘要一",
    reason: "值得关注",
    source: { id: "source-1", name: "示例来源" },
    links: {
      original: "https://source.test/item-1",
      aihot: "https://hotspot.test/hotspot/items/item-1",
    },
    publishedAt: "2026-12-22T01:00:00.000Z",
    publishedDay: "2026-12-22",
    discoveredAt: "2026-12-22T01:01:00.000Z",
    timelineAt: "2026-12-22T01:02:00.000Z",
    category: "ai-models",
    tags: ["OpenAI", "模型"],
    score: 86,
    selected: true,
    channel: "news",
    story: { publicId: "story-1", title: "OpenAI 发布 GPT-5.2" },
    readingMode: "full",
    author: "示例作者",
    body: {
      zh: "<p>这是完整的中文正文。</p>",
      original: null,
      zhKind: "translation",
      complete: true,
    },
    outline: [{ id: "h1", text: "要点", level: 2 }],
    relatedStories: [{ publicId: "story-2", title: "相关事件" }],
    topics: [{ slug: "openai", name: "OpenAI / ChatGPT" }],
    tagTopics: { OpenAI: "openai" },
    daily: { key: "2026-12-22", lead: true },
    indexable: true,
    googleNoindex: false,
    markdownAvailable: true,
    group: {
      factId: "fact-1",
      alsoFactIds: [],
      additionalSourceCount: 1,
      reportCount: 2,
      memberIds: ["item-1", "item-2"],
    },
    developments: [
      {
        id: "item-2",
        title: "Anthropic 更新模型",
        source: { id: "source-2", name: "第二来源" },
        timelineAt: NOW,
        originalUrl: "https://source.test/item-2",
      },
    ],
    hasTranslation: true,
    bodyLanguage: "zh",
    mentions: [],
    ...overrides,
  };
}

export function storyDetail(): StoryDetail {
  return {
    publicId: "story-1",
    title: "OpenAI 发布 GPT-5.2",
    status: "active",
    reportCount: 2,
    sourceCount: 2,
    firstReportAt: "2026-12-23T01:00:00.000Z",
    latestAt: NOW,
    digest: "这是一段事件综述。",
    digestUpdatedAt: NOW,
    summary: "事件摘要",
    excerpt: null,
    latest: "OpenAI 发布 GPT-5.2",
    latestReportId: "item-1",
    whyHot: {
      participants48h: 4,
      newParticipants6h: 2,
      recentReports24h: 3,
      observationComplete: true,
      rank: 1,
    },
    developments: [
      {
        factId: "fact-1",
        title: "OpenAI 发布 GPT-5.2",
        firstReportAt: "2026-12-23T01:00:00.000Z",
        reportCount: 2,
        representative: {
          id: "item-1",
          title: "OpenAI 发布 GPT-5.2",
          summary: "摘要一",
          source: { id: "source-1", name: "示例来源", firstParty: true },
          publishedAt: "2026-12-23T01:00:00.000Z",
          selected: true,
        },
      },
    ],
    officialReports: [],
    timeline: [
      {
        id: "item-1",
        title: "OpenAI 发布 GPT-5.2",
        summary: "摘要一",
        source: { id: "source-1", name: "示例来源", firstParty: true },
        publishedAt: "2026-12-23T01:00:00.000Z",
        selected: true,
      },
    ],
    heat: [
      { hour: "2026-12-22T00:00:00.000Z", heat: 2, participants: 1 },
      { hour: "2026-12-22T01:00:00.000Z", heat: 5, participants: 2 },
    ],
    related: [{ publicId: "story-2", title: "相关事件", relation: "storyline" }],
    topics: [{ slug: "openai", name: "OpenAI / ChatGPT" }],
    mentions: [],
  };
}

export function reportDetail(): ReportDetail {
  return {
    kind: "daily",
    key: "2026-12-22",
    issueNumber: 12,
    title: "GPT-5.2 发布，Agent 工具链同步更新",
    generatedAt: "2026-12-22T00:00:00.000Z",
    windowStart: "2026-12-21T00:00:00.000Z",
    windowEnd: "2026-12-22T00:00:00.000Z",
    lead: { title: "GPT-5.2 发布", leadParagraph: "今天的头号新闻。" },
    leadItemId: "item-1",
    overview: "今天的 AI 圈很热闹。",
    highlights: [
      {
        itemId: "item-1",
        title: "OpenAI 发布 GPT-5.2",
        summary: "摘要一",
        sourceId: "source-1",
        sourceName: "示例来源",
        firstParty: true,
        publishedAt: "2026-12-22T01:00:00.000Z",
        available: true,
        storyId: "story-1",
      },
    ],
    sections: [
      {
        key: "models",
        label: "模型与产品",
        summary: "重点看新模型。",
        items: [
          {
            itemId: "item-1",
            title: "OpenAI 发布 GPT-5.2",
            summary: "摘要一",
            sourceId: "source-1",
            sourceName: "示例来源",
            firstParty: true,
            publishedAt: "2026-12-22T01:00:00.000Z",
            available: true,
          },
          {
            itemId: "item-4",
            title: "已撤回条目",
            summary: null,
            sourceId: "source-1",
            sourceName: "示例来源",
            firstParty: false,
            publishedAt: "2026-12-22T00:00:00.000Z",
            available: false,
          },
        ],
      },
    ],
    flashes: [],
    cover: null,
    metrics: { totalEvents: 3 },
    readingMinutes: 3,
    prev: null,
    next: "2026-12-23",
    mentions: [],
  };
}
