import {
  getPrimaryTaskFile,
  getPrimaryTaskFileName,
} from "@/utils/taskArtifacts";
import {
  formatDeepSearchQueryText,
  resolveDeepSearchActionText,
  resolveDeepSearchStage,
} from "@/utils/deepSearch";
import { parseEventData } from "@/utils/sseParsers";
import {
  resolveTaskToolResult,
  resolveTaskResultMap,
  TERMINAL_TOOL_STATUSES,
  toolStatusRank,
  resolveToolCallActionText,
  resolveToolCallArgumentsText,
  resolveToolCallInput,
  resolveToolCallTargetName,
} from "./chat/toolCalls";
import {
  AGENT_DISPATCH_TOOL_NAME,
  buildSubAgentAction,
  isSubAgentParentTask,
  resolveParentToolUseId,
} from "./chat/subagent";
type NestedTaskResultMap = MESSAGE.ResultMap & {
  resultMap?: MESSAGE.ResultMap;
};

function toNestedResultMap(resultMap?: MESSAGE.ResultMap): NestedTaskResultMap {
  return (resultMap || {}) as NestedTaskResultMap;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

export function normalizeEventData(eventData: unknown): MESSAGE.EventData | undefined {
  try {
    return parseEventData(eventData);
  } catch (error) {
    console.warn("忽略无法识别的 SSE eventData", error);
    return undefined;
  }
}

/**
 * 实时 SSE 的文件类事件会把 artifactRefs 放在 eventData 顶层，
 * 这里统一折叠进任务对象，保证工作区始终走同一套取文件逻辑。
 */
export function buildTaskFromEventData(eventData: MESSAGE.EventData): MESSAGE.Task {
  const artifactRefs = Array.isArray(eventData.artifactRefs)
    ? [...eventData.artifactRefs]
    : undefined;

  const task = {
    taskId: eventData.taskId,
    ...(artifactRefs?.length ? { artifactRefs } : {}),
    ...eventData.resultMap,
    ...(eventData.timing ? { timing: eventData.timing } : {}),
  } as MESSAGE.Task;
  const toolResult = resolveTaskToolResult(task);
  if (toolResult && !task.toolResult) {
    task.toolResult = toolResult as MESSAGE.ToolResult;
  }
  const resultMap = resolveTaskResultMap(task);
  if (resultMap.status && !task.resultMap?.status) {
    task.resultMap = {
      ...(task.resultMap || {}),
      status: String(resultMap.status),
      ...(resultMap.errorMsg && !task.resultMap?.errorMsg
        ? { errorMsg: String(resultMap.errorMsg) }
        : {}),
    } as MESSAGE.ResultMap;
  }
  return task;
}

function mergeTaskTiming(
  previous?: MESSAGE.ReplayTiming,
  next?: MESSAGE.ReplayTiming
) {
  if (!previous && !next) {
    return undefined;
  }
  return {
    ...(previous || {}),
    ...(next || {}),
  };
}


/**
 * deep_search 的 search/report 可能复用同一个 messageId，
 * 工作区同步时优先使用前端派生的 render id，避免不同卡片互相串位。
 */
export function getStableTaskIdentity(
  task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>
) {
  if (!task) {
    return "";
  }

  return (
    task.id ||
    task.messageId ||
    task.taskId ||
    ""
  );
}

/**
 * 查找工具在指定任务中的索引
 * @param tasks 任务数组
 * @param taskIndex 任务索引
 * @param messageId 消息ID
 * @returns 工具索引，如果未找到则返回-1
 */

/**
 * 根据消息类型处理任务消息
 * @param eventData 事件数据
 * @param currentChat 当前聊天对象
 * @param taskIndex 任务索引
 */

/**
 * 助手过程文 / 总结一旦开始渲染，立刻收口仍在流式中的原生思考。
 * 对齐 deep_search 进入 report 后不再拖着前置阶段慢播的体验：
 * 已有思考全文马上定格展示，后续迟到的 reasoning 增量只补字、不重开流式态。
 */

/**
 * 待挂载的子代理事件回灌：progress 与 lifecycle 共用同一 pending 桶，
 * 按帧自身的 messageType 分流，避免 lifecycle 帧被当成进度心跳写进 progressLines。
 */

/**
 * 将 subagent_progress 挂到父 Agent 工具卡（按 parentToolUseId），不插入新时间线条目。
 */

/** 父链路字段兼容 parentToolCallId（Phase 3 摘要帧）与 parentToolUseId（旧子帧）。 */


/**
 * 父流里的 subagent_start / subagent_end 自包含摘要帧。
 * 只更新父 Agent 卡的事实字段（childSessionId / phase / summary），不进时间线、
 * 不产生新卡片——否则父时间线会多出两张空卡。
 */



function toLlmRoundKey(raw: unknown): number | undefined {
  if (raw === null || raw === undefined || raw === "") {
    return undefined;
  }
  const value = Number(raw);
  return Number.isFinite(value) ? value : undefined;
}

/** 读取行事件所属的模型轮次；缺失时返回 undefined，交由到达顺序兜底。 */
function readLlmRoundKey(
  task?: Partial<CHAT.Task> | Partial<MESSAGE.Task>
): number | undefined {
  if (!task) {
    return undefined;
  }
  const record = task as Record<string, unknown>;
  const resultMap = (record.resultMap || {}) as Record<string, unknown>;
  const nested = (resultMap.resultMap || {}) as Record<string, unknown>;
  return toLlmRoundKey(
    resultMap.llmInvocationId ??
      nested.llmInvocationId ??
      record.llmInvocationId
  );
}

/**
 * 正文封口位置：同一轮里正文永远排在本轮第一张工具卡之前，后续轮排在前面所有轮之后。
 * 只看轮次、不看到达顺序，因此工具帧先到、重复投递、断线重放都不会改变结果。
 * 没有轮次的行（子 Agent 透传、旧数据）不参与定位，保持原有相对顺序。
 */
function findRoundInsertIndex(
  group: MESSAGE.Task[],
  roundKey?: number
): number {
  if (roundKey === undefined) {
    return group.length;
  }
  let insertAt = group.length;
  for (let index = 0; index < group.length; index += 1) {
    const item = group[index];
    // 子 Agent 透传行跟随父卡，不参与父会话的轮次排序。
    if (resolveParentToolUseId(item)) {
      continue;
    }
    const itemKey = readLlmRoundKey(item);
    if (itemKey === undefined) continue;
    if (itemKey > roundKey) {
      insertAt = index;
      break;
    }
    // 同一轮里正文必须排在本轮第一张工具卡之前；但如果前面已经有同轮正文
    // （重试 / 重复投递产生不同 messageId），后来的正文要排在它后面，
    // 否则两段文字的顺序会被反转。
    if (itemKey === roundKey && item.messageType !== "agent_stream") {
      insertAt = index;
      break;
    }
  }
  return insertAt;
}

/**
 * 同一段正文的身份判定。
 *
 * 实时会话流用 provider messageId，canonical 回放用 `react:<round>`；同一个模型
 * 轮次在两条链路里会得到不同 messageId。只按 messageId 去重会让同一段正文在
 * “账本壳 + 实时流”混用时封口两次。轮次相同且正文完全一致时视为同一条。
 * 同一轮确实可能产生两段不同正文，因此正文不同不能合并。
 */

/**
 * 兜底锚点：没有轮次信息的旧数据/旧版本后端，仍按“开段时组内已有几张卡”归位。
 * 带 llmInvocationId 的行不读它，走 {@link findRoundInsertIndex}。
 */
/**
 * 处理总结阶段的流式增量文本（agent_stream）。
 * 多智能体模式下先写入临时 conclusion，等待最终 result 覆盖。
 */

/**
 * 根 result 到达时的结论收口（ZCode 行模型：终稿不覆盖）。
 *
 * 结论区已有一段流式正文（agent_stream）时，正文以流式到达的为准 —— result 只把
 * fileList/artifactRefs 等元数据合并进 resultMap 并置终态，**不替换正文**；
 * 没有流式段（非流式请求 / 中间轮清空后未再开段）才用 result 建结论兜底。
 *
 * @returns true = 已合并进现有结论；false = 调用方需走原 buildTaskFromEventData 赋值。
 */
/** 结论区是否已有一段可用的流式正文（行模型的判定条件）。 */
function isStreamedConclusion(
  conclusion: CHAT.Task | undefined
): conclusion is CHAT.Task {
  return Boolean(
    conclusion &&
      conclusion.messageType === "agent_stream" &&
      typeof conclusion.result === "string" &&
      conclusion.result.trim()
  );
}

/**
 * 把 result 侧的元数据合并进流式正文段（正文不动）。
 *
 * buildTaskFromEventData 会把 resultMap 平铺到 task 顶层，这里精确挑选文件/产物字段，
 * 避免把 taskId / messageId 等标识覆盖掉流式段自己的。
 */
function mergeResultMetadataIntoStreamed(
  streamed: CHAT.Task,
  meta: Record<string, unknown>
) {
  streamed.isFinal = true;
  streamed.finish = true;
  streamed.resultMap = {
    ...(streamed.resultMap || {}),
    ...(Array.isArray(meta.fileList) ? { fileList: meta.fileList } : {}),
    ...(Array.isArray(meta.artifactRefs) ? { artifactRefs: meta.artifactRefs } : {}),
    ...(meta.artifactKeys !== undefined ? { artifactKeys: meta.artifactKeys } : {}),
    // 正文以流式段为准；文件/产物等元数据以 result 为准
    taskSummary: streamed.result,
  };
}

export function settleRootResultConclusion(
  currentChat: CHAT.ChatItem,
  eventData: MESSAGE.EventData
): boolean {
  const streamed = currentChat.conclusion;
  if (!isStreamedConclusion(streamed)) {
    return false;
  }
  const built = buildTaskFromEventData(eventData) as CHAT.Task;
  const meta = {
    ...(built as unknown as Record<string, unknown>),
    // 实时 SSE 的 artifactRefs 也可能只挂在 eventData 顶层
    ...((eventData as unknown as Record<string, unknown>).artifactRefs
      ? { artifactRefs: (eventData as unknown as Record<string, unknown>).artifactRefs }
      : {}),
  };
  mergeResultMetadataIntoStreamed(streamed, meta);
  return true;
}

/**
 * 按稳定业务身份查找任务组。
 *
 * `taskId` 是运行时随机值：实时流与账本回放对同一逻辑调用会给出不同
 * `taskId`。如果只用 `taskId` 分组，同一 `toolCallId` 的 tool_call 与
 * tool_result 会落到两个组，最终渲染成两张卡。
 */

/**
 * 查找任务在任务数组中的索引。
 *
 * 先按稳定业务身份跨组匹配，再退回随机 `taskId`。`taskId` 只能作为弱提示，
 * 不能成为同一逻辑卡片的唯一分组键。
 */

/**
 * 处理工具思考消息
 * @param eventData 事件数据
 * @param currentChat 当前聊天项
 * @param taskIndex 任务索引
 * @param toolIndex 工具索引
 */

/** 模型瞬态失败重试：只更新 tip，不进任务列表 */

/** 原生 CoT：只写 llm_reasoning，不与 tool_thought 混用 */


/**
 * 创建新任务对象
 * @param taskId 任务ID
 * @param resultMap 结果映射
 * @returns 新任务对象
 */

/**
 * 更新工具思考内容
 * @param tool 工具对象
 * @param newThought 新的思考内容
 * @param isFinal 是否为最终结果
 */

/**
 * 处理内容消息
 * @param eventData 事件数据
 * @param currentChat 当前聊天
 * @param taskIndex 任务索引
 * @param toolIndex 工具索引
 */

/**
 * 初始化结果映射
 * @param originalResultMap 原始结果映射
 * @returns 初始化后的结果映射
 */
export function initializeResultMap(originalResultMap: unknown) {
  const nextResultMap = isRecord(originalResultMap)
    ? (originalResultMap as MESSAGE.ResultMap)
    : {};
  return {
    ...nextResultMap,
    codeOutput: nextResultMap.codeOutput || nextResultMap.data || '',
    fileInfo: nextResultMap.fileInfo || [],
  };
}

/**
 * 处理深度搜索消息
 * @param eventData 事件数据
 * @param currentChat 当前聊天
 * @param taskIndex 任务索引
 * @param toolIndex 工具索引
 */




/**
 * 将 chapter_summary 合并进同一 messageId 的非 report deep_search 工具。
 * 返回 true 表示已处理，调用方无需再走通用更新路径。
 */

/**
 * tool_call 需要立即在左侧时间线和右侧工作区可见，
 * 同一 messageId 的后续终态包则应原位覆盖，避免重复插入占位卡片。
 */


/**
 * tool_call_delta → 统一成 tool_call 卡片语义，并标记 argsStreaming。
 * 实时 SSE 经 AgentSessionPrinter 把真实载荷放在 resultMap.resultMap；
 * 这里提升 toolName/input/toolCallId，让 live 与 history 共用同一套父卡识别。
 */

/**
 * 合并流式/执行态 tool_call(_delta)：
 * - 保留更长的 argumentsRaw/argumentsText
 * - 状态按 streaming→running→success 升级
 * - argsStreaming 与 status 解耦：delta 期间 true，running 后仍可短暂保留已生成的完整 args 展示
 */
export function mergeToolCallStreamingTask(
  previous: MESSAGE.Task,
  next: MESSAGE.Task
): MESSAGE.Task {
  const prevMap = (previous.resultMap || {}) as MESSAGE.ResultMap;
  const nextMap = (next.resultMap || {}) as MESSAGE.ResultMap;
  const prevNested = toNestedResultMap(prevMap.resultMap);
  const nextNested = toNestedResultMap(nextMap.resultMap);

  const prevArgs =
    resolveToolCallArgumentsText(prevMap) ||
    resolveToolCallArgumentsText(prevNested as MESSAGE.ResultMap);
  const nextArgs =
    resolveToolCallArgumentsText(nextMap) ||
    resolveToolCallArgumentsText(nextNested as MESSAGE.ResultMap);
  const mergedArgs =
    nextArgs.length >= prevArgs.length ? nextArgs : prevArgs || nextArgs;

  const prevStatus = String(prevMap.status || prevNested.status || "");
  const nextStatus = String(nextMap.status || nextNested.status || "");
  const mergedStatus =
    toolStatusRank(nextStatus) >= toolStatusRank(prevStatus)
      ? nextStatus || prevStatus
      : prevStatus;
  const mergedStatusKey = mergedStatus.toLowerCase();

  const nextMessageType = String(
    next.messageType || nextMap.messageType || nextNested.messageType || ""
  ).toLowerCase();
  const prevArgsStreaming =
    prevMap.argsStreaming === true ||
    (prevNested as { argsStreaming?: boolean }).argsStreaming === true;
  const nextArgsStreamingExplicit =
    nextMap.argsStreaming === true ||
    (nextNested as { argsStreaming?: boolean }).argsStreaming === true;
  const nextArgsStreamingFalse =
    nextMap.argsStreaming === false ||
    (nextNested as { argsStreaming?: boolean }).argsStreaming === false;
  // delta 事件或显式 true → 参数仍在涨；终态 isFinal / 显式 false → 停
  let mergedArgsStreaming = false;
  if (nextArgsStreamingFalse || Boolean(nextMap.isFinal) || Boolean(next.isFinal)) {
    mergedArgsStreaming = false;
  } else if (
    nextMessageType === "tool_call_delta" ||
    nextArgsStreamingExplicit ||
    mergedStatusKey === "streaming" ||
    mergedStatusKey === "preparing"
  ) {
    mergedArgsStreaming = true;
  } else if (prevArgsStreaming && mergedStatusKey === "running") {
    // running 刚到：参数已完整，停止逐字，但仍保留完整 args 文本供展示
    mergedArgsStreaming = false;
  } else {
    mergedArgsStreaming = prevArgsStreaming;
  }

  const mergedResultMap: MESSAGE.ResultMap = {
    ...prevMap,
    ...nextMap,
    // 卡片语义统一为 tool_call，避免 delta 类型把渲染分流打乱
    messageType: "tool_call",
    status: mergedStatus || nextMap.status || prevMap.status,
    toolName: nextMap.toolName || prevMap.toolName,
    toolCallId: nextMap.toolCallId || prevMap.toolCallId,
    streamToolKey:
      (nextMap as { streamToolKey?: string }).streamToolKey ||
      (prevMap as { streamToolKey?: string }).streamToolKey,
    toolItemId:
      (nextMap as { toolItemId?: string }).toolItemId ||
      (prevMap as { toolItemId?: string }).toolItemId,
    argumentsText: mergedArgs || nextMap.argumentsText || prevMap.argumentsText,
    argumentsRaw:
      mergedArgs ||
      nextMap.argumentsRaw ||
      prevMap.argumentsRaw ||
      nextMap.argumentsText ||
      prevMap.argumentsText,
    argsStreaming: mergedArgsStreaming,
    truncated: Boolean(nextMap.truncated || prevMap.truncated),
    input: nextMap.input ?? prevMap.input,
    summary: nextMap.summary || prevMap.summary,
    isFinal: Boolean(nextMap.isFinal || prevMap.isFinal),
    errorMsg: nextMap.errorMsg || prevMap.errorMsg,
    fileInfo: nextMap.fileInfo || prevMap.fileInfo,
    previewUrl: nextMap.previewUrl || prevMap.previewUrl,
    downloadUrl: nextMap.downloadUrl || prevMap.downloadUrl,
    primaryFileName: nextMap.primaryFileName || prevMap.primaryFileName,
  };
  const terminal =
    Boolean(nextMap.isFinal || next.isFinal) ||
    TERMINAL_TOOL_STATUSES.has(mergedStatusKey);
  if (terminal) {
    // progress 只属于运行期；终态后不能因为 spread(prevMap) 留下旧进度。
    delete mergedResultMap.progressText;
    delete mergedResultMap.progressCurrent;
    delete mergedResultMap.progressTotal;
    delete mergedResultMap.progressPercent;
    // 同理，参数流也必须在终态收敛；否则 timeout/cancelled 之后光标还在闪。
    mergedResultMap.argsStreaming = false;
  }

  // 稳定 messageId：优先沿用已有流式卡 id，避免 React 列表闪烁
  const stableMessageId =
    previous.messageId ||
    (prevMap as { messageId?: string }).messageId ||
    next.messageId;
  const timing = mergeTaskTiming(previous.timing, next.timing);

  return {
    ...previous,
    ...next,
    ...(timing ? { timing } : {}),
    messageId: stableMessageId,
    messageType: "tool_call",
    resultMap: mergedResultMap,
  } as MESSAGE.Task;
}

/**
 * deep_search 的查询分解/搜索完成会复用同一条工具记录，
 * 但总结阶段必须单独占一条记录，否则会把左侧“搜索完成”卡片直接覆盖成“正在总结”。
 */

/**
 * 更新现有任务和工具的结果
 */

/**
 * 添加新工具到现有任务
 */

/**
 * 添加新任务
 */

/**
 * 更新搜索结果
 */

/**
 * 确保搜索结果存在
 */




/**
 * tool_result 的终态包在不同协议入口可能只保留 messageId 或 streamToolKey；
 * 同步 Agent 完成时必须仍能命中原始 tool_call，否则主工作区会出现“卡片消失”。
 * 后台 Agent 结算会再发一条同 toolCallId 的 tool_result，也需命中已替换的卡片。
 */



/**
 * 处理多智能体任务数据，整合聊天、计划和任务信息
 * @param currentChat 当前聊天对象
 * @param isClusterMode 深度思考
 * @param multiAgent 多智能体数据
 * @returns 处理后的数据对象
 */
type TaskAction = { action: string; tool: string; name?: string };

/**
 * 消息类型 → 静态动作文案。
 *
 * 这些分支不依赖 task，只是常量映射；放在模块级避免每次调用重建，
 * 也让「哪些类型有固定文案」一眼可查。需要读 task 的类型不在此表内，
 * 走下面的 switch 分支。
 *
 * 两个坑，都是这次重构踩过的：
 * - 查找必须走 `Object.hasOwn`：`messageType` 是后端传来的字符串，直接下标
 *   会让 `"toString"` / `"constructor"` 这类键命中原型方法，返回 function。
 * - 返回前复制一份：表是模块级共享的，调用方改写字段会永久污染它。
 */
const STATIC_TASK_ACTIONS: Record<string, Readonly<TaskAction>> = {
  ask_user_question: {
    action: "等待你的回答",
    tool: "AskUserQuestion",
    name: "选择题"
  },
  desktop_control: {
    action: "等待你操作桌面",
    tool: "RequestDesktopControl",
    name: "桌面控制"
  },
  plan_approval: {
    action: "等待批准计划",
    tool: "ExitPlanMode",
    name: "计划批准"
  },
  session_tasks: {
    action: "任务列表已更新",
    tool: "TodoWrite",
    name: "Todo"
  },
  code: {
    action: "正在执行代码",
    tool: "编辑器",
    name: ""
  },
  html: {
    action: "正在生成web页面",
    tool: "编辑器",
    name: ""
  },
  plan_thought: {
    action: "正在思考下一步计划",
    tool: "",
    name: ""
  },
  plan: {
    action: "更新任务列表",
    tool: "",
    name: ""
  },
  knowledge: {
    action: "正在调用知识库",
    tool: "文件编辑器",
    name: "查询知识库"
  },
  markdown: {
    action: "正在生成报告",
    tool: "markdown",
    name: ""
  },
};

/**
 * 构建任务动作信息
 * @param task 任务对象
 * @returns 包含action、tool和name的动作信息对象
 */
export const buildAction = (task: CHAT.Task): TaskAction => {
  const messageType = task.messageType || "";
  // hasOwn 而非直接下标：挡住 "toString" / "constructor" 这类原型键
  if (Object.hasOwn(STATIC_TASK_ACTIONS, messageType)) {
    // 复制一份，避免调用方改写字段污染模块级表
    return { ...STATIC_TASK_ACTIONS[messageType] };
  }

  switch (task.messageType) {
    case "tool_call":
      return handleToolCallTask(task);

    case "tool_result":
      return handleToolResult(task);

    case "file":
      return handleFileTask(task);

    case "deep_search":
      return handleDeepSearchTask(task);

    case "data_analysis":
      return {
        action: "正在分析数据",
        tool: "数据分析工具",
        name: task.resultMap.task
      };

    default:
      return {
        action: "正在调用工具",
        tool: task?.messageType || "",
        name: ""
      };
  }

  /**
   * 处理工具结果类型的任务
   * @param task 任务对象
   * @returns 动作信息对象
   */
  function handleToolResult(task: CHAT.Task) {
    const toolResult = resolveTaskToolResult(task);
    const primaryFile = getPrimaryTaskFile(task);
    const resultMap = task?.resultMap || {};
    const nestedResultMap = (resultMap.resultMap || {}) as typeof resultMap;
    const toolName =
      toolResult?.toolName ||
      resultMap.toolName ||
      nestedResultMap.toolName ||
      "";
    const completed = Boolean(
      task.finish ||
      task.isFinal ||
      resultMap.isFinal ||
      nestedResultMap.isFinal ||
      resultMap.status === "success" ||
      nestedResultMap.status === "success"
    );

    if (toolName === "run_sql") {
      return {
        action: completed ? "问数完成" : "正在问数",
        tool: "问数",
        name: String(toolResult?.toolParam?.sql || ""),
      };
    }

    if (completed) {
      return {
        action: "工具调用完成",
        tool: toolName || "",
        name: toolName || "",
      };
    }

    if (toolName === AGENT_DISPATCH_TOOL_NAME || isSubAgentParentTask(task)) {
      return buildSubAgentAction(task);
    }

    switch (toolName) {
      case "web_search":
      case "internal_search":
        return {
          action: "正在搜索",
          tool: "网络查询",
          name: String(toolResult?.toolParam?.query || "")
        };

      case "code_interpreter":
        return {
          action: "正在执行代码",
          tool: "编辑器",
          name: "执行代码"
        };

      case "image_generation_tool":
        return {
          action: "生成图片",
          tool: "图片生成",
          name: primaryFile?.name || toolName
        };

      default:
        return {
          action: "正在调用工具",
          tool: toolName || "",
          name: toolName || ""
        };
    }
  }

  /**
   * 工具下发阶段优先展示目标文件/路径，让用户立刻知道当前卡在“调用哪个工具做什么”。
   */
  function handleToolCallTask(task: CHAT.Task) {
    if (isSubAgentParentTask(task) || task?.resultMap?.toolName === AGENT_DISPATCH_TOOL_NAME) {
      return buildSubAgentAction(task);
    }
    if (task?.resultMap?.toolName === "run_sql") {
      return {
        action: "正在查询数据",
        tool: "问数",
        name: String(
          resolveToolCallInput(task.resultMap as unknown as MESSAGE.ResultMap)?.sql || ""
        ),
      };
    }
    return {
      action: resolveToolCallActionText(task),
      tool: task?.resultMap?.toolName || "",
      name: resolveToolCallTargetName(task?.resultMap as unknown as MESSAGE.ResultMap | undefined)
    };
  }

  /**
   * 处理文件类型的任务
   * @param task 任务对象
   * @returns 动作信息对象
   */
  function handleFileTask(task: CHAT.Task) {
    return {
      action: task?.resultMap?.command || "",
      tool: "文件编辑器",
      name: getPrimaryTaskFileName(task)
    };
  }

  /**
   * 处理深度搜索类型的任务
   * @param task 任务对象
   * @returns 动作信息对象
   */
  function handleDeepSearchTask(task: CHAT.Task) {
    const stage = resolveDeepSearchStage(task?.resultMap?.messageType);
    const queryText =
      stage === "report"
        ? formatDeepSearchQueryText(task?.resultMap?.query) ||
          formatDeepSearchQueryText(task?.resultMap?.searchResult?.query)
        : formatDeepSearchQueryText(task?.resultMap?.searchResult?.query);

    return {
      action: resolveDeepSearchActionText(stage, task?.resultMap?.isFinal),
      tool: "深度搜索",
      name: queryText
    };
  }
};

