import {
  resolveTaskFields,
  resolveTaskToolResult,
  resolveTaskToolResultText,
} from "./toolCalls";
import { formatDurationCompact } from "@/lib/formatDuration";

/**
 * 同步 SubAgent（Agent 工具）展示解析。
 * 对齐后端 AgentDispatchTool 的输入/输出约定。
 */

export const AGENT_DISPATCH_TOOL_NAME = "Agent";
export const SEND_MESSAGE_TOOL_NAME = "SendMessage";

export type SubAgentDisplay = {
  isAgent: boolean;
  description: string;
  subagentType: string;
  prompt: string;
  status: "running" | "completed" | "failed" | "cancelled" | "unknown";
  agentId: string;
  /**
   * 真实子会话 ID（`sub_{agentId}`）。
   * 非空表示该子 Agent 已落库为独立隐藏会话，右侧详情面板可据此订阅真实子会话流。
   */
  childSessionId: string;
  /** 子 Agent 本轮 run 的 requestId（父流 subagent_start 帧下发） */
  childRequestId: string;
  content: string;
  totalToolUseCount?: number;
  totalDurationMs?: number;
  totalTokens?: number;
  errorMsg: string;
  runInBackground: boolean;
  backgroundTaskId?: string;
  /** 子 Agent 直播文本（SSE subagent_progress kind=text） */
  liveText: string;
  /** Calling… / heartbeat 进度行 */
  progressLines: string[];
  elapsedMs?: number;
  /** 父流 subagent_end 帧带来的终态摘要（摘要行动态文案，不是完整结论） */
  summary: string;
};

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function asText(value: unknown): string {
  if (typeof value !== "string") {
    return "";
  }
  return value.trim();
}

function normalizeStatus(value: unknown): string {
  return asText(value).toLowerCase();
}

const RUNNING_SUB_AGENT_STATUSES = new Set([
  "running",
  "in_progress",
  "working",
  "streaming",
  "preparing",
  "async_launched",
]);
const COMPLETED_SUB_AGENT_STATUSES = new Set([
  "completed",
  "complete",
  "success",
  "succeeded",
  "done",
  "answered",
]);
const FAILED_SUB_AGENT_STATUSES = new Set([
  "failed",
  "failure",
  "error",
  "rejected",
]);
const CANCELLED_SUB_AGENT_STATUSES = new Set([
  "cancelled",
  "canceled",
  "stopped",
  "terminated",
  "suspended",
]);

/**
 * 子 Agent 的生命周期相位一旦进入终态，就必须单向锁定。
 *
 * 父流里的 `subagent_end` 是子 Agent 真正结束的事实；之后仍可能收到迟到的
 * tool_result / progress（例如重连补帧）写着 running。展示层不能再用这些
 * 迟到字段把卡片改回运行态，否则已经完成的卡片会重新扫光。
 */
export function isTerminalSubAgentPhase(value: unknown): boolean {
  const phase = normalizeStatus(value);
  return (
    COMPLETED_SUB_AGENT_STATUSES.has(phase) ||
    FAILED_SUB_AGENT_STATUSES.has(phase) ||
    CANCELLED_SUB_AGENT_STATUSES.has(phase)
  );
}

function resolveTerminalSubAgentPhaseStatus(
  value: unknown
): SubAgentDisplay["status"] | "" {
  const phase = normalizeStatus(value);
  if (CANCELLED_SUB_AGENT_STATUSES.has(phase)) {
    return "cancelled";
  }
  if (FAILED_SUB_AGENT_STATUSES.has(phase)) {
    return "failed";
  }
  if (COMPLETED_SUB_AGENT_STATUSES.has(phase)) {
    return "completed";
  }
  return "";
}

