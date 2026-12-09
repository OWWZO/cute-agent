import {
  resolveChapterSummary,
  resolveDeepSearchStage,
  shouldRenderDeepSearchWorkspace,
} from "@/utils/deepSearch";
import { buildAction } from "@/utils/chat";
import {
  isSubAgentParentTask,
  isTerminalSubAgentPhase,
} from "@/utils/chat/subagent";
import { hasConclusionContent } from "@/utils/chat/conclusionContent";
import {
  isTaskToolFinal,
  isTaskToolSettled,
  resolveTaskResultMap,
  resolveTaskToolResult,
  resolveTaskToolResultText,
} from "@/utils/chat/toolCalls";
import { getTaskFiles, isFileListOnlyTask } from "@/utils/taskArtifacts";
import { isValidJSON } from "@/utils";
import type { ActiveRunState } from "./chatView.types";

export type RunPhase =
  | "idle"
  | "queued"
  | "thinking"
  | "planning"
  | "working"
  | "crafting"
  | "settling"
  | "failed"
  | "stopped";

export type RunAttention = "timeline" | "workspace" | "composer";

export type RunPresence = {
  phase: RunPhase;
  hint: string;
  attention: RunAttention;
  workspaceTitle?: string;
};

export function isChatItemRunning(chat?: CHAT.ChatItem | null): boolean {
  if (!chat) {
    return false;
  }
  if (isParentLoopLive(chat)) {
    return true;
  }
  return String(chat.metrics?.status || "").toUpperCase() === "RUNNING";
}

const TERMINAL_CHAT_STATUSES = new Set([
  "SUCCESS",
  "FAILED",
  "STOPPED",
  "TIMEOUT",
]);

/** 账本已经给出终态且主卡不再 loading。 */
export function isChatItemTerminal(chat?: CHAT.ChatItem | null): boolean {
  if (!chat || chat.loading) {
    return false;
  }
  return TERMINAL_CHAT_STATUSES.has(
    String(chat.metrics?.status || "").toUpperCase()
  );
}

/**
 * 只有实际执行中的 run 才需要自动建立观察流。
 * WAITING_INPUT 是 AskUser/PlanApproval 的业务停驻态，不应被当作断线任务续绑。
 */
export function isChatItemFollowable(chat?: CHAT.ChatItem | null): boolean {
  if (!isChatItemRunning(chat)) {
    return false;
  }
  if (String(chat?.metrics?.status || "").toUpperCase() === "WAITING_INPUT") {
    return false;
  }
  return !hasPendingAskUserQuestion(chat);
}

/** 父 ReAct 循环仍可 inject；根 result 后即使后台子 Agent 还在跑也返回 false。 */
export function isParentLoopLive(chat?: CHAT.ChatItem | null): boolean {
  if (!chat) {
    return false;
  }
  if (hasPendingAskUserQuestion(chat)) {
    return true;
  }
  if (chat.loading) {
    return true;
  }
  const status = String(chat.metrics?.status || "").toUpperCase();
  if (status === "WAITING_INPUT") {
    return true;
  }
  if (hasConclusionContent(chat.conclusion)) {
    return false;
  }
  return status === "RUNNING";
}

/**
 * 时间线自身的运行态与"父循环是否还能 inject"不同。
 *
 * 父循环可能已经产出终答但 run 仍在收口（后台任务 / 结算帧）；此时不能
 * 让思考块因为 conclusion 短暂出现而收起。只有 run 真正进入终态才结束动画。
 */
export function isTimelineRunLive(chat?: CHAT.ChatItem | null): boolean {
  if (!chat) {
    return false;
  }
  if (hasPendingAskUserQuestion(chat) || chat.loading) {
    return true;
  }
  const status = String(chat.metrics?.status || "").toUpperCase();
  return status === "RUNNING" || status === "WAITING_INPUT";
}

export function hasRunningBackgroundTask(chat?: CHAT.ChatItem | null): boolean {
  return (chat?.multiAgent?.tasks || []).flat().some((task) => {
    if (!task) {
      return false;
    }
    const map = (task.resultMap || {}) as Record<string, unknown>;
    const background =
      map.run_in_background === true || map.runInBackground === true;
    if (!background) {
      return false;
    }
    const obs = String(
      task.toolResult?.toolResult || map.toolResult || map.answer || ""
    );
    return (
      String(map.status || "").toLowerCase() === "running" ||
      /"status"\s*:\s*"running"/i.test(obs)
    );
  });
}

