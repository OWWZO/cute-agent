import type {
  ConversationRow,
  SubagentPayload,
  ToolCallPayload,
  ToolDisplay,
} from "../protocol/rows";
import type { SubAgentDisplay } from "@/utils/chat/subagent";
import type { AgentPhase } from "@/types/agentRuntime";
import type { DeepSearchTimelineCardModel } from "@/types/deepSearch";
import { buildDeepSearchTimelineCardModel } from "@/utils/deepSearch";
import type {
  AskUserHitlCardModel,
  DesktopHitlCardModel,
  PlanApprovalHitlCardModel,
} from "./hitlCardModel";
import type { BrowserToolCardView } from "./browserCardModel";
import type { ReadSnippet } from "@/components/Dialogue/tools/toolPreviewSource";

export type ToolCardStatus =
  | "running"
  | "approval"
  | "ok"
  | "error"
  | "suspended";

/** 点击工具卡打开右侧预览时附带的定位信息（目前用于 DeepSearch 章节）。 */
export type ToolCardOpenOptions = {
  chapterId?: string;
  chapterTitle?: string;
};

type ToolCardBase = {
  /** 稳定身份：折叠状态持久化与进场动画去重共用。 */
  rowId: string;
  toolCallId: string;
  toolName: string;
  status: ToolCardStatus;
  /** 原始入参文本（流式期间可能尚未闭合）。 */
  inputText: string;
  /** 展示文本；来自 `output.text`，不是账本原文。 */
  outputText: string;
  /** 展示用输出行；已按行拆分。 */
  output: string[];
  /** 工具卡唯一展示事实。 */
  display: ToolDisplay;
  errorMessage: string;
  /** 输出截断（output.truncated）。 */
  truncated: boolean;
  /** 入参窗口截断（inputTruncated），入参流预览的截断提示认这个。 */
  inputTruncated: boolean;
  /** 未截断入参计数（后端给）：窗口文本冻结后 chip 靠它们继续增长。 */
  inputLength?: number;
  inputBodyLength?: number;
  inputLineCount?: number;
  argsStreaming: boolean;
  showArgStream: boolean;
  /**
   * 终态耗时约数（ms）：由行 `updatedAt - createdAt` 派生，含排队/审批等待，
   * 只能标「约」展示；运行/审批中与时间戳不可用时为 undefined。
   */
  durationMs?: number;
};

export type ToolCardModel =
  | (ToolCardBase & { presentation: { kind: "generic" } })
  | (ToolCardBase & { presentation: { kind: "edit" } })
  | (ToolCardBase & { presentation: { kind: "mcp" } })
  | (ToolCardBase & { presentation: { kind: "exec_command" } })
  | (ToolCardBase & { presentation: { kind: "write_stdin" } })
  | (ToolCardBase & { presentation: { kind: "code_execution" } })
  | (ToolCardBase & { presentation: { kind: "code_mode" } })
  | (ToolCardBase & { presentation: { kind: "host_cli" } })
  | (ToolCardBase & { presentation: { kind: "list" } })
  | (ToolCardBase & { presentation: { kind: "schema" } })
  | (ToolCardBase & { presentation: { kind: "describe" } })
  | (ToolCardBase & { presentation: { kind: "keyvalue" } })
  | (ToolCardBase & { presentation: { kind: "table" } })
  | (ToolCardBase & { presentation: { kind: "artifacts" } })
  | (ToolCardBase & { presentation: { kind: "search" } })
  | (ToolCardBase & { presentation: { kind: "web_search" } })
  | (ToolCardBase & { presentation: { kind: "web_fetch" } })
  | (ToolCardBase & { presentation: { kind: "todo" } })
  | (ToolCardBase & { presentation: { kind: "task_stop" } })
  | (ToolCardBase & { presentation: { kind: "message" } })
  | (ToolCardBase & { presentation: { kind: "plan_guidance" } })
  | (ToolCardBase & { presentation: { kind: "plan" } })
  | (ToolCardBase & { presentation: { kind: "ask_user" } })
  | (ToolCardBase & { presentation: { kind: "skill" } })
  | (ToolCardBase & {
      presentation: {
        kind: "read";
        snippet: ReadSnippet | null;
        notice: string | null;
      };
    })
  | (ToolCardBase & {
      presentation: {
        kind: "agent";
        view: SubAgentDisplay;
        meta: {
          rejectedDispatch: boolean;
          phase: AgentPhase | null;
          nestedCount: number;
        };
      };
    })
  | (ToolCardBase & {
      presentation: { kind: "browser"; view: BrowserToolCardView };
    })
  | (ToolCardBase & {
      presentation: {
        kind: "deep_search";
        view: DeepSearchTimelineCardModel | undefined;
      };
    })
  /** 仅旧 Home/Timeline 适配器产出；canonical toolCall/subagent 行不再产生。 */
  | (ToolCardBase & {
      presentation: { kind: "askuser"; view: AskUserHitlCardModel };
    })
  | (ToolCardBase & {
      presentation: { kind: "desktop"; view: DesktopHitlCardModel };
    });

