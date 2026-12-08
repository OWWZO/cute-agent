import { hasConclusionContent } from "./conclusionContent";

/** 主会话、会话预览和 Agent 预览共用的可展示轨迹判定。 */
export function hasRenderableSessionTrace(chat?: CHAT.ChatItem | null): boolean {
  if (!chat) {
    return false;
  }
  const hasTaskTrace = (chat.tasks || []).some(
    (group) => Array.isArray(group) && group.some((task) =>
      Boolean(
        task.messageType
          || task.messageId
          || task.resultMap
          || task.result
          || task.taskSummary
      )
    )
  );
  return Boolean(
    hasTaskTrace
      || (chat.multiAgent?.tasks || []).some((group) => Array.isArray(group) && group.length)
      || hasConclusionContent(chat.conclusion)
      || chat.thought?.trim()
      || chat.response?.trim()
      || chat.files?.length
      || chat.replayAvailable
  );
}

function isRenderableTask(
  task: CHAT.Task | MESSAGE.Task | undefined
): boolean {
  return Boolean(
    task
      && (
        task.messageType
        || task.messageId
        || task.resultMap
        || task.result
        || task.taskSummary
      )
  );
}

function taskTraceKey(
  task: CHAT.Task | MESSAGE.Task,
  fallback: string | number
): string {
  const resultMap = task.resultMap;
  return String(
    task.messageId
      || task.id
      || resultMap?.toolCallId
      || `task-${fallback}`
  );
}

/**
 * 递归统计可渲染任务。父 Agent 卡本身可渲染，不代表它下面的子轨迹还在；
 * 只数顶层会把「父卡壳 + 0 个子项」误判成和「父卡 + 3 个子项」一样完整。
 */
function collectTaskTraceKeys(
  task: CHAT.Task | MESSAGE.Task,
  path: string,
  keys: Set<string>
): void {
  if (!isRenderableTask(task)) {
    return;
  }
  keys.add(taskTraceKey(task, path));
  const children = (task as CHAT.Task).children || [];
  children.forEach((child, index) => {
    collectTaskTraceKeys(child as CHAT.Task, `${path}.${index}`, keys);
  });
}

/**
 * 统计一轮会话里可展示的事实数量，用于判断 canonical 投影是否比控制流快照更完整。
 *
 * 只做“多/少”比较，不承担排序语义；同身份任务只计一次，避免分组结构造成虚高。
 */
export function countRenderableSessionTrace(
  chat?: CHAT.ChatItem | null
): number {
  if (!chat) {
    return 0;
  }
  const keys = new Set<string>();
  const groups = [
    ...(chat.tasks || []),
    ...(chat.multiAgent?.tasks || []),
  ];
  groups.forEach((group, groupIndex) => {
    (group || []).forEach((task, taskIndex) => {
      collectTaskTraceKeys(task, `${groupIndex}.${taskIndex}`, keys);
    });
  });
  if (chat.thought?.trim()) {
    keys.add("thought");
  }
  if (chat.response?.trim()) {
    keys.add("response");
  }
  if (hasConclusionContent(chat.conclusion)) {
    keys.add("conclusion");
  }
  if (chat.files?.length) {
    keys.add("files");
  }
  return keys.size;
}