/**
 * 后台子 Agent 父卡的刷新决策。
 * <p>
 * 注意：传输层默认挂起（deferBackgroundSettle=true）时，后台结算 tool_result 经活连接
 * 推送、stream_settle 关流，父卡天然秒级刷新，本函数暂无消费方；仅全解耦模式
 * （flag=false，父流 root result 即关）才需要它驱动冷路径重拉。保留作模式切换时的
 * 现成积木，默认路径不走轮询。
 */
export function planBackgroundCardRefresh(input: {
  loading: boolean;
  chat?: CHAT.ChatItem | null;
}): "idle" | "poll" {
  if (input.loading) {
    return "idle";
  }
  const chat = input.chat;
  if (!chat?.requestId) {
    return "idle";
  }
  if (String(chat.metrics?.status || "").toUpperCase() === "WAITING_INPUT") {
    return "idle";
  }
  return hasRunningBackgroundTask(chat) ? "poll" : "idle";
}

const WORKSPACE_HIDDEN_MESSAGE_TYPES = new Set([
  "task_summary",
  "result",
  "tool_thought",
  "llm_reasoning",
  // tool_thought = 过程回复；llm_reasoning = 原生 CoT
  "llm_retry",
  // 子 Agent 心跳，不进工作区/时间线注意力
  "subagent_progress",
  "plan_approval",
  "session_tasks",
  "user_brief",
  // GenUI 只在对话主回复区展示，不进工作区
  // 上下文占用仅驱动 ContextMeter
  "context_usage",
]);

/**
 * 只有真正“值得抢焦点”的产物才自动打开右侧工作区。
 * tool_call / 纯 tool_result 不自动抢焦点，但时间线点击后仍可查看结果。
 * ask_user_question / plan_approval 交互在底部 Dock，不抢右侧工作区。
 * desktop_control 需要右侧 iframe 展示桌面。
 */
const WORKSPACE_ATTENTION_MESSAGE_TYPES = new Set([
  "file",
  "html",
  "markdown",
  "ppt",
  "code",
  "browser",
  "knowledge",
  "data_analysis",
  "deep_search",
  "desktop_control",
]);

const CRAFTING_MESSAGE_TYPES = new Set([
  "file",
  "html",
  "markdown",
  "ppt",
  "code",
  "data_analysis",
  "deep_search",
]);

function isTaskFinal(task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>) {
  return isTaskToolFinal(task);
}

function hasWorkspaceArtifacts(
  task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>
) {
  if (!task) {
    return false;
  }
  if (Array.isArray(task.artifactRefs) && task.artifactRefs.length > 0) {
    return true;
  }
  try {
    return getTaskFiles(task as CHAT.Task).length > 0;
  } catch {
    return false;
  }
}

export function resolveTaskToolName(
  task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>
) {
  return String(
    resolveTaskToolResult(task)?.toolName ||
      resolveTaskResultMap(task).toolName ||
      ""
  ).toLowerCase();
}

function readRunSqlPayload(
  task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>
): Record<string, unknown> {
  const raw = resolveTaskToolResult(task)?.toolResult;
  if (!raw || typeof raw !== "string") {
    return {};
  }
  try {
    const parsed = JSON.parse(raw);
    return typeof parsed === "object" && parsed !== null && !Array.isArray(parsed)
      ? (parsed as Record<string, unknown>)
      : {};
  } catch {
    return {};
  }
}

export function isRunSqlTask(
  task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>
) {
  return resolveTaskToolName(task) === "run_sql";
}

/** 只有成功且有结果（或 dry-run 通过）的 run_sql 才值得打开右侧面板。 */
export function isRunSqlPanelWorthy(
  task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>
) {
  if (!isRunSqlTask(task)) {
    return false;
  }
  const payload = readRunSqlPayload(task);
  if (payload.dryRun === true) {
    return false;
  }
  return payload.ok === true || payload.status === "ok";
}

/** canvas_publish 实时是 tool_call，历史回放是 html；两者都应打开右侧预览。 */
export function isCanvasPublishPreviewTask(
  task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>
) {
  if (!task) {
    return false;
  }
  if (task.messageType === "html") {
    return true;
  }
  return resolveTaskToolName(task) === "canvas_publish";
}