export type ReadToolCardModel = Extract<
  ToolCardModel,
  { presentation: { kind: "read" } }
>;
export type AgentToolCardModel = Extract<
  ToolCardModel,
  { presentation: { kind: "agent" } }
>;

export function toReadToolCardModel(
  model: ToolCardModel
): ReadToolCardModel | null {
  return model.presentation.kind === "read"
    ? (model as ReadToolCardModel)
    : null;
}

export function toAgentToolCardModel(
  model: ToolCardModel
): AgentToolCardModel | null {
  return model.presentation.kind === "agent"
    ? (model as AgentToolCardModel)
    : null;
}

function text(value: unknown): string {
  return typeof value === "string" ? value : "";
}

function firstLine(value: string): string {
  const line = value.split("\n", 1)[0]?.trim() ?? "";
  return line.length > 160 ? line.slice(0, 160) : line;
}

/**
 * 展示层人话清洗：内部字段文案不直接给用户看。
 *
 * 后端 errorMsg / 历史账本行里可能带 `tool result ok=false`、
 * `shell command exited with code 1` 这类内部口径，工具结果 JSON
 * 里也可能平铺 `ok` / `failed` 信封字段。这里只改展示文本，
 * 不改给模型的数据；命令本身的输出（非 JSON 文本）原样保留，
 * 用户跑 `echo ok=false` 看到的仍是原文。
 */
export function humanizeToolErrorText(value: string): string {
  let text = value.trim();
  if (!text) {
    return "";
  }
  text = text.replace(
    /shell command exited with code (-?\d+)/gi,
    "退出码 $1"
  );
  text = text.replace(/tool result reports HTTP 403/gi, "对方拒绝访问（HTTP 403）");
  text = text.replace(/tool result reports connection failure/gi, "连接失败");
  text = text.replace(/tool result reports:\s*/gi, "");
  const okFalse = text.match(/^tool result ok=false(?::\s*([\s\S]+))?$/i);
  if (okFalse) {
    const detail = (okFalse[1] ?? "").trim();
    return detail ? humanizeToolErrorText(detail) : "未通过";
  }
  text = text.replace(/tool result ok=false:?\s*/gi, "");
  return stripInternalFieldTokens(text) || "未通过";
}

function stripInternalFieldTokens(text: string): string {
  return text
    .replace(/,\s*"(?:ok|failed|tool_ok)"\s*:\s*(?:true|false)/gi, "")
    .replace(/"(?:ok|failed|tool_ok)"\s*:\s*(?:true|false)\s*,?/gi, "")
    .replace(/\b(?:ok|failed|tool_ok)=(?:true|false)\b\s*,?/gi, "")
    .replace(/"(?:errorMsg|error_msg)"\s*:/gi, '"错误":')
    .replace(/"(?:command_exit_code|exit_code)"\s*:/gi, '"退出码":')
    .replace(/\n{3,}/g, "\n\n")
    .trim();
}

/** 工具结果文本：只清洗 JSON 信封与内部口径单行，普通输出原样。 */
export function humanizeToolOutputText(value: string): string {
  const trimmed = value.trim();
  if (!trimmed) {
    return value;
  }
  if (/^shell command exited with code -?\d+$/i.test(trimmed)) {
    return humanizeToolErrorText(trimmed);
  }
  if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
    return stripInternalFieldTokens(value);
  }
  return value;
}

