import type {
  ConversationHistoryPage,
  ConversationRunSummary,
} from "@/services/agentConversation";
import type { SessionRunTimelineSource } from "@/hooks/useSessionTimeline";
import {
  buildConversationTaskData,
  combineData,
} from "@/utils/chat";
import { extractArtifactSection } from "@/utils/artifactContent";
import { normalizeRunStatus } from "@/utils/runStatus";
import { isSubAgentSessionId } from "@/utils/sessionTree";
import { isRunFinalStatus } from "@/utils/timeline/timelineStore";
import { timelineItemsToReplayFrames } from "@/utils/timelineItems";
import { normalizeAgentUiEvent } from "./agentEventContract";
import { canBecomeConclusion } from "./conclusionEligibility";
import { hasConclusionContent } from "./conclusionContent";
import { applyTimelineSourcesToChat } from "./timelineProjection";

export type BuildSessionTimelineRoundsInput = {
  sessionId: string;
  history?: ConversationHistoryPage | null;
  sources?: Record<string, SessionRunTimelineSource>;
  pendingRun?: {
    requestId: string;
    query: string;
    backgroundWake?: boolean;
  } | null;
  fallbackQuery?: string;
  includeFallbackRun?: boolean;
  isClusterMode?: boolean;
};

function asText(value: unknown): string {
  return typeof value === "string" ? value.trim() : "";
}

function asRecord(value: unknown): Record<string, unknown> | undefined {
  return value && typeof value === "object" && !Array.isArray(value)
    ? value as Record<string, unknown>
    : undefined;
}

function resolveExplicitPreviewConclusion(
  source?: SessionRunTimelineSource
): string {
  if (!source) {
    return "";
  }
  const canonicalFrames = timelineItemsToReplayFrames(source.items);
  const frames = canonicalFrames.length
    ? canonicalFrames
    : source.replayFrames || [];
  let conclusion = "";
  for (const frame of frames) {
    const eventData = asRecord(frame.resultMap?.eventData);
    const resultMap = asRecord(eventData?.resultMap) ?? eventData;
    const envelope = normalizeAgentUiEvent({
      frame,
      eventData: eventData as MESSAGE.EventData | undefined,
    });
    if (!canBecomeConclusion(envelope, { frame })) {
      continue;
    }
    const text = asText(resultMap?.result)
      || asText(resultMap?.taskSummary)
      || asText(eventData?.result);
    if (text) {
      conclusion = text;
    }
  }
  return conclusion;
}

/**
 * 该 source 里已经作为助手正文出现过的文本。
 *
 * <p>ledger 的 `finalSummaryText` 是“run 终答摘要”，它可能与已经投影出来的
 * 终轮正文完全相同。结论区只应显示一次：如果同一段文字已经是时间线里的助手行，
 * 就不能再拿摘要复制一份。</p>
 */
function collectAssistantTexts(
  source?: SessionRunTimelineSource
): Set<string> {
  const texts = new Set<string>();
  if (!source) {
    return texts;
  }
  const canonicalFrames = timelineItemsToReplayFrames(source.items);
  const frames = canonicalFrames.length
    ? canonicalFrames
    : source.replayFrames || [];
  for (const frame of frames) {
    const eventData = asRecord(frame.resultMap?.eventData);
    if (!eventData) {
      continue;
    }
    const task = asRecord(eventData.resultMap) ?? eventData;
    const type = asText(task.messageType) || asText(eventData.messageType);
    if (
      type !== "agent_stream"
      && type !== "tool_thought"
      && type !== "result"
      && type !== "task_summary"
    ) {
      continue;
    }
    const text = asText(task.result)
      || asText(task.taskSummary)
      || asText(task.toolThought);
    if (text) {
      texts.add(text);
    }
  }
  return texts;
}

