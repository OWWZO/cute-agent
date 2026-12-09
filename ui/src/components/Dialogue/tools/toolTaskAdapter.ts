import {
  resolveToolCallArgumentsText,
  resolveToolCallInput,
  resolveTaskResultMap,
  resolveTaskToolResult,
  resolveTaskToolResultText,
  resolveEffectiveToolStatus,
  isTaskToolSettled,
} from "@/utils/chat/toolCalls";
import {
  isSubAgentParentTask,
  isTerminalSubAgentPhase,
  resolveSubAgentDisplay,
} from "@/utils/chat/subagent";
import { identityKeys, readTaskIdentity } from "@/utils/chat/taskIdentity";
import { isTimelineToolActive } from "@/components/ChatView/streamState";
import { resolveTaskSummaryText } from "../contentHelpers";
import { isUsableUnifiedPatch } from "./toolDiff";

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

/** 被用户/父 run 主动停止的终态；展示语义是“已停止”，不是“执行失败”。 */
const STOPPED_TERMINAL_STATUSES = new Set([
  "cancelled",
  "canceled",
  "stopped",
  "aborted",
  "suspended",
]);

/**
 * 真正的失败终态。
 *
 * 后端会按触发路径给出 `timeout` / `failed` / `lost` 等不同词；如果这里
 * 只认 `failed` / `error`，这些状态会掉进末尾的 `return "ok"`，用户会看到
 * 一张绿色成功卡。取消类状态由上面的集合单独收口为 `suspended`。
 */
const FAILED_TERMINAL_STATUSES = new Set([
  "failed",
  "error",
  "danger",
  "timeout",
  "timed_out",
  "lost",
]);

function pickStatus(...sources: Array<Record<string, unknown> | undefined>): string {
  for (const source of sources) {
    const status = source?.status;
    if (typeof status === "string" && status.trim()) {
      return status.trim().toLowerCase();
    }
  }
  return "";
}

function pickArgumentsText(
  ...sources: Array<Record<string, unknown> | MESSAGE.ResultMap | undefined>
): string {
  for (const source of sources) {
    if (!source) continue;
    // 非空 argumentsText 已由 resolveToolCallArgumentsText 覆盖，无需再查一次。
    const direct = resolveToolCallArgumentsText(source as MESSAGE.ResultMap);
    if (direct) return direct;
  }
  return "";
}

/** 入参对象 → JSON 文本；空对象或不可序列化时返回空串，交由调用方继续回退。 */
function stringifyRecord(value: unknown): string {
  if (!isRecord(value) || Object.keys(value).length === 0) {
    return "";
  }
  try {
    return JSON.stringify(value);
  } catch {
    return "";
  }
}

export function resolveTaskToolName(tool: CHAT.Task): string {
  const resultMap = resolveTaskResultMap(tool) as Record<string, unknown>;
  const nested = isRecord(resultMap.resultMap)
    ? (resultMap.resultMap as Record<string, unknown>)
    : {};
  const resolvedToolResult = resolveTaskToolResult(tool);
  const fromResult =
    (typeof resultMap.toolName === "string" && resultMap.toolName) ||
    (typeof nested.toolName === "string" && nested.toolName) ||
    (typeof (tool as { toolName?: string }).toolName === "string" &&
      (tool as { toolName?: string }).toolName) ||
    "";
  const fromToolResult =
    (typeof resolvedToolResult?.toolName === "string" &&
      resolvedToolResult.toolName) ||
    "";
  if (isSubAgentParentTask(tool)) {
    return fromResult || fromToolResult || "task";
  }
  return fromResult || fromToolResult || tool.messageType || "tool";
}

export function resolveTaskToolArg(tool: CHAT.Task): string {
  const top = tool as unknown as Record<string, unknown>;
  const resultMap = resolveTaskResultMap(tool);
  const nested = isRecord(resultMap.resultMap)
    ? (resultMap.resultMap as MESSAGE.ResultMap)
    : undefined;
  // 执行态已有完整 input 时优先用 input（避免旧 argumentsText 盖住终态）
  const status = pickStatus(
    resultMap as Record<string, unknown> | undefined,
    nested as Record<string, unknown> | undefined,
    top
  );
  const argsStreamingFlag =
    (resultMap as { argsStreaming?: boolean } | undefined)?.argsStreaming ===
      true ||
    (nested as { argsStreaming?: boolean } | undefined)?.argsStreaming === true;
  // 参数流/running 早期优先 raw args（argumentsRaw 在 running 时仍展示）
  const preferRawArgs =
    argsStreamingFlag ||
    status === "streaming" ||
    status === "preparing" ||
    status === "running" ||
    !status;
  const argumentsText = pickArgumentsText(
    resultMap,
    nested,
    top,
    isRecord(top.resultMap) ? top.resultMap : undefined
  );
  if (preferRawArgs && argumentsText) {
    return argumentsText;
  }
  const input = stringifyRecord(resolveToolCallInput(resultMap));
  if (input) {
    return input;
  }

  // buildTaskFromEventData 可能把 input 摊到 task 顶层
  const topInput = stringifyRecord(top.input);
  if (topInput) {
    return topInput;
  }

  const toolParam = stringifyRecord(resolveTaskToolResult(tool)?.toolParam);
  if (toolParam) {
    return toolParam;
  }

  if (nested) {
    const nestedInput = stringifyRecord(resolveToolCallInput(nested));
    if (nestedInput) {
      return nestedInput;
    }
  }

  if (argumentsText) {
    return argumentsText;
  }

  return "";
}