function stringifyInput(input: unknown): string {
  if (input == null) {
    return "";
  }
  try {
    return JSON.stringify(input);
  } catch {
    return "";
  }
}

function fallbackDisplay(payload: ToolCallPayload): ToolDisplay {
  const outputText = humanizeToolOutputText(text(payload.output?.text));
  const summary = firstLine(outputText);
  return { kind: "text", summary, text: outputText };
}

function mapDisplayStatus(
  payload: ToolCallPayload,
  rowStatus: ConversationRow["status"]
): ToolCardStatus {
  if (payload.status === "error" || rowStatus === "FAILED") {
    return "error";
  }
  if (payload.status === "cancelled" || rowStatus === "CANCELLED") {
    return "suspended";
  }
  // 等待审批是独立状态，不能并入 running：用户要分清「在跑」和「等我确认」
  // （HIG feedback：状态就近可见；generative-ai：许可前明确停驻）。
  if (payload.status === "pendingApproval") {
    return "approval";
  }
  // 行已完成但 payload 还停在 inputStreaming（入参流中断 / 重试换行时
  // 只来了行级终态）：认行终态收口，不留一张永远 running 的草稿卡。
  // 只收这一种陈旧组合，其余状态口径不变。
  if (rowStatus === "COMPLETED" && payload.status === "inputStreaming") {
    return "ok";
  }
  if (
    payload.status === "running" ||
    payload.status === "inputStreaming" ||
    rowStatus === "RUNNING" ||
    rowStatus === "WAITING_INPUT"
  ) {
    return "running";
  }
  return "ok";
}

function mapAgentStatus(value: string): SubAgentDisplay["status"] {
  switch (value) {
    case "running":
    case "waiting":
    case "async_launched":
      return "running";
    case "failed":
      return "failed";
    case "cancelled":
      return "cancelled";
    case "completed":
    case "success":
    case "succeeded":
    case "done":
      return "completed";
    default:
      return "unknown";
  }
}

/**
 * 派发在子会话创建前就被拒绝。
 *
 * 这类卡永远不会有 `childSessionId`，不能按「历史身份缺失」处理；它的事实是
 * 「本次派发没有子会话」。判定只看终态错误文本里的启动前失败原因，不把
 * 子 Agent 自己的业务失败算进来。
 */
const REJECTED_DISPATCH_PATTERN =
  /同时运行的子 Agent|同时存活子 Agent|子 Agent 并发|并发上限|直接子节点已达上限|工具池为空|prompt 不能为空|父 Agent 已停止|父 run 已取消|子 Agent 深度|嵌套深度|启动失败|后台执行器拒绝|就绪前|SubAgentRunner 未注入|子会话身份落库失败/;

function isRejectedDispatch(
  view: SubAgentDisplay,
  evidence: string
): boolean {
  if (view.childSessionId || view.status === "running") {
    return false;
  }
  return REJECTED_DISPATCH_PATTERN.test(evidence);
}

function subAgentStatus(row: Extract<ConversationRow, { kind: "subagent" }>): SubAgentDisplay["status"] {
  const phase = text(row.payload.subAgentPhase).toLowerCase();
  if (phase.includes("fail") || phase === "rejected") {
    return "failed";
  }
  if (phase.includes("cancel") || phase.includes("stop")) {
    return "cancelled";
  }
  if (
    phase === "completed" ||
    phase === "complete" ||
    phase === "success" ||
    phase === "succeeded" ||
    phase === "done"
  ) {
    return "completed";
  }
  if (
    phase === "running" ||
    phase === "in_progress" ||
    phase === "working" ||
    phase === "streaming" ||
    phase === "async_launched"
  ) {
    return "running";
  }
  switch (row.status) {
    case "FAILED":
      return "failed";
    case "CANCELLED":
      return "cancelled";
    case "RUNNING":
    case "WAITING_INPUT":
      return "running";
    default:
      return "completed";
  }
}