export function isWorkspaceRenderableTask(
  task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>
) {
  if (!task) {
    return false;
  }

  if (isFileListOnlyTask(task)) {
    return false;
  }

  if (WORKSPACE_HIDDEN_MESSAGE_TYPES.has(task.messageType || "")) {
    return false;
  }

  if (task.messageType === "deep_search") {
    return shouldRenderDeepSearchWorkspace(resolveTaskResultMap(task).messageType);
  }

  return true;
}

/**
 * 自动打开 / 跟随工作区的注意力过滤：产物优先，工具调用噪声排除。
 */
export function isWorkspaceAttentionTask(
  task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>
) {
  if (!isWorkspaceRenderableTask(task)) {
    return false;
  }

  const messageType = task?.messageType || "";
  if (isRunSqlTask(task)) {
    return isRunSqlPanelWorthy(task);
  }
  if (messageType === "deep_search") {
    return true;
  }

  if (isCanvasPublishPreviewTask(task)) {
    return hasWorkspaceArtifacts(task);
  }

  if (
    WORKSPACE_ATTENTION_MESSAGE_TYPES.has(messageType) ||
    messageType === "tool_result"
  ) {
    return hasWorkspaceArtifacts(task);
  }

  return false;
}

/**
 * Structured data 入参/出参已隐藏：这类任务点击时间线时也不展开右侧面板。
 */
export function isStructuredDataOnlyTask(
  task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>
) {
  if (!task) {
    return false;
  }

  const messageType = task.messageType || "";
  if (messageType === "tool_call") {
    if (isRunSqlTask(task)) {
      return !isRunSqlPanelWorthy(task);
    }
    if (isCanvasPublishPreviewTask(task) && hasWorkspaceArtifacts(task)) {
      return false;
    }
    // 子智能体卡片本身也不打开右侧：嵌套工具在时间线展开查看，
    // 否则 JSON 出参隐藏后会弹出空白工作区。
    return true;
  }

  if (messageType !== "tool_result") {
    return false;
  }

  if (isRunSqlTask(task)) {
    return !isRunSqlPanelWorthy(task);
  }

  if (hasWorkspaceArtifacts(task)) {
    return false;
  }

  const toolName = resolveTaskToolName(task);
  if (
    toolName === "internal_search" ||
    toolName === "web_search" ||
    toolName === "websearch" ||
    toolName === "search"
  ) {
    return false;
  }

  // Agent 派发结果：右侧不渲染 JSON 观察值，禁止点开空白面板。
  if (isSubAgentParentTask(task as CHAT.Task)) {
    return true;
  }

  const toolResultText = resolveTaskToolResultText(task);
  // 无文本、或纯 JSON 结构化出参：前端不渲染，禁止打开空白面板
  if (!toolResultText.trim()) {
    return true;
  }
  return isValidJSON(toolResultText);
}

/**
 * 时间线点击是否允许打开右侧工作区。
 * plan 等特殊类型由调用方单独处理。
 */
export function canOpenTaskWorkspacePanel(
  task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>
) {
  if (!task) {
    return false;
  }
  if (!isWorkspaceRenderableTask(task)) {
    return false;
  }
  return !isStructuredDataOnlyTask(task);
}

export function shouldRefreshWorkspaceTask(eventData?: MESSAGE.EventData) {
  if (!eventData) {
    return false;
  }

  // 最终总结流和思考流不属于右侧工作区内容，不要触发工作区跟随刷新。
  if (eventData.messageType === "plan_thought") {
    return false;
  }

  if (
    eventData.messageType === "task" &&
    ["agent_stream", "tool_thought"].includes(
      eventData.resultMap?.messageType || ""
    )
  ) {
    return false;
  }

  const innerType = eventData.resultMap?.messageType || eventData.messageType;
  // 事件数据不是完整 CHAT.Task：构造一次伪任务，供下面各判定函数复用。
  const pseudoTask = {
    messageType: innerType,
    resultMap: eventData.resultMap,
    artifactRefs: eventData.artifactRefs,
  } as unknown as CHAT.Task;

  if (isFileListOnlyTask(pseudoTask)) {
    return false;
  }

  if (innerType && WORKSPACE_HIDDEN_MESSAGE_TYPES.has(innerType)) {
    return false;
  }

  if (innerType === "tool_call") {
    return (
      isRunSqlPanelWorthy(pseudoTask) ||
      (isCanvasPublishPreviewTask(pseudoTask) && hasWorkspaceArtifacts(pseudoTask))
    );
  }

  if (innerType === "tool_result") {
    return (
      isRunSqlPanelWorthy(pseudoTask) ||
      hasWorkspaceArtifacts(pseudoTask)
    );
  }

  if (innerType && WORKSPACE_ATTENTION_MESSAGE_TYPES.has(innerType)) {
    return true;
  }

  // plan 本身不自动抢工作区焦点（左侧 PlanSection 已承接）。
  if (eventData.messageType === "plan" || innerType === "plan") {
    return false;
  }

  return isWorkspaceAttentionTask(pseudoTask);
}