function pickInput(task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>) {
  const resultMap = resolveTaskFields(task) as Record<string, unknown>;
  const fromResultMap =
    resultMap?.input ??
    resultMap?.toolParam;
  if (isRecord(fromResultMap)) {
    return fromResultMap;
  }
  const toolParam = resolveTaskToolResult(task)?.toolParam;
  if (isRecord(toolParam)) {
    return toolParam;
  }
  // tool_call 经 buildTaskFromEventData spread 后，input 可能在 task 顶层
  const top = task as Record<string, unknown> | undefined;
  if (isRecord(top?.input)) {
    return top.input as Record<string, unknown>;
  }
  if (isRecord(top?.toolParam)) {
    return top.toolParam as Record<string, unknown>;
  }
  return {};
}

function resolveToolName(task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>) {
  const top = task as Record<string, unknown> | undefined;
  const resultMap = resolveTaskFields(task) as Record<string, unknown>;
  const toolResult = resolveTaskToolResult(task);
  return asText(
    toolResult?.toolName ||
      resultMap?.toolName ||
      // tool_call spread 后 toolName 常在顶层
      top?.toolName
  );
}

function hasDispatchIdentity(task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>) {
  if (!task) {
    return false;
  }
  const top = task as Record<string, unknown>;
  const resultMap = resolveTaskFields(task) as Record<string, unknown>;
  return Boolean(
    asText(resultMap.childSessionId) ||
    asText(top.childSessionId) ||
    asText(resultMap.toolCallId) ||
    asText(top.toolCallId)
  );
}

/**
 * 真实派发至少要有“派发调用形状”：Agent/Task 的 prompt、subagent_type 或 description。
 * 子 Agent 自己的 progress 心跳只有 agentType/description 摘要，没有这些入参；
 * 不能因为标题像 Agent 就把它当成可下钻的派发卡。
 */
function hasDispatchInput(task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>) {
  if (!task) {
    return false;
  }
  const input = pickInput(task) as Record<string, unknown>;
  return Boolean(
    asText(input.prompt) ||
    asText(input.subagent_type) ||
    asText(input.subagentType) ||
    asText(input.description)
  );
}

/**
 * 旧 Agent 观察结果即使没有 toolCallId，也带有 agentType/agentId 元数据。
 * 这是真实派发的历史形状；progress 心跳没有观察结果，不会命中。
 */
function hasObservedAgentResult(task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>) {
  if (!task) {
    return false;
  }
  const observation = asText(resolveTaskToolResultText(task));
  if (!observation) {
    return false;
  }
  if (/agentType\s*[:=]/i.test(observation)) {
    return true;
  }
  try {
    const parsed = JSON.parse(observation) as Record<string, unknown>;
    return Boolean(asText(parsed.agentType) || asText(parsed.agentId));
  } catch {
    return false;
  }
}

function hasAgentToolObservation(
  task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>
) {
  const result = resolveTaskToolResult(task);
  return Boolean(
    result?.toolName === AGENT_DISPATCH_TOOL_NAME &&
    (result.toolResult || result.toolParam)
  );
}

export function isAgentDispatchTask(task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>) {
  if (!task) {
    return false;
  }
  const toolName = resolveToolName(task);
  const messageType = String(
    (task as Record<string, unknown>).messageType || ""
  );
  if (
    toolName !== AGENT_DISPATCH_TOOL_NAME &&
    toolName !== "task" &&
    messageType !== "task"
  ) {
    return false;
  }
  return hasDispatchIdentity(task)
    || hasDispatchInput(task)
    || hasObservedAgentResult(task)
    || hasAgentToolObservation(task);
}

/** Agent 卡，或 SendMessage 后台续跑卡：可挂子工具 / 进度 */
export function isSubAgentParentTask(
  task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>
) {
  return isAgentDispatchTask(task) || isSendMessageResumeTask(task);
}