function subAgentView(
  payload: SubagentPayload,
  row: Extract<ConversationRow, { kind: "subagent" }>
): SubAgentDisplay {
  const status = subAgentStatus(row);
  const input =
    payload.input && typeof payload.input === "object"
      ? (payload.input as Record<string, unknown>)
      : {};
  return {
    isAgent: true,
    description: text(payload.description) || text(input.description),
    subagentType: text(payload.agentName) || "general-purpose",
    // 派发 prompt 只用于行身份（角度/任务摘要提取），不整段上行。
    prompt: text(input.prompt),
    status,
    agentId: text(payload.agentId),
    childSessionId: text(payload.childSessionId),
    childRequestId: text(payload.childRequestId),
    content: text(payload.summary),
    totalTokens:
      typeof payload.totalTokens === "number" ? payload.totalTokens : undefined,
    errorMsg: humanizeToolErrorText(text(payload.errorMsg)),
    runInBackground: Boolean(
      text(payload.backgroundTaskId) ||
        text(payload.subAgentPhase).toLowerCase() === "async_launched"
    ),
    backgroundTaskId: text(payload.backgroundTaskId) || undefined,
    liveText: text(payload.subAgentLiveText),
    progressLines: Array.isArray(payload.subAgentProgressLines)
      ? payload.subAgentProgressLines
      : [],
    elapsedMs:
      typeof payload.subAgentElapsedMs === "number"
        ? payload.subAgentElapsedMs
        : undefined,
    summary: text(payload.summary),
  };
}

function agentViewFromDisplay(
  display: Extract<ToolDisplay, { kind: "agent" }>
): SubAgentDisplay {
  return {
    isAgent: true,
    description: text(display.summary),
    subagentType: "general-purpose",
    prompt: "",
    status: display.status ? mapAgentStatus(display.status) : "unknown",
    agentId: text(display.agentId),
    childSessionId: text(display.childSessionId),
    childRequestId: "",
    content: text(display.summary),
    totalTokens:
      typeof display.totalTokens === "number" ? display.totalTokens : undefined,
    errorMsg: "",
    runInBackground: false,
    liveText: "",
    progressLines: Array.isArray(display.activity) ? display.activity : [],
    summary: text(display.summary),
  };
}

function deepSearchViewFromDisplay(
  display: Extract<ToolDisplay, { kind: "deep_search" }>,
  status: ToolCardStatus
): DeepSearchTimelineCardModel | undefined {
  const stage = display.stage || (status === "running" ? "extend" : "report");
  return buildDeepSearchTimelineCardModel({
    messageType: "deep_search",
    stage: { messageType: stage },
    query: display.query,
    answer: display.answer,
    isFinal: status !== "running",
    chapterStreaming: display.chapterStreaming,
    chapterSummary: stage === "chapter_summary" ? display.answer : undefined,
    chapters: display.chapters,
    searchResult: {
      query: display.queries ?? (display.query ? [display.query] : []),
      docs: (display.sources ?? []).map((source) => ({
        title: source.title,
        link: source.link,
        content: source.summary,
        faviconUrl: source.faviconUrl,
        publishedDate: source.publishedDate,
        author: source.author,
      })),
    },
  });
}

function deriveDurationMs(
  row: Pick<ConversationRow, "createdAt" | "updatedAt">,
  status: ToolCardStatus
): number | undefined {
  if (status === "running" || status === "approval") {
    return undefined;
  }
  const created = Date.parse(row.createdAt);
  const updated = Date.parse(row.updatedAt);
  if (!Number.isFinite(created) || !Number.isFinite(updated)) {
    return undefined;
  }
  const diff = updated - created;
  return diff >= 0 ? diff : undefined;
}