export function resolveTaskToolStatus(
  tool: CHAT.Task
): "running" | "ok" | "error" | "suspended" {
  const resultMap = resolveTaskResultMap(tool);
  const status = resolveEffectiveToolStatus(tool);
  // 取消行通常带 errorMsg 作为停止原因；它不能把“已停止”降级成“执行失败”。
  if (STOPPED_TERMINAL_STATUSES.has(status)) {
    return "suspended";
  }
  if (
    FAILED_TERMINAL_STATUSES.has(status) ||
    Boolean((resultMap as Record<string, unknown>).errorMsg)
  ) {
    return "error";
  }
  // 子 Agent 的 subagent_end 相位是单向锁。迟到的 tool_result 可能仍写 running，
  // 不能让它把已经完成的卡片重新点亮扫光。
  if (isSubAgentParentTask(tool)) {
    const display = resolveSubAgentDisplay(tool);
    if (isTerminalSubAgentPhase(display.status)) {
      if (display.status === "failed") return "error";
      if (display.status === "cancelled") return "suspended";
      return "ok";
    }
    // 后台派发的 tool_result 可能已经 isFinal，但子 Agent 自己仍在跑
    // （observation 明确写着 running）；此时不能按普通工具终态收口。
    if (display.status === "running") {
      return "running";
    }
  }
  // isFinal / finish 已经落定，但传输层仍可能残留 running；终态优先。
  if (isTaskToolSettled(tool)) {
    return "ok";
  }
  if (
    isTimelineToolActive(tool) ||
    status === "streaming" ||
    status === "preparing" ||
    status === "running"
  ) {
    return "running";
  }
  // 其余情况（含缺省 status）都按成功终态渲染；真正运行中的任务已在上一步拦下。
  return "ok";
}

/**
 * 读后端产出的 unified diff（`workspace_edit` 结果里的 `diff` 字段）。
 *
 * 解析方式与 `toolPreviewSource.ts` 的 `extractReadResult` 同款：从 `toolResult` 取 JSON。
 * 拿不到（历史会话 / 生成失败 / 非 edit 工具）一律返回 null —— 调用方**必须**保留自己的
 * LCS 兜底，否则已落库的旧对话里 edit 卡会全部退化成参数 JSON。
 */
export function resolveTaskToolPatch(tool: CHAT.Task): string | null {
  const raw = resolveTaskToolResult(tool)?.toolResult;
  if (typeof raw !== "string") return null;
  const trimmed = raw.trim();
  if (!trimmed.startsWith("{")) return null;

  let parsed: unknown;
  try {
    parsed = JSON.parse(trimmed);
  } catch {
    return null;
  }
  if (!isRecord(parsed)) return null;

  const diff = (parsed as Record<string, unknown>).diff;
  return isUsableUnifiedPatch(diff) ? diff : null;
}

export function resolveTaskToolOutput(tool: CHAT.Task): string[] {
  const resultMap = resolveTaskResultMap(tool);
  const toolResultText = resolveTaskToolResultText(tool);
  const chunks: string[] = [];
  const seenBlocks = new Set<string>();
  const push = (value: unknown) => {
    if (typeof value !== "string") return;
    const trimmed = value.replace(/\r\n/g, "\n").trimEnd();
    if (!trimmed) return;
    if (seenBlocks.has(trimmed)) return;
    seenBlocks.add(trimmed);
    for (const line of trimmed.split("\n")) {
      chunks.push(line);
    }
  };

  push(toolResultText);
  push(resolveTaskSummaryText(tool));
  push(tool.result);
  push(resultMap.codeOutput);
  push(resultMap.data);
  push(resultMap.summary);
  push((resultMap as Record<string, unknown>).errorMsg);

  if (chunks.length === 0 && resultMap.code) {
    push(resultMap.code);
  }

  return chunks;
}

/**
 * 工具卡的稳定身份键：用于折叠状态持久化与进场动画去重。
 *
 * 后端事件里 `taskId` / `messageId` / `id` 三种字段都可能缺失（历史回放尤其明显），
 * 按优先级取第一个非空值。返回空串时调用方应视为「无稳定身份」——
 * 此时不写持久表，否则所有匿名卡会共用同一条开合状态。
 */
export function resolveToolKey(tool: CHAT.Task): string {
  const top = tool as unknown as Record<string, unknown>;
  // canonicalizer / renderTasks 写入的 id 就是这一张逻辑卡的 itemId；
  // 必须在 toolCallId 之前使用，否则一次 Deep Research 的所有子卡会共用
  // 同一个 toolCallId，React 会把它们当成同一张卡并反复复用/重挂。
  const renderedId =
    top.__timelineRendered === true && typeof tool.id === "string"
      ? tool.id.trim()
      : "";
  if (renderedId) {
    return renderedId;
  }
  // taskId 可能是同一子会话共享的父任务 ID，不能先于工具调用自身身份使用，
  // 否则展开一张子工具卡会让同组其他工具卡一起展开。
  const [toolIdentity] = identityKeys(readTaskIdentity(tool));
  if (toolIdentity) {
    return toolIdentity;
  }
  const candidates = [
    tool.messageId,
    tool.id,
    top.toolCallId,
    top.toolUseId,
    tool.taskId,
  ];
  for (const candidate of candidates) {
    if (typeof candidate === "string" && candidate.trim()) {
      return candidate.trim();
    }
  }
  return "";
}

