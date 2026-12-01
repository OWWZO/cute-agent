import type {
  AgentTimelineItem,
  AgentEventSemanticRole,
  AgentEventVisibility,
  AgentUIEventEnvelope,
  TimelineItemStatus,
} from "@/types/timeline";
import type { ConversationReplayFrame } from "@/services/agentConversation";

type UnknownRecord = Record<string, unknown>;

function isRecord(value: unknown): value is UnknownRecord {
  return Boolean(value) && typeof value === "object" && !Array.isArray(value);
}

function text(value: unknown): string {
  return typeof value === "string" || typeof value === "number"
    ? String(value).trim()
    : "";
}

function firstText(...values: unknown[]): string | undefined {
  for (const value of values) {
    const normalized = text(value);
    if (normalized) {
      return normalized;
    }
  }
  return undefined;
}

function normalizeStatus(value: unknown): TimelineItemStatus | undefined {
  const normalized = text(value).toUpperCase();
  if (
    normalized === "RUNNING"
    || normalized === "WAITING_INPUT"
    || normalized === "COMPLETED"
    || normalized === "FAILED"
    || normalized === "CANCELLED"
  ) {
    return normalized;
  }
  if (normalized === "SUCCESS") return "COMPLETED";
  if (normalized === "STOPPED") return "CANCELLED";
  return undefined;
}

function normalizeSemanticRole(
  value: unknown
): AgentEventSemanticRole | undefined {
  const normalized = text(value).toUpperCase();
  if (
    normalized === "ASSISTANT_FINAL"
    || normalized === "ASSISTANT_INTERMEDIATE"
    || normalized === "TOOL_INTERNAL_LLM"
    || normalized === "TOOL_RESULT"
    || normalized === "SUBAGENT_SUMMARY"
    || normalized === "SYSTEM_NOTICE"
  ) {
    return normalized;
  }
  return undefined;
}

function normalizeVisibility(value: unknown): AgentEventVisibility | undefined {
  const normalized = text(value).toUpperCase();
  if (
    normalized === "USER_VISIBLE"
    || normalized === "INTERNAL"
    || normalized === "MODEL_ONLY"
  ) {
    return normalized;
  }
  return undefined;
}

function normalizeBoolean(value: unknown): boolean | undefined {
  return typeof value === "boolean" ? value : undefined;
}

/** canonical envelope 里存在的身份字段。生成时绝不拿父会话 ID 兜底。 */
const AGENT_IDENTITY_KEYS = ["childSessionId", "childRequestId"] as const;

function writeIdentity(
  target: UnknownRecord,
  envelope: AgentUIEventEnvelope,
  overwrite: boolean,
): boolean {
  let changed = false;
  for (const key of AGENT_IDENTITY_KEYS) {
    const value = envelope[key];
    if (!value || (!overwrite && key in target)) {
      continue;
    }
    target[key] = value;
    changed = true;
  }
  return changed;
}

/**
 * 把规范化身份写回 eventData，让实时事件和回放帧最终生成的卡片一致。
 *
 * `combineData` 会 spread `eventData.resultMap`，而 `resolveSubAgentDisplay`
 * 同时读取 task 顶层和 `task.resultMap.resultMap`。因此身份必须同时落到
 * eventData 顶层、resultMap 顶层和嵌套 resultMap；只写前两层会被嵌套对象覆盖。
 */
export function applyAgentIdentityToEventData(
  eventData: MESSAGE.EventData,
  envelope: AgentUIEventEnvelope,
): MESSAGE.EventData {
  if (!envelope.childSessionId && !envelope.childRequestId) {
    return eventData;
  }

  let next = eventData as unknown as UnknownRecord;
  const write = (target: UnknownRecord, overwrite: boolean) => {
    if (!writeIdentity(target, envelope, overwrite)) {
      return;
    }
    next = { ...next };
  };

  write(next, true);

  const resultMap = isRecord(next.resultMap)
    ? { ...next.resultMap }
    : {};
  write(resultMap, true);
  next = { ...next, resultMap };

  const nested = isRecord(resultMap.resultMap)
    ? { ...resultMap.resultMap }
    : {};
  write(nested, false);
  next = {
    ...next,
    resultMap: { ...resultMap, resultMap: nested },
  };

  return next as unknown as MESSAGE.EventData;
}