const FORCE_TIMELINE_FLUSH_TYPES = new Set([
  "ask_user_question",
  "desktop_control",
  "plan_approval",
  "tool_thought",
  "llm_reasoning",
  "tool_call",
  "tool_result",
  "subagent_progress",
  "context_usage",
  "llm_retry",
]);

/**
 * 正常流与重连流共用的时间线强制刷新判定。
 *
 * 只保留“会让可见过程树发生变化”的事件；终态始终刷新。
 */
export function shouldForceTimelineFlush(
  eventData: MESSAGE.EventData | undefined,
  finished = false
): boolean {
  if (finished) {
    return true;
  }
  if (!eventData) {
    return false;
  }
  const outerType = String(eventData.messageType || "");
  const innerType = String(eventData.resultMap?.messageType || "");
  return (
    FORCE_TIMELINE_FLUSH_TYPES.has(outerType) ||
    FORCE_TIMELINE_FLUSH_TYPES.has(innerType)
  );
}

export function getLatestRenderableTask(chat: CHAT.ChatItem): CHAT.Task | undefined {
  if (chat.timelineProjected) {
    const groups = chat.tasks || [];
    for (let groupIndex = groups.length - 1; groupIndex >= 0; groupIndex -= 1) {
      const group = groups[groupIndex] || [];
      for (let taskIndex = group.length - 1; taskIndex >= 0; taskIndex -= 1) {
        const container = group[taskIndex] as CHAT.Task | undefined;
        const children = (container?.children || []) as CHAT.Task[];
        for (let childIndex = children.length - 1; childIndex >= 0; childIndex -= 1) {
          const child = children[childIndex];
          if (isWorkspaceAttentionTask(child)) {
            return child;
          }
        }
        if (container && isWorkspaceAttentionTask(container)) {
          return container;
        }
      }
    }
    return undefined;
  }
  const groups = chat.multiAgent?.tasks || [];
  for (let groupIndex = groups.length - 1; groupIndex >= 0; groupIndex -= 1) {
    const group = groups[groupIndex] || [];
    for (let taskIndex = group.length - 1; taskIndex >= 0; taskIndex -= 1) {
      const task = group[taskIndex] as CHAT.Task | undefined;
      if (!isWorkspaceAttentionTask(task)) {
        continue;
      }
      return task;
    }
  }
  return undefined;
}

export function cloneWorkspaceTask(task: CHAT.Task): CHAT.Task {
  return {
    ...task,
    resultMap: task.resultMap ? { ...task.resultMap } : task.resultMap,
  } as CHAT.Task;
}

export function resolveActionPanelVisibility(params: { taskList: CHAT.Task[] }) {
  // 右侧工作区只在有值得观看的产物时自动展开；plan 单独出现时保持单栏。
  return params.taskList.some((task) => isWorkspaceAttentionTask(task));
}

export function resolveLatestRunState(
  chat?: Pick<CHAT.ChatItem, "metrics" | "finishedAt">
): ActiveRunState | undefined {
  if (!chat) {
    return undefined;
  }

  return {
    status: chat.metrics?.status,
    finishedAt: chat.finishedAt,
  };
}

