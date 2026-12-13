import { getStableTaskIdentity } from "@/utils/chat";
import { getTaskFiles } from "@/utils/taskArtifacts";
import {
  collectSessionFileTasks,
} from "@/components/ActionView/workspaceFiles";
import type { PanelItemType } from "@/components/ActionPanel";

export type SessionFileTasks = ReturnType<typeof collectSessionFileTasks>;

export const getTaskStableKey = (task?: CHAT.Task) =>
  getStableTaskIdentity(task);

export const getFileSnapshot = (file: CHAT.TFile) =>
  [
    file.name,
    file.url,
    file.previewUrl,
    file.downloadUrl,
    file.type,
    file.size,
    file.version,
    file.modifiedAt,
    file.missing,
    file.missingReason,
    file.resourceKey,
    file.mimeType,
    file.relativePath,
    file.originFileName,
  ]
    .map((value) => String(value ?? ""))
    .join("\u001f");

export type SessionFileTaskSnapshotSource = {
  id?: string;
  messageId?: string;
  requestId?: string;
  messageType?: string;
  messageTime?: string;
};

export const getSessionFileTaskSnapshot = (
  task: SessionFileTaskSnapshotSource,
  cache?: WeakMap<object, string>
) => {
  const cacheKey = task as object;
  const cached = cache?.get(cacheKey);
  if (cached !== undefined) {
    return cached;
  }
  const snapshot = [
    task.id,
    task.messageId,
    task.requestId,
    task.messageType,
    task.messageTime,
    getTaskFiles(task).map(getFileSnapshot).join("\u001e"),
  ]
    .map((value) => String(value ?? ""))
    .join("\u001f");
  cache?.set(cacheKey, snapshot);
  return snapshot;
};

export const sameStringList = (previous: string[], next: string[]) =>
  previous.length === next.length &&
  previous.every((value, index) => value === next[index]);

/**
 * 按稳定身份回找**最新的**任务 —— 任务预览 tab 的渲染数据源。
 *
 * tab 只存 `taskKey` + 打开瞬间的兜底快照：流式过程中任务的 `resultMap` /
 * `artifactRefs` / `children` 一直在补全，用快照渲染会让预览停在打开那一刻。
 *
 * 遍历顺序：`chatList` **倒序**（同一个 key 若跨轮重复出现，当前/最新那一轮优先）
 * → 再退到流式 `taskList`。两处都没有时才由调用方回退 `tab.fallbackTask`。
 */
export const findTaskByStableKey = (
  chatList: CHAT.SessionTurnSummary[] | null | undefined,
  liveTaskList: PanelItemType[] | null | undefined,
  taskKey: string
): CHAT.Task | undefined => {
  if (!taskKey) {
    return undefined;
  }
  let hit: CHAT.Task | undefined;
  const walk = (task?: CHAT.Task | PanelItemType | null) => {
    if (!task || hit) {
      return;
    }
    if (getTaskStableKey(task as CHAT.Task) === taskKey) {
      hit = task as CHAT.Task;
      return;
    }
    const children = (task as CHAT.Task).children;
    if (Array.isArray(children)) {
      for (const child of children) {
        walk(child);
      }
    }
  };

  const chats = chatList || [];
  for (let index = chats.length - 1; index >= 0; index -= 1) {
    const chat = chats[index];
    // 派生层已包含事实层任务；只有尚未投影的轮次才回退遍历事实层，
    // 避免任务 tab 每次渲染都把两套任务树各走一遍。
    for (const group of chat.tasks || []) {
      for (const task of group || []) {
        walk(task);
      }
    }
    if (chat.conclusion) {
      walk(chat.conclusion);
    }
    if (hit) {
      return hit;
    }
  }

  const live = liveTaskList || [];
  for (let index = live.length - 1; index >= 0; index -= 1) {
    walk(live[index]);
    if (hit) {
      return hit;
    }
  }
  return hit;
};

/**
 * 收集同一轮的工具调用记录，供问数面板推导阶段条与尝试序号。
 * 实时 taskList 与派生 chatList 可能同时持有同一条任务，按 messageId/toolCallId 去重。
 */
export const collectRunPeerTasks = (
  chatList: CHAT.SessionTurnSummary[] | undefined,
  taskList: PanelItemType[] | undefined,
  current: PanelItemType | undefined
) => {
  const requestId = String(
    (current as { requestId?: unknown } | undefined)?.requestId || ""
  );
  const out: PanelItemType[] = [];
  const seen = new Set<string>();
  const walk = (task?: PanelItemType | CHAT.Task | null) => {
    if (!task) {
      return;
    }
    const record = task as unknown as Record<string, unknown>;
    if (!requestId || String(record.requestId || "") === requestId) {
      const key = String(
        record.messageId || record.toolCallId || record.id || ""
      );
      if (!key || !seen.has(key)) {
        if (key) {
          seen.add(key);
        }
        out.push(task as PanelItemType);
      }
    }
    const children = (task as CHAT.Task).children;
    if (Array.isArray(children)) {
      children.forEach(walk);
    }
  };
  taskList?.forEach(walk);
  chatList?.forEach((chat) =>
    chat.tasks?.forEach((group) => group.forEach((task) => walk(task)))
  );
  return out.sort((left, right) => {
    const order = (task: PanelItemType) => {
      const record = task as unknown as Record<string, unknown>;
      return Number(record.messageOrder ?? record.taskOrder ?? record.messageTime ?? 0);
    };
    return order(left) - order(right);
  });
};
