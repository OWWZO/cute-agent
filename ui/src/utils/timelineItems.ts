import type { AgentTimelineItem, TimelineEventType } from "@/types/timeline";

const ITEM_EVENT_TYPES = new Set<TimelineEventType>([
  "item.delta",
  "item.upserted",
  "item.completed",
]);

const RUN_EVENT_TYPES = new Set<TimelineEventType>([
  "run.completed",
  "run.failed",
  "run.stopped",
]);

const CONTROL_PACKAGE_TYPES: Partial<Record<TimelineEventType, string>> = {
  "stream.heartbeat": "heartbeat",
  "stream.follow_pending": "follow_pending",
  "stream.follow_idle": "follow_idle",
  "stream.closed": "stream_settle",
  "run.wake": "run_wake",
  "run.wake_failed": "run_wake_failed",
};

const CONTROL_EVENT_TYPES = new Set<TimelineEventType>(
  Object.keys(CONTROL_PACKAGE_TYPES) as TimelineEventType[],
);

function isRecord(value: unknown): value is Record<string, unknown> {
  return Boolean(value) && typeof value === "object" && !Array.isArray(value);
}

export function isRunTerminal(eventType: TimelineEventType | undefined): boolean {
  return Boolean(eventType && RUN_EVENT_TYPES.has(eventType));
}

export function isTimelineEnvelope(value: unknown): value is AgentTimelineItem {
  if (!isRecord(value)) {
    return false;
  }
  const eventType = value.eventType;
  return typeof eventType === "string" && (
    ITEM_EVENT_TYPES.has(eventType as TimelineEventType)
    || RUN_EVENT_TYPES.has(eventType as TimelineEventType)
    || CONTROL_EVENT_TYPES.has(eventType as TimelineEventType)
  );
}

/**
 * 把语义时间线事件还原成现有渲染器消费的 canonical eventData。
 * 这里只做协议适配，不再维护 task/agent_stream/moreRounds 等业务状态机。
 */
export function timelineEnvelopeToLegacy(raw: Record<string, unknown>): Record<string, unknown> {
  if (!isTimelineEnvelope(raw)) {
    return raw;
  }
  const eventType = raw.eventType as TimelineEventType;
  const payload = isRecord(raw.payload) ? raw.payload : {};
  const eventData = isRecord(payload.eventData) ? payload.eventData : undefined;
  const controlPackageType = CONTROL_PACKAGE_TYPES[eventType];
  const runTerminal = isRunTerminal(eventType);
  const packageType = resolveLegacyPackageType(
    controlPackageType,
    runTerminal,
    eventData,
    raw.packageType,
  );
  const finished = resolveLegacyFinished(eventType, raw.finished);
  const status = resolveLegacyStatus(eventType, raw.status);

  return {
    ...raw,
    packageType,
    status,
    finished,
    errorMsg: runTerminal ? raw.errorMsg ?? "" : raw.errorMsg,
    resultMap: eventData
      ? {
        eventData,
      }
      : raw.resultMap,
  };
}

function resolveLegacyPackageType(
  controlPackageType: string | undefined,
  runTerminal: boolean,
  eventData: Record<string, unknown> | undefined,
  rawPackageType: unknown,
): string {
  if (controlPackageType) {
    return controlPackageType;
  }
  if (runTerminal) {
    return "result";
  }
  return eventData ? "task" : String(rawPackageType || "task");
}

function resolveLegacyFinished(eventType: TimelineEventType, rawFinished: unknown): boolean {
  if (typeof rawFinished === "boolean") {
    return rawFinished;
  }
  return isRunTerminal(eventType);
}

function resolveLegacyStatus(eventType: TimelineEventType, rawStatus: unknown): string {
  if (eventType === "run.completed") {
    return "success";
  }
  if (eventType === "run.failed") {
    return "failed";
  }
  if (eventType === "run.stopped") {
    return "stopped";
  }
  return String(rawStatus || "running");
}

