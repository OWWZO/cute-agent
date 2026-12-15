import { useEffect, useMemo, useRef } from "react";

import {
  buildSessionFileManifestTask,
  buildSidebarFileTasks,
  collectChatFileTasks,
  collectWorkspaceFiles,
  flattenTasksWithFiles,
} from "@/components/ActionView/workspaceFiles";
import type { PanelItemType } from "@/components/ActionPanel";
import {
  pickFeaturedDeliveryFiles,
  resolveTaskSummaryArtifactKeys,
} from "@/components/Dialogue/contentHelpers";
import { collectSessionArtifactFiles } from "@/utils/markdownArtifacts";
import {
  getFileSnapshot,
  getSessionFileTaskSnapshot,
  sameStringList,
  type SessionFileTasks,
} from "./sessionFiles";

type UseSessionFileTasksParams = {
  workspaceSessionKey: string;
  visibleChatList: CHAT.SessionTurnSummary[];
  taskList: CHAT.Task[];
  deferredChatList: CHAT.SessionTurnSummary[];
  sessionWorkspaceFiles: CHAT.TFile[];
  sessionWorkspaceFilesLoaded: boolean;
  /** 首屏摘要不包含工具行，结论卡匹配文件时按需补拉一次会话文件清单。 */
  ensureSessionWorkspaceFiles?: () => Promise<unknown> | void;
};

/**
 * 结论卡里声明了、但当前会话文件还匹配不全的 `$$$` 路径。
 *
 * <p>首屏摘要只返回轮头、提问和终答，工具行要展开才补拉；结论卡不能把
 * 文件匹配押在“用户展开轨迹”上。这里返回待匹配路径，调用方据此按需补拉
 * 一次会话文件清单。</p>
 */
export function collectPendingArtifactKeys(
  chatList: CHAT.SessionTurnSummary[],
  sessionFiles: CHAT.TFile[]
): string[] {
  const pending = new Set<string>();
  for (const chat of chatList) {
    if (!chat.conclusion) {
      continue;
    }
    const keys = resolveTaskSummaryArtifactKeys(chat.conclusion);
    if (!keys.length) {
      continue;
    }
    const matched = pickFeaturedDeliveryFiles(chat.conclusion, sessionFiles);
    if (matched.length < keys.length) {
      keys.forEach((key) => pending.add(key));
    }
  }
  return [...pending];
}

/**
 * 会话级文件与产物的唯一缓存边界。
 *
 * <p>侧栏文件列表跨多轮累计，产物表要支持终答 Markdown 的相对引用；
 * 两者都按会话重置、按任务引用缓存快照，避免流式每帧重建整个列表。</p>
 */