/**
 * 把 live event / replay frame / canonical item 统一成一个 UI 事件信封。
 *
 * 缺失的身份字段保持 undefined，绝不拿父会话 ID 兜底。
 */
export function normalizeAgentUiEvent(input: {
  eventData?: MESSAGE.EventData;
  frame?: ConversationReplayFrame;
  item?: AgentTimelineItem;
}): AgentUIEventEnvelope {
  const item = input.item;
  const frame = input.frame;
  const eventData = input.eventData
    ?? (isRecord(frame?.resultMap) ? frame?.resultMap?.eventData : undefined)
    ?? (isRecord(item?.payload) ? item?.payload?.eventData : undefined);
  const source = (eventData ?? {}) as UnknownRecord;
  const resultMap = isRecord(source.resultMap) ? source.resultMap : source;
  const nested = isRecord(resultMap.resultMap) ? resultMap.resultMap : {};

  return {
    eventId: firstText(item?.eventId, source.eventId),
    runId: firstText(
      item?.runId,
      source.runId,
      resultMap.requestId,
      source.requestId,
    ),
    sessionId: firstText(
      item?.sessionId,
      source.sessionId,
      resultMap.sessionId,
    ),
    itemId: firstText(item?.itemId, frame?.itemId, source.itemId),
    parentItemId: firstText(item?.parentItemId, frame?.parentItemId, source.parentItemId),
    agentId: firstText(item?.agentId, frame?.agentId, source.agentId),
    kind: item?.kind,
    status: firstText(
      resultMap.status,
      nested.status,
      source.status,
      item?.status,
      frame?.status,
    ),
    itemStatus: normalizeStatus(firstText(item?.itemStatus, frame?.itemStatus)),
    messageType: firstText(
      resultMap.messageType,
      nested.messageType,
      source.messageType,
    ),
    messageId: firstText(resultMap.messageId, nested.messageId, source.messageId),
    requestId: firstText(resultMap.requestId, nested.requestId, source.requestId),
    toolCallId: firstText(
      resultMap.toolCallId,
      nested.toolCallId,
      source.toolCallId,
    ),
    parentToolUseId: firstText(
      resultMap.parentToolUseId,
      resultMap.parentToolCallId,
      nested.parentToolUseId,
      nested.parentToolCallId,
      source.parentToolUseId,
      source.parentToolCallId,
    ),
    subAgentId: firstText(resultMap.subAgentId, nested.subAgentId, source.subAgentId),
    subAgentType: firstText(
      resultMap.subAgentType,
      nested.subAgentType,
      source.subAgentType,
    ),
    childSessionId: firstText(
      resultMap.childSessionId,
      nested.childSessionId,
      source.childSessionId,
    ),
    childRequestId: firstText(
      resultMap.childRequestId,
      nested.childRequestId,
      source.childRequestId,
    ),
    semanticRole: normalizeSemanticRole(firstText(
      resultMap.semanticRole,
      nested.semanticRole,
      source.semanticRole,
    )),
    visibility: normalizeVisibility(firstText(
      resultMap.visibility,
      nested.visibility,
      source.visibility,
    )),
    producerToolCallId: firstText(
      resultMap.producerToolCallId,
      nested.producerToolCallId,
      source.producerToolCallId,
    ),
    conclusionEligible: normalizeBoolean(
      resultMap.conclusionEligible
      ?? nested.conclusionEligible
      ?? source.conclusionEligible,
    ),
    delta: firstText(
      resultMap.delta,
      nested.delta,
      source.delta,
      item?.delta,
    ),
    responseAll: firstText(
      resultMap.responseAll,
      nested.responseAll,
      source.responseAll,
      item?.responseAll,
    ),
    eventData: eventData as MESSAGE.EventData | undefined,
    item,
    frame,
  };
}
