export type ContextMeterBreakdownItem = {
  source: string;
  chars: number;
  tokens: number;
  tokenMethod?: string;
  confidence?: string;
  tokenizer?: string;
};

export type ContextMeterView = {
  max: number;
  used?: number;
  promptTokens?: number;
  completionTokens?: number;
  sys?: number;
  tools?: number;
  history?: number;
  breakdown?: ContextMeterBreakdownItem[];
  method?: string;
  confidence?: string;
  tokenizer?: string;
  source?: "estimate" | "measured";
  carried?: boolean;
};

export type ContextMeterKind = {
  id: string;
  name: string;
  tokens: number;
  chars: number;
  percent: number;
};

export type ContextMeterModel = {
  max: number;
  used: number;
  kinds: ContextMeterKind[];
  barKinds: ContextMeterKind[];
  roomTokens: number;
};

export const CHAT_COMPACT_RATIO = 0.28;

const SOURCE_ORDER: Record<string, number> = {
  chat: 0,
  sys: 1,
  openui: 2,
  ltm: 3,
  other: 4,
  skills: 5,
  toolPrompt: 6,
  systemTools: 7,
  mcpTools: 8,
  reply: 9,
};

const SOURCE_META: Record<string, { id: string; name: string }> = {
  messages: { id: "chat", name: "对话" },
  system_prompt: { id: "sys", name: "系统提示词" },
  openui_protocol: { id: "openui", name: "智能界面" },
  long_term_memory: { id: "ltm", name: "长期记忆" },
  meta_user_context: { id: "other", name: "环境" },
  skills: { id: "skills", name: "技能" },
  tool_prompt: { id: "toolPrompt", name: "工具提示" },
  system_tool_schemas: { id: "systemTools", name: "系统工具" },
  mcp_tool_schemas: { id: "mcpTools", name: "MCP 工具" },
};

export function clampTokens(value: number | null | undefined): number {
  return typeof value === "number" && Number.isFinite(value) && value > 0
    ? value
    : 0;
}

export function formatTokenCount(tokens: number): string {
  const safe = Math.max(0, tokens);
  const rounded = Math.round(safe);
  if (rounded < 1000) {
    return String(rounded);
  }
  return `${(safe / 1000).toFixed(1)}K`;
}

export function formatPercent(ratio: number): string {
  const percent = Math.max(0, ratio) * 100;
  if (percent <= 0) {
    return "0%";
  }
  if (percent < 0.1) {
    return "<0.1%";
  }
  return `${percent.toFixed(1)}%`;
}

export function buildContextMeterKinds(
  usage: ContextMeterView | null | undefined
): ContextMeterKind[] {
  const items = usage?.breakdown ?? [];
  if (items.length === 0) {
    return [];
  }
  const byId = new Map<string, ContextMeterKind>();
  for (const item of items) {
    const meta = SOURCE_META[item.source] ?? { id: "other", name: "环境" };
    const current = byId.get(meta.id) ?? {
      id: meta.id,
      name: meta.name,
      tokens: 0,
      chars: 0,
      percent: 0,
    };
    current.tokens += clampTokens(item.tokens);
    current.chars += Math.max(0, item.chars);
    byId.set(meta.id, current);
  }
  const totalChars = [...byId.values()].reduce(
    (sum, kind) => sum + kind.chars,
    0
  );
  return [...byId.values()]
    .filter((kind) => kind.tokens > 0 || kind.chars > 0)
    .map((kind) => ({
      ...kind,
      percent: totalChars > 0 ? kind.chars / totalChars : 0,
    }))
    .sort(
      (left, right) =>
        (SOURCE_ORDER[left.id] ?? 99) - (SOURCE_ORDER[right.id] ?? 99)
    );
}

function normalizeKindsToPrompt(
  kinds: ContextMeterKind[],
  promptTarget: number
): ContextMeterKind[] {
  const rawTotal = kinds.reduce((sum, kind) => sum + kind.tokens, 0);
  if (rawTotal <= 0 || promptTarget <= 0) {
    return kinds;
  }
  const normalized = kinds.map((kind) => ({
    ...kind,
    tokens: Math.round((kind.tokens / rawTotal) * promptTarget),
  }));
  const diff =
    promptTarget - normalized.reduce((sum, kind) => sum + kind.tokens, 0);
  if (diff !== 0) {
    let largestIndex = 0;
    for (let index = 1; index < normalized.length; index++) {
      if (normalized[index].tokens > normalized[largestIndex].tokens) {
        largestIndex = index;
      }
    }
    normalized[largestIndex] = {
      ...normalized[largestIndex],
      tokens: Math.max(0, normalized[largestIndex].tokens + diff),
    };
  }
  return normalized;
}

export function resolveContextMeterModel(
  usage: ContextMeterView | null | undefined,
  contextWindow: number | null | undefined,
  compact: boolean
): ContextMeterModel {
  const max = Math.max(
    1,
    clampTokens(usage?.max) || clampTokens(contextWindow) || 100_000
  );
  const baseKinds = buildContextMeterKinds(usage);
  const replyTokens = clampTokens(usage?.completionTokens);
  const estimatedSum =
    baseKinds.length > 0
      ? baseKinds.reduce((sum, kind) => sum + kind.tokens, 0)
      : clampTokens(usage?.history) +
        clampTokens(usage?.tools) +
        clampTokens(usage?.sys);
  const measured = Math.min(
    max,
    clampTokens(usage?.used) ||
      (clampTokens(usage?.promptTokens) + replyTokens) ||
      estimatedSum
  );
  if (baseKinds.length === 0) {
    const replyKind: ContextMeterKind | null =
      replyTokens > 0
        ? {
            id: "reply",
            name: "最终回复",
            tokens: replyTokens,
            chars: 0,
            percent: 0,
          }
        : null;
    return {
      max,
      used: measured,
      kinds: [],
      barKinds: replyKind ? [replyKind] : [],
      roomTokens: Math.max(0, max - replyTokens),
    };
  }
  const promptTarget =
    clampTokens(usage?.promptTokens) > 0
      ? clampTokens(usage?.promptTokens)
      : Math.max(0, measured - replyTokens);
  const normalizedKinds = normalizeKindsToPrompt(baseKinds, promptTarget);
  const chatKind = normalizedKinds.find((kind) => kind.id === "chat");
  const compactReduction =
    compact && chatKind
      ? Math.round(chatKind.tokens * CHAT_COMPACT_RATIO)
      : 0;
  const inputKinds = normalizedKinds.map((kind) =>
    kind.id === "chat"
      ? { ...kind, tokens: Math.max(0, kind.tokens - compactReduction) }
      : kind
  );
  const visibleKinds: ContextMeterKind[] =
    replyTokens > 0
      ? [
          ...inputKinds,
          {
            id: "reply",
            name: "最终回复",
            tokens: replyTokens,
            chars: 0,
            percent: 0,
          },
        ]
      : inputKinds;
  const used = Math.max(
    0,
    visibleKinds.reduce((sum, kind) => sum + kind.tokens, 0)
  );
  const kinds = visibleKinds.map((kind) => ({
    ...kind,
    percent: used > 0 ? kind.tokens / used : 0,
  }));
  return {
    max,
    used,
    kinds,
    barKinds: kinds,
    roomTokens: Math.max(0, max - used),
  };
}