export function isTimelineToolActive(tool?: CHAT.Task) {
  if (!tool) {
    return false;
  }
  if (isFileListOnlyTask(tool)) {
    return false;
  }
  const topLevel = tool as unknown as Record<string, unknown>;
  const subAgentPhase =
    resolveTaskResultMap(tool).subAgentPhase
    || topLevel.subAgentPhase
    || topLevel.phase
    || "";
  if (isTerminalSubAgentPhase(subAgentPhase)) {
    // subagent_end 后即使父 run 仍在 loading，也不允许卡片/步骤组继续扫光。
    return false;
  }
  // 终答/总结类永不作为“进行中”闪动
  if (
    tool.messageType === "task_summary" ||
    tool.messageType === "result" ||
    tool.messageType === "session_tasks"
  ) {
    return false;
  }
  const settled = isTaskToolSettled(tool);
  if (
    tool.messageType === "ask_user_question" ||
    tool.messageType === "desktop_control" ||
    tool.messageType === "plan_approval"
  ) {
    return !settled;
  }
  if (tool.messageType === "tool_thought") {
    return !settled;
  }
  if (tool.messageType === "llm_reasoning" || tool.messageType === "plan_thought") {
    return !settled;
  }
  if (tool.messageType === "tool_call") {
    return !settled;
  }
  if (tool.messageType === "deep_search") {
    const resultMap = resolveTaskResultMap(tool);
    const stage = resolveDeepSearchStage(resultMap.messageType);
    if (stage === "report") {
      return !isTaskFinal(tool);
    }
    if (stage === "extend") {
      return !isTaskFinal(tool);
    }
    if (resultMap.chapterStreaming) {
      return true;
    }
    if (stage === "chapter_summary") {
      return false;
    }
    return !resolveChapterSummary(resultMap);
  }
  return !settled;
}

function collectTimelineTools(chat?: CHAT.ChatItem): CHAT.Task[] {
  if (!chat) {
    return [];
  }
  const isUiTask = (task: { messageType?: string }) =>
    task.messageType !== "plan_mode_entered" && !isFileListOnlyTask(task as CHAT.Task);
  const fromRendered = (chat.tasks || []).flatMap((group) =>
    (group || [])
      .flatMap((container) => container.children || [])
      .filter(isUiTask)
  );
  if (fromRendered.length) {
    return fromRendered;
  }
  return (chat.multiAgent?.tasks || [])
    .flatMap((group) => group || [])
    .filter(isUiTask) as CHAT.Task[];
}

function resolveWorkspaceTitle(task?: CHAT.Task) {
  if (!task) {
    return undefined;
  }
  try {
    const action = buildAction(task);
    const label = [action.action, action.name].filter(Boolean).join(" · ");
    return label || task.messageType;
  } catch {
    return task.messageType;
  }
}

const PHASE_HINTS: Record<RunPhase, string> = {
  idle: "",
  queued: "正在理解问题…",
  thinking: "正在梳理思路…",
  planning: "正在制定计划…",
  working: "正在推进任务…",
  crafting: "正在整理产出…",
  settling: "正在汇总结果…",
  failed: "本轮未能完成",
  stopped: "已停止",
};

export function resolveRunPhaseHint(
  phase: RunPhase,
  options?: { isClusterMode?: boolean; workspaceTitle?: string }
) {
  if (phase === "queued" && options?.isClusterMode) {
    return "正在制定计划…";
  }
  // 有具体产物标题时，crafting / working 都直接显示标题（两者的文案来源相同）
  if (
    (phase === "crafting" || phase === "working") &&
    options?.workspaceTitle
  ) {
    return options.workspaceTitle;
  }
  return PHASE_HINTS[phase];
}