function createSessionRunShell(
  sessionId: string,
  run: ConversationRunSummary,
  fallbackQuery: string | undefined,
  loaded: boolean,
  agentType?: CHAT.ChatItem["agentType"]
): CHAT.ChatItem {
  const status = normalizeRunStatus(run.status);
  return {
    sessionId,
    requestId: run.requestId,
    query: asText(run.queryPreview) || asText(fallbackQuery),
    backgroundWake: run.runKind === "background_wake" || undefined,
    runKind: run.runKind === "background_wake" ? "background_wake" : "user",
    files: [],
    responseType: "txt",
    agentType,
    loading: status === "RUNNING",
    forceStop: status === "STOPPED",
    tasks: [],
    thought: "",
    response: "",
    taskStatus: 0,
    tip: status === "WAITING_INPUT" ? "需要你的帮助" : "",
    multiAgent: { tasks: [] },
    timeline: [],
    startedAt: run.startedAt,
    finishedAt: run.finishedAt,
    replayLoaded: loaded,
    replayAvailable: run.hasReplay,
    metrics: { status },
  } as CHAT.ChatItem;
}

function applyRunMetadata(chat: CHAT.ChatItem, statusValue: string, run: ConversationRunSummary) {
  const status = normalizeRunStatus(statusValue || run.status);
  chat.loading = status === "RUNNING";
  chat.forceStop = status === "STOPPED";
  chat.metrics = {
    ...(chat.metrics || {}),
    status,
  };
  if (status === "WAITING_INPUT") {
    chat.loading = false;
    chat.tip = "需要你的帮助";
  }
  if (typeof run.durationMs === "number" && Number.isFinite(run.durationMs)) {
    chat.runDurationMs = run.durationMs;
    chat.runTimingSource = "ledger";
  }
  if (run.contextUsage) {
    chat.contextUsage = {
      max: run.contextUsage.max,
      promptTokens: run.contextUsage.promptTokens,
      ...(typeof run.contextUsage.sys === "number" ? { sys: run.contextUsage.sys } : {}),
      ...(typeof run.contextUsage.tools === "number" ? { tools: run.contextUsage.tools } : {}),
      ...(typeof run.contextUsage.history === "number" ? { history: run.contextUsage.history } : {}),
    };
  }
}

function applyLegacySummaryConclusion(
  chat: CHAT.ChatItem,
  run: ConversationRunSummary
): CHAT.Task | undefined {
  if (
    hasConclusionContent(chat.conclusion)
    || !isRunFinalStatus(normalizeRunStatus(run.status))
  ) {
    return hasConclusionContent(chat.conclusion) ? chat.conclusion : undefined;
  }
  const summary = asText(run.finalSummaryText) || asText(run.finalSummaryPreview);
  if (!summary) {
    return undefined;
  }
  const artifactKeys = extractArtifactSection(summary)?.artifactKeys || [];
  const messageId = `${run.requestId}-summary`;
  chat.conclusion = {
    id: messageId,
    messageId,
    messageType: "result",
    requestId: run.requestId,
    result: summary,
    taskSummary: summary,
    finish: true,
    isFinal: true,
    ...(artifactKeys.length ? { artifactKeys } : {}),
    resultMap: {
      result: summary,
      taskSummary: summary,
      isFinal: true,
      finish: true,
      fileList: [],
      ...(artifactKeys.length ? { artifactKeys } : {}),
    } as unknown as MESSAGE.ResultMap,
  } as unknown as CHAT.Task;
  return chat.conclusion;
}