export function useSessionFileTasks({
  workspaceSessionKey,
  visibleChatList,
  taskList,
  deferredChatList,
  sessionWorkspaceFiles,
  sessionWorkspaceFilesLoaded,
  ensureSessionWorkspaceFiles,
}: UseSessionFileTasksParams) {
  const sessionFileManifestTask = useMemo(
    () => buildSessionFileManifestTask(sessionWorkspaceFiles),
    [sessionWorkspaceFiles]
  );

  // 会话级文件任务：跨多轮累计，避免新请求清空侧栏文件列表
  const sessionFileTasksCacheRef = useRef<{
    conversationId: string;
    tasks: SessionFileTasks;
    snapshots: string[];
    taskSnapshots: WeakMap<object, string>;
    chatTasks: WeakMap<object, PanelItemType[]>;
    liveTaskList?: PanelItemType[];
    liveTasks: PanelItemType[];
  }>({
    conversationId: "",
    tasks: [],
    snapshots: [],
    taskSnapshots: new WeakMap(),
    chatTasks: new WeakMap(),
    liveTasks: [],
  });
  const sessionFileTasks = useMemo(() => {
    const cache = sessionFileTasksCacheRef.current;
    if (cache.conversationId !== workspaceSessionKey) {
      cache.conversationId = workspaceSessionKey;
      cache.chatTasks = new WeakMap();
      cache.taskSnapshots = new WeakMap();
      cache.liveTaskList = undefined;
      cache.liveTasks = [];
      cache.tasks = [];
      cache.snapshots = [];
    }

    const cacheableTasks = new WeakSet<object>();
    if (sessionFileManifestTask) {
      cacheableTasks.add(sessionFileManifestTask as object);
    }
    const chatTaskGroups: PanelItemType[][] = [];
    const lastChatIndex = visibleChatList.length - 1;
    if (!sessionWorkspaceFilesLoaded) {
      visibleChatList.forEach((chat, chatIndex) => {
        let chatTasks = cache.chatTasks.get(chat);
        if (!chatTasks) {
          chatTasks = collectChatFileTasks(chat);
          cache.chatTasks.set(chat, chatTasks);
        }
        chatTaskGroups.push(chatTasks);
        if (chatIndex !== lastChatIndex) {
          chatTasks.forEach((task) => cacheableTasks.add(task as object));
        }
      });
    }
    if (cache.liveTaskList !== taskList) {
      cache.liveTaskList = taskList;
      cache.liveTasks = flattenTasksWithFiles(taskList);
    }
    const next = buildSidebarFileTasks({
      manifestTask: sessionFileManifestTask,
      chatTaskGroups,
      liveTasks: cache.liveTasks,
      workspaceLoaded: sessionWorkspaceFilesLoaded,
    });

    // 历史轮次的任务快照只受文件内容影响，按任务引用缓存；活动轮 / 流式任务每帧重算。
    const nextSnapshots = next.map((task) =>
      getSessionFileTaskSnapshot(
        task,
        cacheableTasks.has(task as object) ? cache.taskSnapshots : undefined
      )
    );
    if (
      cache.conversationId === workspaceSessionKey &&
      sameStringList(cache.snapshots, nextSnapshots)
    ) {
      return cache.tasks;
    }
    cache.tasks = next;
    cache.snapshots = nextSnapshots;
    return next;
  }, [
    visibleChatList,
    workspaceSessionKey,
    sessionFileManifestTask,
    sessionWorkspaceFilesLoaded,
    taskList,
  ]);

  // 会话级产物表：终答 Markdown 相对引用（report.md）跨轮可解析
  const sessionArtifactFilesCacheRef = useRef<{
    conversationId: string;
    files: CHAT.TFile[];
    snapshots: string[];
    chatFiles: WeakMap<object, CHAT.TFile[]>;
  }>({
    conversationId: "",
    files: [],
    snapshots: [],
    chatFiles: new WeakMap(),
  });
  const sessionArtifactFiles = useMemo(() => {
    const merged: CHAT.TFile[] = [];
    const seen = new Set<string>();
    const cache = sessionArtifactFilesCacheRef.current;
    if (cache.conversationId !== workspaceSessionKey) {
      cache.conversationId = workspaceSessionKey;
      cache.files = [];
      cache.snapshots = [];
      cache.chatFiles = new WeakMap();
    }
    for (const file of [
      ...collectWorkspaceFiles(sessionFileTasks),
      ...collectSessionArtifactFiles(deferredChatList, cache.chatFiles),
    ]) {
      const key =
        file.resourceKey ||
        file.relativePath ||
        file.url ||
        file.downloadUrl ||
        file.name;
      if (!key || seen.has(key)) {
        continue;
      }
      seen.add(key);
      merged.push(file);
    }
    const next = merged;
    const nextSnapshots = next.map(getFileSnapshot);
    if (
      cache.conversationId === workspaceSessionKey &&
      sameStringList(cache.snapshots, nextSnapshots)
    ) {
      return cache.files;
    }
    sessionArtifactFilesCacheRef.current = {
      conversationId: workspaceSessionKey,
      files: next,
      snapshots: nextSnapshots,
      chatFiles: cache.chatFiles,
    };
    return next;
  }, [workspaceSessionKey, deferredChatList, sessionFileTasks]);

  /**
   * 结论卡里的 `$$$` 文件段需要会话文件清单才能匹配成卡片；首屏摘要只返回
   * 轮头、提问和终答，工具行要展开才补拉，不能把卡片押在“用户展开轨迹”上。
   * 清单尚未加载且路径匹配不全时，按需补拉一次；同一组待匹配路径只尝试一次。
   */
  const pendingArtifactSignature = useMemo(() => {
    if (sessionWorkspaceFilesLoaded) {
      return "";
    }
    const pending = collectPendingArtifactKeys(
      visibleChatList,
      sessionArtifactFiles
    );
    return pending.length ? `${workspaceSessionKey}::${pending.join("|")}` : "";
  }, [
    sessionArtifactFiles,
    sessionWorkspaceFilesLoaded,
    visibleChatList,
    workspaceSessionKey,
  ]);

  const ensuredArtifactRef = useRef({ sessionKey: "", signature: "" });
  useEffect(() => {
    if (!pendingArtifactSignature || !ensureSessionWorkspaceFiles) {
      return;
    }
    if (
      ensuredArtifactRef.current.sessionKey === workspaceSessionKey &&
      ensuredArtifactRef.current.signature === pendingArtifactSignature
    ) {
      return;
    }
    ensuredArtifactRef.current = {
      sessionKey: workspaceSessionKey,
      signature: pendingArtifactSignature,
    };
    void ensureSessionWorkspaceFiles();
  }, [
    ensureSessionWorkspaceFiles,
    pendingArtifactSignature,
    workspaceSessionKey,
  ]);

  return { sessionFileTasks, sessionArtifactFiles };
}