export function resolveRunPresence(params: {
  loading: boolean;
  chat?: CHAT.ChatItem;
  isClusterMode?: boolean;
  plan?: CHAT.Plan;
  taskList?: CHAT.Task[];
}): RunPresence {
  const { loading, chat, isClusterMode, plan, taskList } = params;
  const status = String(chat?.metrics?.status || "").toUpperCase();
  const attentionTask =
    (taskList || []).find((task) => isWorkspaceAttentionTask(task) && isTimelineToolActive(task)) ||
    (chat ? getLatestRenderableTask(chat) : undefined);
  const workspaceTitle = resolveWorkspaceTitle(attentionTask);

  if (status === "FAILED") {
    return {
      phase: "failed",
      hint: chat?.tip || PHASE_HINTS.failed,
      attention: "timeline",
    };
  }

  if (status === "STOPPED" || chat?.forceStop) {
    return {
      phase: "stopped",
      hint: PHASE_HINTS.stopped,
      attention: "timeline",
    };
  }

  if (status === "WAITING_INPUT" || hasPendingAskUserQuestion(chat)) {
    return {
      phase: "idle",
      hint: WAITING_USER_HELP_HINT,
      attention: "workspace",
      workspaceTitle: attentionTask ? workspaceTitle : undefined,
    };
  }

  if (!loading) {
    return {
      phase: "idle",
      hint: "",
      attention: "composer",
      workspaceTitle: attentionTask ? workspaceTitle : undefined,
    };
  }

  const tools = collectTimelineTools(chat);
  const hasThought = Boolean(
    chat?.thought?.trim() ||
      chat?.multiAgent?.plan_thought?.trim()
  );
  const hasPlan = Boolean(plan || chat?.plan || chat?.multiAgent?.plan);
  const hasActiveTool = tools.some((tool) => isTimelineToolActive(tool));
  const hasCrafting = tools.some(
    (tool) =>
      CRAFTING_MESSAGE_TYPES.has(tool.messageType || "") ||
      isWorkspaceAttentionTask(tool)
  );
  const conclusionStreaming =
    (hasConclusionContent(chat?.conclusion)
      && chat?.conclusion?.messageType === "agent_stream") ||
    (hasConclusionContent(chat?.conclusion) && !isTaskFinal(chat?.conclusion));

  let phase: RunPhase = "queued";
  if (conclusionStreaming || (hasConclusionContent(chat?.conclusion) && loading)) {
    phase = "settling";
  } else if (
    attentionTask &&
    CRAFTING_MESSAGE_TYPES.has(attentionTask.messageType || "")
  ) {
    phase = "crafting";
  } else if (hasCrafting && hasActiveTool) {
    phase = "crafting";
  } else if (hasActiveTool || tools.length > 0) {
    phase = "working";
  } else if (hasPlan && isClusterMode) {
    phase = "planning";
  } else if (hasThought) {
    phase = "thinking";
  }
  // isClusterMode 首包前保持 queued，文案走“制定计划”（即 phase 的初值）

  // crafting 且能定位到产物时指向工作区，其余阶段一律看时间线
  const attention: RunAttention =
    phase === "crafting" && attentionTask ? "workspace" : "timeline";

  return {
    phase,
    hint: resolveRunPhaseHint(phase, {
      isClusterMode,
      workspaceTitle,
    }),
    attention,
    workspaceTitle,
  };
}

export function resolveWorkspaceCaption(task?: CHAT.Task, loading?: boolean) {
  if (!task) {
    return undefined;
  }
  const title = resolveWorkspaceTitle(task);
  if (!title) {
    return undefined;
  }
  if (loading && isTimelineToolActive(task)) {
    return `正在产出：${title}`;
  }
  return title;
}

/** AskUserQuestion 挂起：顶栏 / tip 文案 */
export const WAITING_USER_HELP_HINT = "需要你的帮助";

type HitlTaskNode = {
  messageType?: string;
  resultMap?: unknown;
  finish?: boolean;
  isFinal?: boolean;
  children?: HitlTaskNode[];
};

function readAskUserStatus(tool?: HitlTaskNode): string {
  if (!tool) {
    return "";
  }
  const resultMap = (tool.resultMap || {}) as Record<string, unknown>;
  const nested = (resultMap.resultMap || resultMap) as Record<string, unknown>;
  return String(nested.status || resultMap.status || "").trim().toLowerCase();
}

/** SSE 帧是否为 AskUserQuestion / ExitPlanMode 让步卡片 */
export function isHitlYieldEvent(eventData?: MESSAGE.EventData | null): boolean {
  const type = eventData?.messageType;
  const nestedType = eventData?.resultMap?.messageType;
  return (
    type === "ask_user_question" ||
    type === "desktop_control" ||
    type === "plan_approval" ||
    nestedType === "ask_user_question" ||
    nestedType === "desktop_control" ||
    nestedType === "plan_approval"
  );
}