function applySourceFallbackConclusion(
  chat: CHAT.ChatItem,
  run: ConversationRunSummary,
  statusValue?: string,
  source?: SessionRunTimelineSource
) {
  if (hasConclusionContent(chat.conclusion)) {
    return;
  }
  const terminal = isRunFinalStatus(normalizeRunStatus(statusValue || run.status));
  const explicitConclusion = resolveExplicitPreviewConclusion(source);
  const ledgerSummary = asText(run.finalSummaryText)
    || asText(run.finalSummaryPreview);
  // 结论优先取 canonical 行；只有在行里找不到终答、且摘要文本没有作为
  // 助手行出现过时，才用 ledger 摘要兜底。
  const summary = explicitConclusion
    || (terminal && ledgerSummary && !collectAssistantTexts(source).has(ledgerSummary)
      ? ledgerSummary
      : "");
  if (!summary) {
    return;
  }
  const artifactKeys = extractArtifactSection(summary)?.artifactKeys || [];
  const messageId = `${run.requestId}-summary`;
  combineData({
    taskId: run.requestId || `${Date.now()}`,
    taskOrder: 1,
    messageType: "task",
    messageOrder: 1,
    messageId,
    resultMap: {
      requestId: run.requestId,
      messageId,
      messageType: "result",
      messageTime: String(run.finishedAt || run.startedAt || Date.now()),
      result: summary,
      taskSummary: summary,
      fileList: [],
      isFinal: true,
      finish: true,
      ...(artifactKeys.length ? { artifactKeys } : {}),
    },
  } as unknown as MESSAGE.EventData, chat);
}

/**
 * 一个 run 一个 ChatItem。canonical source 优先，旧数据才读取 replayFrames。
 */
export function buildSessionTimelineChat(input: {
  sessionId: string;
  run: ConversationRunSummary;
  source?: SessionRunTimelineSource;
  fallbackQuery?: string;
  agentType?: CHAT.ChatItem["agentType"];
  settleResultMetadata?: boolean;
  isolatedSession?: boolean;
  isClusterMode?: boolean;
  /**
   * 已在控制流中的 shell（用户提问、附件、HITL tip、发送/停止状态）。
   *
   * <p>可见轨迹仍只由 source 重建；baseChat 只提供控制流事实，不提供
   * tasks / conclusion / timeline。</p>
   */
  baseChat?: CHAT.ChatItem;
  /** baseChat 已经拿到的终答；canonical 还没有终答时用它兜底。 */
  fallbackConclusion?: CHAT.Task;
}): CHAT.ChatItem {
  const {
    sessionId,
    run,
    source,
    fallbackQuery,
    agentType,
    settleResultMetadata = false,
    isolatedSession,
    isClusterMode = false,
    baseChat,
    fallbackConclusion,
  } = input;
  const isolated = isolatedSession ?? isSubAgentSessionId(sessionId);
  const chat: CHAT.ChatItem = baseChat
    ? {
        ...baseChat,
        tasks: [],
        thought: "",
        response: "",
        conclusion: undefined,
        timeline: [],
        multiAgent: {
          ...(baseChat.multiAgent || {}),
          tasks: [],
          plan: undefined,
          plan_thought: undefined,
        },
      }
    : createSessionRunShell(
        sessionId,
        run,
        fallbackQuery,
        Boolean(source?.loaded),
        agentType
      );
  let explicitConclusion: CHAT.Task | undefined;
  let legacyConclusion: CHAT.Task | undefined;
  if (source) {
    const sourceStatus = source.status || run.status;
    explicitConclusion = applyTimelineSourcesToChat(chat, {
      items: source.items,
      replayFrames: source.replayFrames,
      allowLegacyResult: isRunFinalStatus(normalizeRunStatus(sourceStatus)),
      settleResultMetadata,
      isolatedSession: isolated,
    });
    applySourceFallbackConclusion(chat, run, sourceStatus, source);
  } else {
    legacyConclusion = applyLegacySummaryConclusion(chat, run);
  }
  applyRunMetadata(chat, source?.status || run.status, run);
  const derived = buildConversationTaskData(chat, isClusterMode).currentChat;
  if (source) {
    // “有 run-final 行”不等于“有终答内容”：空 result 行仍要允许
    // ledger 摘要 / 派生结论兜底。
    const hasCanonicalFinal = explicitConclusion !== undefined
      || hasConclusionContent(chat.conclusion);
    const derivedConclusion = derived.conclusion;
    derived.conclusion = explicitConclusion
      || (hasConclusionContent(chat.conclusion) ? chat.conclusion : undefined)
      || (hasCanonicalFinal
        ? undefined
        : derivedConclusion?.messageType === "task_summary"
          ? undefined
          : derivedConclusion)
      || fallbackConclusion;
  } else {
    derived.conclusion = legacyConclusion || fallbackConclusion;
  }
  return derived;
}