function hasBackgroundFlag(task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>) {
  if (!task) {
    return false;
  }
  const input = pickInput(task) as Record<string, unknown>;
  if (input.run_in_background === true || input.runInBackground === true) {
    return true;
  }
  const resultMap = resolveTaskFields(task) as Record<string, unknown>;
  if (
    resultMap.run_in_background === true ||
    resultMap.runInBackground === true ||
    resultMap.isAsync === true ||
    resultMap.status === "async_launched" ||
    asText(resultMap.backgroundTaskId).length > 0
  ) {
    return true;
  }
  const top = task as Record<string, unknown> | undefined;
  if (
    top?.isAsync === true ||
    top?.status === "async_launched" ||
    asText(top?.backgroundTaskId).length > 0
  ) {
    return true;
  }
  const observation = asText(resolveTaskToolResultText(task));
  if (/run_in_background\s*[:=]\s*true/i.test(observation)) {
    return true;
  }
  const parsed = parseAgentObservation(observation);
  if (
    parsed.status === "async_launched" ||
    parsed.isAsync === true ||
    Boolean(parsed.backgroundTaskId)
  ) {
    return true;
  }
  return false;
}

function hasResumeFlag(task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>) {
  if (!task) {
    return false;
  }
  const resultMap = resolveTaskFields(task) as Record<string, unknown>;
  if (resultMap.resumed === true) {
    return true;
  }
  const observation = asText(resolveTaskToolResultText(task));
  if (/["']?resumed["']?\s*[:=]\s*true/i.test(observation)) {
    return true;
  }
  try {
    const parsed = JSON.parse(observation) as Record<string, unknown>;
    if (isRecord(parsed) && parsed.resumed === true) {
      return true;
    }
  } catch {
    // ignore
  }
  return false;
}

function hasNestedSubAgentId(task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>) {
  if (!task) {
    return false;
  }
  const resultMap = resolveTaskFields(task) as Record<string, unknown>;
  return Boolean(asText(resultMap.subAgentId));
}

function hasResumedBackgroundDelivery(task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>) {
  if (!task) {
    return false;
  }
  const resultMap = resolveTaskFields(task) as Record<string, unknown>;
  const top = task as Record<string, unknown>;
  if (
    resultMap.delivery === "resumed_background" ||
    top.delivery === "resumed_background"
  ) {
    return true;
  }
  const observation = asText(resolveTaskToolResultText(task));
  if (!observation) {
    return false;
  }
  try {
    const parsed = JSON.parse(observation) as Record<string, unknown>;
    return isRecord(parsed) && parsed.delivery === "resumed_background";
  } catch {
    return false;
  }
}

export function isSendMessageTool(task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>) {
  return resolveToolName(task) === SEND_MESSAGE_TOOL_NAME;
}

/** SendMessage 后台续跑：新 task_id，挂 Dock */
export function isSendMessageResumeTask(
  task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>
) {
  if (!isSendMessageTool(task)) {
    return false;
  }
  return (
    hasResumedBackgroundDelivery(task) ||
    hasResumeFlag(task) ||
    hasBackgroundFlag(task) ||
    hasNestedSubAgentId(task)
  );
}

/** 是否后台子 Agent（Dock Tasks；前台仍走内联 Agent 卡） */
export function isRunInBackgroundAgent(
  task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>
) {
  if (!task) {
    return false;
  }
  if (isAgentDispatchTask(task)) {
    return hasBackgroundFlag(task);
  }
  return isSendMessageResumeTask(task);
}

/** 子 Agent 工具事件上的父 Agent tool_use id */
export function resolveParentToolUseId(
  task?: Partial<CHAT.Task> | Partial<MESSAGE.Task> | Record<string, unknown>
) {
  if (!task) {
    return "";
  }
  const record = task as Record<string, unknown>;
  const toolResult = (record.toolResult || {}) as Record<string, unknown>;
  return asText(
    record.parentToolUseId ||
      toolResult.parentToolUseId
  );
}

/**
 * 解析 AgentDispatchTool 返回的 observation 文本：
 * status=completed
 * agentType=Explore
 * ...
 *
 * 报告正文
 */
type ParsedAgentObservation = {
  status: string;
  agentType: string;
  agentId: string;
  childSessionId: string;
  childRequestId: string;
  backgroundTaskId: string;
  isAsync: boolean;
  totalToolUseCount?: number;
  totalDurationMs?: number;
  totalTokens?: number;
  description: string;
  prompt: string;
  content: string;
  errorMsg: string;
  structured: boolean;
};

function asFiniteNumber(value: unknown): number | undefined {
  if (typeof value === "number") {
    return Number.isFinite(value) ? value : undefined;
  }
  if (typeof value === "string" && value.trim()) {
    const parsed = Number(value.trim());
    return Number.isFinite(parsed) ? parsed : undefined;
  }
  return undefined;
}

function parseAgentContent(value: unknown): string {
  if (typeof value === "string") {
    return asText(value);
  }
  if (!Array.isArray(value)) {
    return "";
  }
  const texts: string[] = [];
  for (const block of value) {
    if (typeof block === "string") {
      texts.push(block);
      continue;
    }
    if (isRecord(block) && block.type === "text" && typeof block.text === "string") {
      texts.push(block.text);
    }
  }
  return asText(texts.join("\n"));
}

function emptyParsedAgentObservation(): ParsedAgentObservation {
  return {
    status: "",
    agentType: "",
    agentId: "",
    childSessionId: "",
    childRequestId: "",
    backgroundTaskId: "",
    isAsync: false,
    totalToolUseCount: undefined,
    totalDurationMs: undefined,
    totalTokens: undefined,
    description: "",
    prompt: "",
    content: "",
    errorMsg: "",
    structured: false,
  };
}

function parseStructuredAgentObservation(raw: string): ParsedAgentObservation | null {
  if (!raw.startsWith("{")) {
    return null;
  }
  try {
    const parsed = JSON.parse(raw) as Record<string, unknown>;
    if (
      !isRecord(parsed) ||
      !(
        "status" in parsed ||
        "agentId" in parsed ||
        "agentType" in parsed ||
        "content" in parsed ||
        "isAsync" in parsed ||
        "backgroundTaskId" in parsed
      )
    ) {
      return null;
    }
    const status = asText(parsed.status);
    const agentId = asText(parsed.agentId);
    const isAsync = parsed.isAsync === true || status === "async_launched";
    const backgroundTaskId = asText(parsed.backgroundTaskId) || (isAsync ? agentId : "");
    return {
      status,
      agentType: asText(parsed.agentType),
      agentId,
      childSessionId: asText(parsed.childSessionId),
      childRequestId: asText(parsed.childRequestId),
      backgroundTaskId,
      isAsync,
      totalToolUseCount: asFiniteNumber(parsed.totalToolUseCount),
      totalDurationMs: asFiniteNumber(parsed.totalDurationMs),
      totalTokens: asFiniteNumber(parsed.totalTokens),
      description: asText(parsed.description),
      prompt: asText(parsed.prompt),
      content: parseAgentContent(parsed.content),
      errorMsg: asText(parsed.errorMsg) || asText(parsed.error),
      structured: true,
    };
  } catch {
    return null;
  }
}

function parseZCodeTextObservation(raw: string): ParsedAgentObservation | null {
  const usageMatch = raw.match(/<usage>([\s\S]*?)<\/usage>/i);
  const usage = usageMatch?.[1] ?? "";
  const tokenMatch = usage.match(/subagent_tokens:\s*(\d+)/i);
  const toolMatch = usage.match(/tool_uses:\s*(\d+)/i);
  const durationMatch = usage.match(/duration_ms:\s*(\d+)/i);
  const totalTokens = tokenMatch ? Number(tokenMatch[1]) : undefined;
  const totalToolUseCount = toolMatch ? Number(toolMatch[1]) : undefined;
  const totalDurationMs = durationMatch ? Number(durationMatch[1]) : undefined;

  const asyncLaunched = /(?:^|\n)Async agent launched successfully\./i.test(raw);
  let agentId = "";
  let agentIdLine = -1;
  const lines = raw.split(/\r?\n/);
  for (let index = 0; index < lines.length; index += 1) {
    const match = lines[index].match(/^agentId:\s*([^\s(]+)/);
    if (match) {
      agentId = match[1];
      agentIdLine = index;
    }
  }
  if (asyncLaunched) {
    return {
      ...emptyParsedAgentObservation(),
      status: "async_launched",
      agentId,
      backgroundTaskId: agentId,
      isAsync: true,
    };
  }
  if (agentIdLine >= 0 || usageMatch) {
    const childText = agentIdLine > 0 ? lines.slice(0, agentIdLine).join("\n").trim() : "";
    const content =
      childText === "(Subagent completed but returned no output.)" ? "" : childText;
    return {
      ...emptyParsedAgentObservation(),
      status: agentIdLine >= 0 ? "completed" : "",
      agentId,
      totalToolUseCount,
      totalDurationMs,
      totalTokens,
      content,
    };
  }
  return null;
}

export function parseAgentObservation(text?: string): ParsedAgentObservation {
  const raw = asText(text);
  if (!raw) {
    return emptyParsedAgentObservation();
  }

  const structured = parseStructuredAgentObservation(raw);
  if (structured) {
    return structured;
  }

  // 兼容旧「元数据头 + 空行 + 正文」格式
  const parts = raw.split(/\n\n/);
  const header = parts[0] || "";
  const body = parts.slice(1).join("\n\n").trim();
  const meta: Record<string, string> = {};
  for (const line of header.split("\n")) {
    const idx = line.indexOf("=");
    if (idx <= 0) {
      continue;
    }
    const key = line.slice(0, idx).trim();
    const value = line.slice(idx + 1).trim();
    if (key) {
      meta[key] = value;
    }
  }
  if (meta.status || meta.agentType || meta.agentId) {
    const status = meta.status || "";
    const agentId = meta.agentId || "";
    const isAsync = status === "async_launched";
    return {
      ...emptyParsedAgentObservation(),
      status,
      agentType: meta.agentType || "",
      agentId,
      childSessionId: meta.childSessionId || "",
      childRequestId: meta.childRequestId || "",
      backgroundTaskId:
        meta.backgroundTaskId || (isAsync ? agentId : ""),
      isAsync,
      totalToolUseCount: asFiniteNumber(meta.totalToolUseCount),
      totalDurationMs: asFiniteNumber(meta.totalDurationMs),
      totalTokens: asFiniteNumber(meta.totalTokens),
      content: body || (status ? "" : raw),
      errorMsg: meta.errorMsg || "",
    };
  }

  const zcode = parseZCodeTextObservation(raw);
  if (zcode) {
    return zcode;
  }

  return {
    ...emptyParsedAgentObservation(),
    content: raw,
  };
}

export function resolveSubAgentDisplay(
  task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>
): SubAgentDisplay {
  const input = pickInput(task) as Record<string, unknown>;
  const observationText = asText(
    resolveTaskToolResultText(task)
  );
  const parsed = parseAgentObservation(observationText);
  const taskRecord = task as Record<string, unknown> | undefined;
  const resultMap = resolveTaskFields(task) as Record<string, unknown>;
  const description =
    asText(input.description) ||
    parsed.description ||
    asText(resultMap.description) ||
    asText(taskRecord?.description);
  const subagentType =
    parsed.agentType ||
    asText(input.subagent_type) ||
    asText(taskRecord?.subAgentType) ||
    "general-purpose";
  const prompt =
    asText(input.prompt) ||
    parsed.prompt ||
    asText(resultMap.prompt);

  let status: SubAgentDisplay["status"] = "unknown";
  const resultStatus = normalizeStatus(
    resultMap.status
  );
  const topLevelStatus = normalizeStatus(taskRecord?.status);
  const phase = normalizeStatus(
    resultMap.subAgentPhase ||
      taskRecord?.subAgentPhase ||
      taskRecord?.phase
  );
  const observedStatus = normalizeStatus(parsed.status);
  const terminalPhaseStatus = resolveTerminalSubAgentPhaseStatus(phase);
  const terminalTopLevelStatus = CANCELLED_SUB_AGENT_STATUSES.has(topLevelStatus)
    ? "cancelled"
    : FAILED_SUB_AGENT_STATUSES.has(topLevelStatus)
      ? "failed"
      : "";
  const terminalResultStatus = CANCELLED_SUB_AGENT_STATUSES.has(resultStatus)
    ? "cancelled"
    : FAILED_SUB_AGENT_STATUSES.has(resultStatus)
      ? "failed"
      : "";
  const structuredStatuses = [
    phase,
    resultStatus,
    CANCELLED_SUB_AGENT_STATUSES.has(topLevelStatus) ||
    FAILED_SUB_AGENT_STATUSES.has(topLevelStatus)
      ? topLevelStatus
      : "",
  ].filter(Boolean);

  // Agent 自己的 observation 语义优先于工具传输状态：
  // 后台派发的 tool_result 可能是 status=success（工具调用成功），
  // 但 observation 仍明确写着 status=running（子 Agent 还在跑）。
  // 但 subagent_end 已落成的终态相位是单向锁，迟到的 running 不能覆盖它。
  if (terminalPhaseStatus) {
    status = terminalPhaseStatus;
  } else if (terminalTopLevelStatus) {
    status = terminalTopLevelStatus;
  } else if (terminalResultStatus) {
    status = terminalResultStatus;
  } else if (CANCELLED_SUB_AGENT_STATUSES.has(observedStatus)) {
    status = "cancelled";
  } else if (FAILED_SUB_AGENT_STATUSES.has(observedStatus)) {
    status = "failed";
  } else if (COMPLETED_SUB_AGENT_STATUSES.has(observedStatus)) {
    status = "completed";
  } else if (RUNNING_SUB_AGENT_STATUSES.has(observedStatus)) {
    status = "running";
  } else if (parsed.isAsync) {
    status = "running";
  } else if (
    structuredStatuses.some((value) => CANCELLED_SUB_AGENT_STATUSES.has(value))
  ) {
    status = "cancelled";
  } else if (
    structuredStatuses.some((value) => FAILED_SUB_AGENT_STATUSES.has(value))
  ) {
    status = "failed";
  } else if (
    structuredStatuses.some((value) => COMPLETED_SUB_AGENT_STATUSES.has(value))
  ) {
    status = "completed";
  } else if (
    structuredStatuses.some((value) => RUNNING_SUB_AGENT_STATUSES.has(value))
  ) {
    status = "running";
  } else if (
    task?.messageType === "tool_call" &&
    !resultMap.isFinal &&
    resultStatus !== "success"
  ) {
    status = "running";
  } else if (resultStatus === "success" || resultMap.isFinal) {
    // 终态事实已经成立：空输出也是完成，不能降级成 unknown，
    // 否则详情面板会把正常结束的派发误判成「身份缺失」。
    status = "completed";
  } else if (task?.messageType === "tool_result") {
    // 已有 tool_result 但没给状态：结果已经送达，按完成处理；
    // 运行中的 tool_result 会带显式 running，走上面的分支。
    status = "completed";
  } else if (task?.messageType === "tool_call") {
    status = "running";
  }

  const progressLines = Array.isArray(resultMap.subAgentProgressLines)
    ? (resultMap.subAgentProgressLines as unknown[]).filter(
      (line): line is string => typeof line === "string" && line.trim().length > 0
    )
    : [];
  const liveText = asText(resultMap.subAgentLiveText);
  const elapsedMs =
    typeof resultMap.subAgentElapsedMs === "number"
      ? resultMap.subAgentElapsedMs
      : undefined;

  // 只认新协议的结构化身份字段；不再从 observation 文本猜 childSessionId/childRequestId。
  // 顶层和 resultMap 都是结构化来源：时间线投影会把身份固定在 resultMap，
  // 历史/会话树节点也可能把同一字段放在 task 顶层，两种形状都必须识别。
  const childSessionId =
    asText(resultMap.childSessionId) ||
    asText(taskRecord?.childSessionId) ||
    (parsed.structured ? parsed.childSessionId : "");
  const childRequestId =
    asText(resultMap.childRequestId) ||
    asText(taskRecord?.childRequestId) ||
    (parsed.structured ? parsed.childRequestId : "");
  const agentId =
    parsed.agentId ||
    asText(resultMap.agentId) ||
    asText(taskRecord?.agentId) ||
    asText(resultMap.subAgentId) ||
    asText(taskRecord?.subAgentId);
  const backgroundTaskId =
    parsed.backgroundTaskId ||
    asText(resultMap.backgroundTaskId) ||
    asText(taskRecord?.backgroundTaskId) ||
    (parsed.isAsync ? agentId : "");
  const totalTokens =
    parsed.totalTokens ??
    asFiniteNumber(resultMap.totalTokens) ??
    asFiniteNumber(taskRecord?.totalTokens);
  const totalToolUseCount =
    parsed.totalToolUseCount ??
    asFiniteNumber(resultMap.totalToolUseCount) ??
    asFiniteNumber(taskRecord?.totalToolUseCount);
  const totalDurationMs =
    parsed.totalDurationMs ??
    asFiniteNumber(resultMap.totalDurationMs) ??
    asFiniteNumber(taskRecord?.totalDurationMs) ??
    (typeof resultMap.subAgentElapsedMs === "number"
      ? resultMap.subAgentElapsedMs
      : undefined);
  const errorMsg =
    parsed.errorMsg ||
    asText(resultMap.errorMsg) ||
    asText(resultMap.error) ||
    asText(taskRecord?.errorMsg) ||
    asText(taskRecord?.error);

  // 终态摘要：父流 subagent_end 帧先于 observation 到达时用它占位，
  // 观察结果落地后仍以 observation 的 content 为准（这里只是摘要行文案）。
  const summary =
    asText(resultMap.subAgentSummary);

  return {
    isAgent: isSubAgentParentTask(task),
    description,
    subagentType,
    prompt,
    status,
    agentId,
    childSessionId,
    childRequestId,
    content: parsed.content,
    totalToolUseCount,
    totalDurationMs,
    totalTokens,
    errorMsg,
    runInBackground: isRunInBackgroundAgent(task),
    backgroundTaskId: backgroundTaskId || undefined,
    liveText,
    progressLines,
    elapsedMs,
    summary,
  };
}

/**
 * 派发在子会话创建前就被拒绝。
 *
 * 这类卡永远不会有 `childSessionId`，不能按「历史身份缺失」处理；它的事实是
 * 「本次派发没有子会话」。判定只看终态错误文本里的启动前失败原因，不把
 * 子 Agent 自己的业务失败或普通空输出算进来。
 */
export function isRejectedDispatch(
  task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>
): boolean {
  if (!task) {
    return false;
  }
  const display = resolveSubAgentDisplay(task);
  if (display.childSessionId || display.status === "running") {
    return false;
  }
  const resultMap = resolveTaskFields(task) as Record<string, unknown>;
  const structuredErrorCode = asText(resultMap.errorCode);
  if (
    resultMap.agentCreated === false ||
    resultMap.agentCreated === "false" ||
    structuredErrorCode === "TREE_QUOTA_EXCEEDED" ||
    structuredErrorCode === "DIRECT_CHILD_LIMIT" ||
    structuredErrorCode === "MAX_DEPTH" ||
    structuredErrorCode === "BACKGROUND_EXECUTOR_REJECTED" ||
    structuredErrorCode === "BACKGROUND_UNAVAILABLE" ||
    structuredErrorCode === "AGENT_BUSY" ||
    structuredErrorCode === "CANCELLED_BEFORE_READY"
  ) {
    return true;
  }
  const evidence = [
    display.errorMsg,
    asText(resultMap.errorMsg),
    asText(resultMap.error),
    resolveTaskToolResultText(task),
  ]
    .filter(Boolean)
    .join("\n");
  return /同时运行的子 Agent|同时存活子 Agent|子 Agent 并发|并发上限|直接子节点已达上限|工具池为空|prompt 不能为空|父 Agent 已停止|父 run 已取消|子 Agent 深度|嵌套深度|启动失败|后台执行器拒绝|就绪前|SubAgentRunner 未注入|子会话身份落库失败/.test(
    evidence
  );
}

export function buildSubAgentAction(task: CHAT.Task) {
  const display = resolveSubAgentDisplay(task);
  if (display.status === "running") {
    return {
      action: "派发子智能体",
      tool: "Agent",
      name: display.description
        ? `${display.subagentType} · ${display.description}`
        : display.subagentType,
    };
  }
  if (display.status === "failed") {
    return {
      action: "子智能体失败",
      tool: "Agent",
      name: display.description
        ? `${display.subagentType} · ${display.description}`
        : display.subagentType,
    };
  }
  if (display.status === "cancelled") {
    return {
      action: "子智能体已停止",
      tool: "Agent",
      name: display.description
        ? `${display.subagentType} · ${display.description}`
        : display.subagentType,
    };
  }
  const metaParts: string[] = [display.subagentType];
  if (display.description) {
    metaParts.push(display.description);
  }
  if (display.totalToolUseCount != null) {
    metaParts.push(`${display.totalToolUseCount} tools`);
  }
  const duration = formatDurationCompact(display.totalDurationMs);
  if (duration) {
    metaParts.push(duration);
  }
  return {
    action: "子智能体完成",
    tool: "Agent",
    name: metaParts.join(" · "),
  };
}

export function buildSubAgentMarkdown(
  task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>
) {
  const display = resolveSubAgentDisplay(task);
  if (!display.isAgent) {
    return "";
  }

  const lines: string[] = [];
  lines.push(`### SubAgent · ${display.subagentType}`);
  if (display.description) {
    lines.push(`**任务**：${display.description}`);
  }
  if (display.status === "running") {
    lines.push("");
    lines.push("> 子智能体运行中，请稍候…");
    if (display.prompt) {
      lines.push("");
      lines.push("**指令**");
      lines.push("");
      lines.push(display.prompt);
    }
    return lines.join("\n");
  }

  const badges: string[] = [];
  if (display.status === "completed") {
    badges.push("状态：完成");
  }
  if (display.status === "failed") {
    badges.push("状态：失败");
  }
  if (display.status === "cancelled") {
    badges.push("状态：已停止");
  }
  if (display.agentId) {
    badges.push(`ID：\`${display.agentId}\``);
  }
  if (display.totalToolUseCount != null) {
    badges.push(`工具次数：${display.totalToolUseCount}`);
  }
  const duration = formatDurationCompact(display.totalDurationMs);
  if (duration) {
    badges.push(`耗时：${duration}`);
  }
  if (badges.length) {
    lines.push(badges.join(" · "));
  }

  if (display.errorMsg) {
    lines.push("");
    lines.push(`**错误**：${display.errorMsg}`);
  }

  if (display.content) {
    lines.push("");
    lines.push("---");
    lines.push("");
    lines.push(display.content);
  } else if (display.prompt) {
    lines.push("");
    lines.push("**指令**");
    lines.push("");
    lines.push(display.prompt);
  }

  return lines.join("\n");
}