/** 会话是否仍有未决 HITL（AskUserQuestion / PlanApproval） */
export function hasPendingAskUserQuestion(chat?: CHAT.ChatItem | null): boolean {
  if (!chat) {
    return false;
  }
  const runStatus = String(chat.metrics?.status || "").toUpperCase();
  // 续跑中 / 已成功时不再因历史 WAITING 标记误判
  if (runStatus === "WAITING_INPUT") {
    return true;
  }
  const groups = [
    ...(chat.multiAgent?.tasks || []),
    ...(chat.tasks || []),
  ];
  const hasPendingCard = (tool?: HitlTaskNode): boolean => {
    if (!tool) {
      return false;
    }
    if (
      tool.messageType === "ask_user_question" ||
      tool.messageType === "desktop_control" ||
      tool.messageType === "plan_approval"
    ) {
      const status = readAskUserStatus(tool);
      if (status === "pending") {
        return true;
      }
      if (!status) {
        // 缺 status：已 finish/isFinal 视为已决，避免续跑收尾后误判回 WAITING
        const resultMap = (tool.resultMap || {}) as Record<string, unknown>;
        const nested = (resultMap.resultMap || resultMap) as Record<string, unknown>;
        const settled = Boolean(
          tool.finish ||
            tool.isFinal ||
            resultMap.isFinal === true ||
            nested.isFinal === true
        );
        if (!settled) {
          return true;
        }
      }
    }
    return Boolean(tool.children?.some((child) => hasPendingCard(child)));
  };

  for (const group of groups) {
    for (const tool of group || []) {
      if (hasPendingCard(tool)) {
        return true;
      }
    }
  }
  return false;
}

export type LiveObservation = {
  conversationId: string;
  aborted: boolean;
};

export type ObservationPlan = {
  abortConversationIds: string[];
  followRequestId: string | null;
  clearDisconnectTip: boolean;
};

/**
 * 切到某个会话时该拆哪些观察流、要不要 follow。
 * 健康连接（未 abort 且不是断线提示）不重挂；等人回答也不跟。
 */
export function planSessionObservation(input: {
  conversationId: string;
  chats: CHAT.ChatItem[];
  live: LiveObservation[];
  disconnectTip: string;
}): ObservationPlan {
  const abortOthers = input.live
    .filter((entry) => entry.conversationId !== input.conversationId)
    .map((entry) => entry.conversationId);
  const idle: ObservationPlan = {
    abortConversationIds: abortOthers,
    followRequestId: null,
    clearDisconnectTip: false,
  };

  const chats = input.chats || [];
  let target: CHAT.ChatItem | undefined;
  for (let index = chats.length - 1; index >= 0; index -= 1) {
    const chat = chats[index];
    if (!chat) {
      continue;
    }
    const status = String(chat.metrics?.status || "").toUpperCase();
    if (status === "WAITING_INPUT" || hasPendingAskUserQuestion(chat)) {
      return idle;
    }
    const requestId = String(chat.requestId || "").trim();
    if (!requestId) {
      continue;
    }
    if (
      isChatItemFollowable(chat) ||
      status === "RUNNING" ||
      chat.tip === input.disconnectTip
    ) {
      target = chat;
      break;
    }
  }

  if (!target?.requestId) {
    return idle;
  }

  const currentLive = input.live.find(
    (entry) => entry.conversationId === input.conversationId
  );
  if (
    currentLive &&
    currentLive.aborted === false &&
    target.tip !== input.disconnectTip
  ) {
    return idle;
  }

  return {
    abortConversationIds: currentLive
      ? [...abortOthers, input.conversationId]
      : abortOthers,
    followRequestId: String(target.requestId),
    clearDisconnectTip: target.tip === input.disconnectTip,
  };
}

/**
 * follow 流收口时是否应停掉前台 loading。
 *
 * 收口路径在 await 之前就已经 unbind，此时 `activeRequestId` 为空是正常终态，
 * 不能据此跳过停转圈，否则 UI 会永久停在「正在推进任务…」。
 * 真正要排除的只有两种状态：用户已切走会话，或同会话已有更新的 run 接管。
 */
export function shouldStopForegroundLoading(input: {
  foregroundConversationId: string;
  conversationId: string;
  activeRequestId: string | null;
  requestId: string;
}): boolean {
  if (input.foregroundConversationId !== input.conversationId) {
    return false;
  }
  return input.activeRequestId === null || input.activeRequestId === input.requestId;
}

