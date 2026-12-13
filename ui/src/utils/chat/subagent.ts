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
  errorMsg: string;
  runInBackground: boolean;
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
    resultMap.runInBackground === true
  ) {
    return true;
  }
  const observation = asText(resolveTaskToolResultText(task));
  if (/run_in_background\s*[:=]\s*true/i.test(observation)) {
    return true;
  }
  try {
    const parsed = JSON.parse(observation) as Record<string, unknown>;
    if (isRecord(parsed) && (parsed.run_in_background === true || parsed.runInBackground === true)) {
      return true;
    }
  } catch {
    // ignore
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
  return hasResumeFlag(task) || hasBackgroundFlag(task) || hasNestedSubAgentId(task);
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
export function parseAgentObservation(text?: string) {
  const raw = asText(text);
  if (!raw) {
    return {
      status: "" as string,
      agentType: "",
      agentId: "",
      childSessionId: "",
      childRequestId: "",
      totalToolUseCount: undefined as number | undefined,
      totalDurationMs: undefined as number | undefined,
      content: "",
      errorMsg: "",
    };
  }

  // 优先按「元数据头 + 空行 + 正文」解析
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
    const count = meta.totalToolUseCount ? Number(meta.totalToolUseCount) : undefined;
    const duration = meta.totalDurationMs ? Number(meta.totalDurationMs) : undefined;
    return {
      status: meta.status || "",
      agentType: meta.agentType || "",
      agentId: meta.agentId || "",
      childSessionId: meta.childSessionId || "",
      childRequestId: meta.childRequestId || "",
      totalToolUseCount: Number.isFinite(count) ? count : undefined,
      totalDurationMs: Number.isFinite(duration) ? duration : undefined,
      content: body || (meta.status ? "" : raw),
      errorMsg: meta.errorMsg || "",
    };
  }

  // JSON fallback
  try {
    const parsed = JSON.parse(raw) as Record<string, unknown>;
    if (isRecord(parsed)) {
      return {
        status: asText(parsed.status),
        agentType: asText(parsed.agentType),
        agentId: asText(parsed.agentId),
        childSessionId: asText(parsed.childSessionId),
        childRequestId: asText(parsed.childRequestId),
        totalToolUseCount:
          typeof parsed.totalToolUseCount === "number" ? parsed.totalToolUseCount : undefined,
        totalDurationMs:
          typeof parsed.totalDurationMs === "number" ? parsed.totalDurationMs : undefined,
        content: asText(parsed.content),
        errorMsg: asText(parsed.errorMsg),
      };
    }
  } catch {
    // ignore
  }

  return {
    status: "",
    agentType: "",
    agentId: "",
    childSessionId: "",
    childRequestId: "",
    totalToolUseCount: undefined,
    totalDurationMs: undefined,
    content: raw,
    errorMsg: "",
  };
}

export function resolveSubAgentDisplay(
  task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>
): SubAgentDisplay {
  const input = pickInput(task) as Record<string, unknown>;
  const description = asText(input.description);
  const subagentType = asText(input.subagent_type) || "general-purpose";
  const prompt = asText(input.prompt);

  const observationText = asText(
    resolveTaskToolResultText(task)
  );
  const parsed = parseAgentObservation(observationText);

  let status: SubAgentDisplay["status"] = "unknown";
  const resultMap = resolveTaskFields(task) as Record<string, unknown>;
  const resultStatus = normalizeStatus(
    resultMap.status
  );
  const taskRecord = task as Record<string, unknown> | undefined;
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
    asText(taskRecord?.childSessionId);
  const childRequestId =
    asText(resultMap.childRequestId) ||
    asText(taskRecord?.childRequestId);

  // 终态摘要：父流 subagent_end 帧先于 observation 到达时用它占位，
  // 观察结果落地后仍以 observation 的 content 为准（这里只是摘要行文案）。
  const summary =
    asText(resultMap.subAgentSummary);

  return {
    isAgent: isSubAgentParentTask(task),
    description,
    subagentType: parsed.agentType || subagentType,
    prompt,
    status,
    agentId: parsed.agentId,
    childSessionId,
    childRequestId,
    content: parsed.content,
    totalToolUseCount: parsed.totalToolUseCount,
    totalDurationMs: parsed.totalDurationMs,
    errorMsg: parsed.errorMsg,
    runInBackground: isRunInBackgroundAgent(task),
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
    structuredErrorCode === "BACKGROUND_EXECUTOR_REJECTED"
  ) {
    return true;
  }
  const evidence = [
    display.errorMsg,
    asText(resultMap.errorMsg),
    resolveTaskToolResultText(task),
  ]
    .filter(Boolean)
    .join("\n");
  return /同时运行的子 Agent|同时存活子 Agent|子 Agent 并发|并发上限|直接子节点已达上限|工具池为空|prompt 不能为空|父 Agent 已停止|父 run 已取消|子 Agent 深度|嵌套深度|启动失败|SubAgentRunner 未注入|子会话身份落库失败/.test(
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