function baseFromToolCall(
  row: Extract<ConversationRow, { kind: "toolCall" }>
): ToolCardBase {
  const payload = row.payload;
  const display = payload.output?.display ?? fallbackDisplay(payload);
  const outputText = humanizeToolOutputText(text(payload.output?.text));
  const inputText = text(payload.inputText) || stringifyInput(payload.input);
  const rowTerminal =
    row.status === "COMPLETED" ||
    row.status === "FAILED" ||
    row.status === "CANCELLED";
  // 入参流只在行未终态时成立：中断 / 失败 / 取消后草稿卡转终态卡，
  // 不靠 payload.status 是否被终态 upsert 改写来收口。
  const argsStreaming = payload.status === "inputStreaming" && !rowTerminal;
  const status = mapDisplayStatus(payload, row.status);
  return {
    rowId: row.rowId,
    toolCallId: text(payload.toolCallId),
    toolName: text(payload.toolName),
    status,
    durationMs: deriveDurationMs(row, status),
    inputText,
    outputText,
    output: outputText ? outputText.split("\n") : [],
    display,
    errorMessage: humanizeToolErrorText(text(payload.error?.message)),
    truncated: payload.output?.truncated === true,
    inputTruncated: payload.inputTruncated === true,
    inputLength: payload.inputLength,
    inputBodyLength: payload.inputBodyLength,
    inputLineCount: payload.inputLineCount,
    argsStreaming,
    showArgStream:
      argsStreaming ||
      (row.status === "RUNNING" && !payload.input && inputText.trim().startsWith("{")),
  };
}

function fromToolCall(
  row: Extract<ConversationRow, { kind: "toolCall" }>
): ToolCardModel {
  const base = baseFromToolCall(row);
  const display = base.display;
  switch (display.kind) {
    case "file_diff":
      return { ...base, presentation: { kind: "edit" } };
    case "read":
      return {
        ...base,
        presentation: {
          kind: "read",
          snippet: display.snippet
            ? { content: display.snippet, path: display.path }
            : null,
          notice: display.notice || null,
        },
      };
    case "mcp":
      return { ...base, presentation: { kind: "mcp" } };
    case "exec_command":
      return { ...base, presentation: { kind: "exec_command" } };
    case "write_stdin":
      return { ...base, presentation: { kind: "write_stdin" } };
    case "code_execution":
      return { ...base, presentation: { kind: "code_execution" } };
    case "code_mode":
      return { ...base, presentation: { kind: "code_mode" } };
    case "host_cli":
      return { ...base, presentation: { kind: "host_cli" } };
    case "list":
      return { ...base, presentation: { kind: "list" } };
    case "schema":
      return { ...base, presentation: { kind: "schema" } };
    case "describe":
      return { ...base, presentation: { kind: "describe" } };
    case "keyvalue":
      return { ...base, presentation: { kind: "keyvalue" } };
    case "table":
      return { ...base, presentation: { kind: "table" } };
    case "artifacts":
      return { ...base, presentation: { kind: "artifacts" } };
    case "search":
      return { ...base, presentation: { kind: "search" } };
    case "web_search":
      return { ...base, presentation: { kind: "web_search" } };
    case "web_fetch":
      return { ...base, presentation: { kind: "web_fetch" } };
    case "todo":
      return { ...base, presentation: { kind: "todo" } };
    case "task_stop":
      return { ...base, presentation: { kind: "task_stop" } };
    case "message":
      return { ...base, presentation: { kind: "message" } };
    case "plan_guidance":
      return { ...base, presentation: { kind: "plan_guidance" } };
    case "plan":
      return { ...base, presentation: { kind: "plan" } };
    case "ask_user":
      return { ...base, presentation: { kind: "ask_user" } };
    case "skill":
      return { ...base, presentation: { kind: "skill" } };
    case "browser":
      return {
        ...base,
        presentation: {
          kind: "browser",
          view: {
            action: display.summary || display.title || display.url || "",
            steps: (display.steps ?? []).map((step) => ({
              goal: step.goal ?? "",
              status: step.status ?? "",
            })),
          },
        },
      };
    case "deep_search":
      return {
        ...base,
        presentation: {
          kind: "deep_search",
          view: deepSearchViewFromDisplay(display, base.status),
        },
      };
    case "agent": {
      if (!text(display.agentId).trim() && !text(display.childSessionId).trim()) {
        return { ...base, presentation: { kind: "generic" } };
      }
      const agentView = agentViewFromDisplay(display);
      return {
        ...base,
        presentation: {
          kind: "agent",
          view: agentView,
          meta: {
            rejectedDispatch: isRejectedDispatch(
              agentView,
              [base.errorMessage, text(display.summary)].filter(Boolean).join("\n")
            ),
            phase: null,
            nestedCount: 0,
          },
        },
      };
    }
    default:
      return { ...base, presentation: { kind: "generic" } };
  }
}