/**
 * 用 canonical run source 重投影一条已在控制流中的 ChatItem。
 *
 * 主 Agent 仍通过 useConversationStream 处理发送、停止、HITL 和后台唤醒；
 * 可见的 process/conclusion/File 卡只从 canonical source 生成，避免两套规则。
 */
export function projectChatWithTimelineSource(
  chat: CHAT.ChatItem,
  source: SessionRunTimelineSource,
  isClusterMode = false
): CHAT.ChatItem {
  const sourceStatus = source.status || chat.metrics?.status || "";
  return buildSessionTimelineChat({
    sessionId: chat.sessionId,
    run: {
      requestId: chat.requestId || "",
      status: sourceStatus,
      runKind: chat.runKind === "background_wake" ? "background_wake" : undefined,
      queryPreview: chat.query,
      hasReplay: true,
      startedAt: chat.startedAt,
      finishedAt: chat.finishedAt,
    },
    source,
    baseChat: chat,
    fallbackConclusion: hasConclusionContent(chat.conclusion)
      ? chat.conclusion
      : undefined,
    isClusterMode,
  });
}

/**
 * 会话历史与 canonical run sources 的唯一 ChatItem 投影入口。
 */
export function buildSessionTimelineRounds(
  input: BuildSessionTimelineRoundsInput
): CHAT.ChatItem[] {
  const {
    sessionId,
    history,
    sources,
    pendingRun,
    fallbackQuery,
    includeFallbackRun = true,
    isClusterMode = false,
  } = input;
  const runs: ConversationRunSummary[] = Array.isArray(history?.runs)
    ? history.runs.map((run) => ({ ...run }))
    : [];
  const knownRequestIds = new Set(runs.map((run) => run.requestId));
  for (const [requestId, source] of Object.entries(sources || {})) {
    if (!requestId || knownRequestIds.has(requestId)) {
      continue;
    }
    // history 索引可能晚于 live timeline。子会话并发启动时如果只认 history.runs，
    // 已经收到 childRequestId 的实时 run 会被误判为“没有轨迹”。
    runs.push({
      requestId,
      status: source.status || "RUNNING",
      queryPreview:
        pendingRun?.requestId === requestId
          ? pendingRun.query
          : undefined,
      hasReplay: false,
      startedAt: undefined,
      finishedAt: undefined,
    });
    knownRequestIds.add(requestId);
  }
  if (pendingRun && !runs.some((run) => run.requestId === pendingRun.requestId)) {
    runs.push({
      requestId: pendingRun.requestId,
      status: "RUNNING",
      queryPreview: pendingRun.query,
      runKind: pendingRun.backgroundWake ? "background_wake" : undefined,
      hasReplay: false,
      startedAt: new Date().toISOString(),
    });
  }
  if (runs.length === 0) {
    if (!includeFallbackRun) {
      return [];
    }
    const fallbackRun: ConversationRunSummary = {
      requestId: "",
      status: "RUNNING",
      queryPreview: fallbackQuery,
      hasReplay: false,
    };
    return [buildSessionTimelineChat({
      sessionId,
      run: fallbackRun,
      fallbackQuery,
      isClusterMode,
    })];
  }
  return runs.map((run, index) => buildSessionTimelineChat({
    sessionId,
    run,
    source: sources?.[run.requestId],
    fallbackQuery: index === 0 ? fallbackQuery : undefined,
    isClusterMode,
  }));
}

export default buildSessionTimelineRounds;