/**
 * 把指定 HITL 卡片在本地标成终态，让 UI 立刻退出等待态。
 *
 * 后端确认由 resume / 后续帧负责，这里只做即时反馈。三个 mark 函数
 * （ask_user_question / plan_approval / desktop_control）原本是三份
 * 逐字相同的代码，只有 messageType、ID 字段名、终态 status 和额外
 * 字段不同，统一走这里。
 *
 * 卡片 ID 可能出现在内层 resultMap、外层 resultMap 或 tool 顶层，
 * 所以按 idField 从内往外取。
 */
function markHITLCardsSettled(
  chat: CHAT.ChatItem,
  options: {
    messageType: string;
    /** 卡片 ID 在 resultMap / 嵌套 resultMap 里的字段名 */
    idField: string;
    /** 传入时只标记该 ID 的卡片，否则标记全部同类卡片 */
    id?: string;
    /** 终态 status：answered / decided / completed */
    status: string;
    /** 额外写进 resultMap 与嵌套 resultMap 的字段（answers / approved） */
    extra?: Record<string, unknown>;
  }
): CHAT.ChatItem {
  const tasks = (chat.multiAgent?.tasks || []).map((group) =>
    (group || []).map((tool) => {
      if (tool?.messageType !== options.messageType) {
        return tool;
      }
      const prevMap = (tool.resultMap || {}) as Record<string, unknown>;
      const nestedMap = (prevMap.resultMap as Record<string, unknown> | undefined) || {};
      const currentId = String(
        nestedMap[options.idField] ||
          prevMap[options.idField] ||
          tool.messageId ||
          ""
      );
      // 三个函数的守卫语义一致：卡片自身取不到 ID 时 currentId 为 ""，
      // `"" !== id` 成立，一律跳过。plan_approval 原代码少了
      // `currentId &&` 那一项，但走到这里结果相同，故不做分支。
      if (options.id && currentId !== options.id) {
        return tool;
      }
      const nested = {
        ...nestedMap,
        status: options.status,
        ...(options.extra || {}),
      };
      return {
        ...tool,
        finish: true,
        isFinal: true,
        resultMap: {
          ...prevMap,
          status: options.status,
          isFinal: true,
          ...(options.extra || {}),
          resultMap: nested,
        },
      } as CHAT.Task;
    })
  );
  return {
    ...chat,
    multiAgent: {
      ...(chat.multiAgent || { tasks: [] }),
      tasks: tasks as unknown as MESSAGE.Task[][],
    },
  };
}

export function markDesktopControlCompleted(
  chat: CHAT.ChatItem,
  controlId?: string
): CHAT.ChatItem {
  return markHITLCardsSettled(chat, {
    messageType: "desktop_control",
    idField: "controlId",
    id: controlId,
    status: "completed",
  });
}

/** 用户已提交答案后，把本地卡片标成 answered，避免 UI 仍停在等待态 */
export function markAskUserQuestionsAnswered(
  chat: CHAT.ChatItem,
  questionId?: string,
  answers?: Record<string, string>
): CHAT.ChatItem {
  return markHITLCardsSettled(chat, {
    messageType: "ask_user_question",
    idField: "questionId",
    id: questionId,
    status: "answered",
    ...(answers ? { extra: { answers } } : {}),
  });
}

/** 用户已提交计划审批后，把本地卡片标成 decided */
export function markPlanApprovalsDecided(
  chat: CHAT.ChatItem,
  approvalId?: string,
  // 与 ask_user / desktop_control 共用 markDecided 四参签名；计划审批没有 answers 输入。
  _answers?: Record<string, string>,
  approved?: boolean
): CHAT.ChatItem {
  return markHITLCardsSettled(chat, {
    messageType: "plan_approval",
    idField: "approvalId",
    id: approvalId,
    status: "decided",
    ...(typeof approved === "boolean" ? { extra: { approved } } : {}),
  });
}

/** 进入等待用户输入终态：不 loading、无停止、tip=需要你的帮助 */
export function applyWaitingUserInputState(chat: CHAT.ChatItem): CHAT.ChatItem {
  return {
    ...chat,
    loading: false,
    tip: WAITING_USER_HELP_HINT,
    metrics: {
      ...(chat.metrics || {}),
      status: "WAITING_INPUT",
    },
  };
}