function fromSubagent(
  row: Extract<ConversationRow, { kind: "subagent" }>
): ToolCardModel {
  const payload = row.payload;
  const view = subAgentView(payload, row);
  const display: ToolDisplay = {
    kind: "agent",
    agentId: text(payload.agentId),
    childSessionId: text(payload.childSessionId),
    status: view.status === "unknown" ? undefined : view.status,
    summary: text(payload.summary) || text(payload.description),
    activity: view.progressLines,
    totalTokens:
      typeof payload.totalTokens === "number" ? payload.totalTokens : undefined,
  };
  const status: ToolCardStatus =
    view.status === "failed"
      ? "error"
      : view.status === "cancelled"
        ? "suspended"
        : view.status === "running"
          ? "running"
          : row.status === "RUNNING"
            ? "running"
            : "ok";
  return {
    rowId: row.rowId,
    toolCallId: text(payload.toolCallId),
    toolName: "agent",
    status,
    inputText: stringifyInput(payload.input),
    outputText: "",
    output: [],
    display,
    errorMessage: humanizeToolErrorText(text(payload.errorMsg)),
    truncated: false,
    inputTruncated: false,
    argsStreaming: false,
    showArgStream: false,
    durationMs:
      typeof payload.subAgentElapsedMs === "number" &&
      Number.isFinite(payload.subAgentElapsedMs) &&
      payload.subAgentElapsedMs >= 0
        ? payload.subAgentElapsedMs
        : deriveDurationMs(row, status),
    presentation: {
      kind: "agent",
      view,
      meta: {
        rejectedDispatch: isRejectedDispatch(
          view,
          [view.errorMsg, text(payload.summary)].filter(Boolean).join("\n")
        ),
        phase: null,
        nestedCount: 0,
      },
    },
  };
}

/**
 * 行对象 → 工具卡模型缓存。
 *
 * 行是不可变对象：流式期间未变化的行引用稳定，变化的行是新对象。
 * 按行引用缓存后，workspaceItems / 名册 / 行渲染每帧只重建真正变化的
 * 那几行，不再对全部历史工具行重复 split 输出、stringify 入参、
 * Date.parse 终态耗时（1000 工具行时这是每帧数 ms 的纯浪费）。
 * WeakMap 随行对象回收，不需要手动失效；模型对象被多处共享，
 * 调用方不得原地修改它（现有调用方只读）。
 */
const toolCardModelCache = new WeakMap<
  Extract<ConversationRow, { kind: "toolCall" | "subagent" }>,
  ToolCardModel
>();

/** canonical 行 → 工具卡视图模型（新链路唯一入口）。 */
export function toToolCardModel(
  row: Extract<ConversationRow, { kind: "toolCall" | "subagent" }>
): ToolCardModel {
  const cached = toolCardModelCache.get(row);
  if (cached) {
    return cached;
  }
  const model = row.kind === "subagent" ? fromSubagent(row) : fromToolCall(row);
  toolCardModelCache.set(row, model);
  return model;
}

/**
 * plan_approval HITL 行 → 只读计划卡模型。
 *
 * <p>时间线用同一张 ZCode 风格计划卡承接 ExitPlanMode，批准/拒绝后仍然保留，
 * 不再依赖审批卡是否隐藏。</p>
 */
export function planToolCardModelFromHitl(
  model: PlanApprovalHitlCardModel
): ToolCardModel {
  const markdown = model.editedPlanContent || model.planContent;
  return {
    rowId: model.rowId,
    toolCallId: model.approvalId || model.rowId,
    toolName: "计划",
    status: "ok",
    inputText: "",
    outputText: markdown,
    output: [],
    display: {
      kind: "plan",
      markdown,
      planFilePath: model.planFilePath || undefined,
    },
    errorMessage: "",
    truncated: false,
    inputTruncated: false,
    argsStreaming: false,
    showArgStream: false,
    presentation: { kind: "plan" },
  };
}
