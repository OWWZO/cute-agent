import { formatTimestamp } from "@/utils";
import {
  toChatWorkspaceFile,
  type WorkspaceFileEntry,
} from "@/services/agentWorkspace";
import {
  basenameOfPath,
  getPrimaryTaskFile,
  getTaskFiles,
  normalizeRelativePath,
} from "@/utils/taskArtifacts";
import { resolveTaskFields } from "@/utils/chat/toolCalls";
import type { AgentToolCardModel } from "@/conversation/render/toolCardModel";
import type { ToolPreviewRef } from "@/conversation/render/toolPreviewRef";
import type { PanelItemType } from "../ActionPanel";

const MESSAGE_TYPES_WITH_FILES = [
  "file",
  "code",
  "html",
  "markdown",
  "result",
  "data_analysis",
  "tool_result",
  "image_generation",
];

function isCanvasPublishPreviewTask(task: PanelItemType | CHAT.Task): boolean {
  const resultMap = resolveTaskFields(task);
  return String(resultMap.toolName || "").toLowerCase() === "canvas_publish";
}

export type WorkspaceFileItem = CHAT.TFile & {
  messageTime?: string;
  task: PanelItemType;
};

/**
 * 侧栏 tab 的两种来源（Stage 4）。
 *
 * - `file`   —— 会话产物文件（原有形态，带可读 URL）
 * - `source` —— 由工具卡片推来的 `CodeViewerSource`（patch / text / image / 无 URL 的 file）
 *
 * 之所以要单独的 `source` 形态：会话产物 tab 的身份是 `workspaceFileKey()`（依赖
 * URL / resourceKey），而 patch 这类内容根本没有落盘文件，塞不进产物模型。
 * 两者共用一个 tab 条，但身份键与渲染分派分开。
 */
export type WorkspaceSourceTab = WorkspaceTabMeta & {
  kind: "source";
  key: string;
  source: import("@/lib/codeViewerSource").CodeViewerSource;
  fileUrl?: string;
  unavailableReason?: string;
  output?: string[];
  status?: "running" | "ok" | "error" | "suspended";
  /** 片段预览的起始行号（1 基） */
  startLine?: number;
  /** 整文件不可读时的兜底正文 */
  fallbackContent?: string;
};

export type WorkspaceTab =
  | (WorkspaceFileItem & { kind?: "file"; key?: string } & WorkspaceTabMeta)
  | WorkspaceSourceTab
  | WorkspaceAgentTab
  | WorkspaceSessionTreeTab
  | WorkspaceSessionTab
  | WorkspaceTaskTab
  | WorkspaceDesktopTab
  | WorkspaceHomeTab;

/**
 * 所有 tab 共有的元数据。
 *
 * `openedAt` 只服务于「标签页列表」的相对时间（对齐 ZCode 的 `刚刚 / X 分`）；
 * **重新激活一个已存在的 tab 不刷新它** —— 时间语义是「什么时候开的」，
 * 不是「最后一次看」。
 */
export type WorkspaceTabMeta = {
  openedAt?: number;
};

/**
 * 子智能体详情 tab。
 *
 * 身份键只用 `toolCallId`（`agentTabKey`），**不存 tool 本体** —— 父卡在流式过程中
 * 每秒都在变，把快照存进 tab 会让详情面板停在打开那一刻。渲染时由宿主
 * （ChatView）按 `toolCallId` 取实时卡；`previewRef` 提供稳定身份，
 * `fallbackModel / fallbackChat` 只在父卡已被历史裁剪时兜底，保证 tab 不白屏。
 */
export type WorkspaceAgentTab = WorkspaceTabMeta & {
  kind: "agent";
  key: string;
  toolCallId: string;
  title: string;
  subagentType?: string;
  runInBackground?: boolean;
  previewIdentity?: AgentPreviewIdentity;
  previewRef: ToolPreviewRef;
  fallbackModel: AgentToolCardModel;
  fallbackChat: CHAT.SessionTurnSummary;
};

/** 右侧预览身份：派发卡与会话树节点不再共用“猜子会话 ID”的逻辑。 */
export type AgentPreviewIdentity = {
  previewKind: "agent" | "session";
  sourceSessionId?: string;
  sourceRequestId?: string;
  toolCallId?: string;
  childSessionId?: string;
  childRequestId?: string;
  sessionId?: string;
};

/** 会话树 tab（单例：整个工作区只允许一个会话树 tab） */
export type WorkspaceSessionTreeTab = WorkspaceTabMeta & {
  kind: "session-tree";
  key: string;
};

/** 会话轨迹 tab：每个 sessionId 一个，可预览并继续发消息。 */
export type WorkspaceSessionTab = WorkspaceTabMeta & {
  kind: "session";
  key: string;
  sessionId: string;
  title: string;
};

/**
 * 任务预览 tab（原「动态」跟随模式）。
 *
 * 旧的「动态」是工作区的一个**伪模式**（`panelMode: "follow"`）：tab 条上有一个
 * 同名按钮，没有选中任何文件时内容区就是一张空态卡。它已被删掉 —— 点工具卡
 * 现在直接开一个真实的 tab，和文件 / 子智能体详情同机制。
 *
 * 身份键是任务的稳定身份（`getStableTaskIdentity`）；渲染时由宿主按它回找
 * 最新任务（流式过程中任务会不断补全字段），`fallbackTask` 只兜底。
 */
export type WorkspaceTaskTab = WorkspaceTabMeta & {
  kind: "task";
  key: string;
  taskKey: string;
  title: string;
  fallbackTask: CHAT.Task;
};

/** 桌面控制实时预览 tab。 */
export type WorkspaceDesktopTab = WorkspaceTabMeta & {
  kind: "desktop";
  key: string;
  title: string;
  streamUrl: string;
};

/** 工作区入口 tab：始终可打开的会话文件总览。 */
export type WorkspaceHomeTab = WorkspaceTabMeta & {
  kind: "workspace-home";
  key: string;
};

export const SESSION_TREE_TAB_KEY = "session-tree";
export const WORKSPACE_HOME_TAB_KEY = "workspace-home";

/** 子智能体详情 tab 的身份键：同一 toolCallId 只会有一个 tab */
export function agentTabKey(toolCallId: string): string {
  return `agent:${toolCallId}`;
}

/** 会话轨迹 tab 的身份键：同一会话只会有一个轨迹预览 tab。 */
export function sessionTabKey(sessionId: string): string {
  return `session:${sessionId}`;
}

/** 任务预览 tab 的身份键：同一任务只会有一个 tab */
export function taskTabKey(taskKey: string): string {
  return `task:${taskKey}`;
}

/** 桌面控制预览 tab 的身份键 */
export function desktopTabKey(taskKey: string): string {
  return `desktop:${taskKey}`;
}

/** tab 打开时刻（ms epoch）：标签页列表的相对时间用；缺失时列表不渲染这一段 */
export function workspaceTabOpenedAt(tab: WorkspaceTab): number | undefined {
  return (tab as WorkspaceTabMeta).openedAt;
}

/** 统一取 tab 身份键：file tab 走产物 key，其余各自带 key。 */
export function workspaceTabKey(tab: WorkspaceTab): string {
  const kind = (tab as { kind?: string }).kind;
  if (kind) {
    return (
      tab as
        | WorkspaceSourceTab
        | WorkspaceAgentTab
        | WorkspaceSessionTreeTab
        | WorkspaceSessionTab
        | WorkspaceTaskTab
        | WorkspaceDesktopTab
        | WorkspaceHomeTab
    ).key;
  }
  return workspaceFileKey(tab as WorkspaceFileItem);
}

export function isSourceTab(tab: WorkspaceTab): tab is WorkspaceSourceTab {
  return (tab as WorkspaceSourceTab).kind === "source";
}

export function isAgentTab(tab: WorkspaceTab): tab is WorkspaceAgentTab {
  return (tab as WorkspaceAgentTab).kind === "agent";
}

export function isSessionTreeTab(
  tab: WorkspaceTab
): tab is WorkspaceSessionTreeTab {
  return (tab as WorkspaceSessionTreeTab).kind === "session-tree";
}

export function isSessionTab(tab: WorkspaceTab): tab is WorkspaceSessionTab {
  return (tab as WorkspaceSessionTab).kind === "session";
}

export function isTaskTab(tab: WorkspaceTab): tab is WorkspaceTaskTab {
  return (tab as WorkspaceTaskTab).kind === "task";
}

export function isDesktopTab(tab: WorkspaceTab): tab is WorkspaceDesktopTab {
  return (tab as WorkspaceDesktopTab).kind === "desktop";
}

export function isWorkspaceHomeTab(
  tab: WorkspaceTab
): tab is WorkspaceHomeTab {
  return (tab as WorkspaceHomeTab).kind === "workspace-home";
}

/**
 * 任务 tab 正在预览的**产物文件身份**（拿不到就是空串）。
 *
 * 用 tab 自带的兜底快照算：任务 tab 是在打开那一刻用当时的任务建的
 * （用户点工具卡 / 工作区自动跟随），那个快照已经带上 `artifactRefs` / `fileInfo`。
 * 流式后续补全的字段由宿主在渲染时回找，不影响这里判断「它预览的是哪个文件」。
 */
export function taskTabPrimaryFileKey(tab: WorkspaceTab): string {
  if (!isTaskTab(tab)) {
    return "";
  }
  const file = getPrimaryTaskFile(tab.fallbackTask);
  return file ? workspaceFileKey(file) : "";
}

/**
 * 一个 tab「正在预览的产物文件身份」；不预览任何文件时是空串。
 *
 * - 文件 tab：它自己就是那个文件；
 * - 任务 tab：它的**主产物**（任务 tab 的内容就是 ActionPanel 渲染那个主产物）；
 * - source（补丁 / 内联文本）、子智能体、目录：没有文件身份。
 */
export function tabPreviewFileKey(tab: WorkspaceTab): string {
  if (isTaskTab(tab)) {
    return taskTabPrimaryFileKey(tab);
  }
  if (
    isSourceTab(tab) ||
    isAgentTab(tab) ||
    isSessionTreeTab(tab) ||
    isSessionTab(tab) ||
    isDesktopTab(tab) ||
    isWorkspaceHomeTab(tab)
  ) {
    return "";
  }
  return workspaceFileKey(tab as WorkspaceFileItem);
}

/**
 * 把一个新 tab 合并进现有 tab 列表：**身份键幂等** + **同一个文件只留一个预览 tab**。
 *
 * 为什么需要跨类型去重：任务 tab 与文件 tab 的**身份键不同**
 * （`task:<任务身份>` vs 产物 key），但渲染的是**同一份内容** —— 任务 tab 的
 * ActionPanel 就是拿该任务的主产物去渲染的（`catalog` 里文件 tab 的 `task` 也是
 * 同一个来源任务）。于是「打开会话时自动跟随开出的任务 tab」+「用户点『打开文件』」
 * 会叠出两个标题相同、内容完全一样的 tab —— 用户看到的重复预览就是这个。
 *
 * 规则：谁**最后被显式打开**，谁占据那个位置 ——
 * - 身份键命中已有 tab → 原地更新（沿用 `openedAt`，幂等）；
 * - 已有另一个 kind 的 tab 正预览同一个文件 → **就地顶替**它（位置沿用，不跳到末尾）；
 * - 否则追加。
 *
 * source tab 不参与：补丁 / 内联文本是另一种视图，允许与文件 tab 并存。
 */
export function upsertWorkspaceTab(
  prev: WorkspaceTab[],
  next: WorkspaceTab
): WorkspaceTab[] {
  const nextKey = workspaceTabKey(next);
  if (!nextKey) {
    return prev;
  }
  const shadowKey = tabPreviewFileKey(next);

  let replaceAt = -1;
  const kept: WorkspaceTab[] = [];
  for (const item of prev) {
    if (workspaceTabKey(item) === nextKey) {
      kept.push(item);
      continue;
    }
    if (shadowKey && tabPreviewFileKey(item) === shadowKey) {
      if (replaceAt < 0) {
        replaceAt = kept.length;
      }
      continue;
    }
    kept.push(item);
  }

  const existing = kept.findIndex((item) => workspaceTabKey(item) === nextKey);
  if (existing >= 0) {
    const copy = [...kept];
    copy[existing] = next;
    return copy;
  }
  if (replaceAt >= 0) {
    const copy = [...kept];
    copy.splice(replaceAt, 0, next);
    return copy;
  }
  return [...kept, next];
}

/**
 * 工作区内容区渲染哪一屏 —— **由选中的 tab 决定，没有第二套模式**。
 *
 * `empty` 表示「没有选中任何 tab」，宿主（ChatView）据此**收起整个工作区**：
 * 旧的「动态」空态卡已被删掉，不再是「打开工作区但里面什么都没有」。
 *
 * 分派优先级：目录 > 子智能体 > 任务 > source > file。各 tab 身份互斥，
 * 正常不会同时命中，这里的顺序只是给「状态未及时同步」一个确定性结果。
 */
export function resolveWorkspacePaneMode(
  tab?: WorkspaceTab
):
  | "empty"
  | "source"
  | "file"
  | "agent"
  | "session-tree"
  | "session"
  | "task"
  | "desktop"
  | "workspace-home" {
  if (!tab) {
    return "empty";
  }
  if (isWorkspaceHomeTab(tab)) {
    return "workspace-home";
  }
  if (isSessionTreeTab(tab)) {
    return "session-tree";
  }
  if (isSessionTab(tab)) {
    return "session";
  }
  if (isAgentTab(tab)) {
    return "agent";
  }
  if (isTaskTab(tab)) {
    return "task";
  }
  if (isDesktopTab(tab)) {
    return "desktop";
  }
  if (isSourceTab(tab)) {
    return "source";
  }
  return "file";
}

export type WorkspaceTreeDirNode = {
  kind: "dir";
  name: string;
  path: string;
  size: number;
  children: WorkspaceTreeNode[];
};

export type WorkspaceTreeFileNode = {
  kind: "file";
  name: string;
  path: string;
  size: number;
  file: WorkspaceFileItem;
};

export type WorkspaceTreeNode = WorkspaceTreeDirNode | WorkspaceTreeFileNode;

/**
 * 深度遍历任务树（含 Agent children），收集带产物的任务。
 */
export function flattenTasksWithFiles(
  tasks?: Array<PanelItemType | CHAT.Task | null | undefined> | null
): PanelItemType[] {
  const out: PanelItemType[] = [];
  const walk = (task?: PanelItemType | CHAT.Task | null) => {
    if (!task) {
      return;
    }
    if (
      MESSAGE_TYPES_WITH_FILES.includes(task.messageType) &&
      !isCanvasPublishPreviewTask(task as PanelItemType | CHAT.Task) &&
      getTaskFiles(task).length > 0
    ) {
      out.push(task as PanelItemType);
    }
    const children = (task as CHAT.Task).children;
    if (Array.isArray(children)) {
      for (const child of children) {
        walk(child);
      }
    }
  };
  for (const task of tasks || []) {
    walk(task);
  }
  return out;
}

/** `CHAT.TFile` → 任务 `fileInfo` 的公共字段映射（上传附件与会话清单共用）。 */
function mapTaskFileInfo(file: CHAT.TFile) {
  return {
    fileName: file.name,
    domainUrl: file.previewUrl || file.url || file.downloadUrl || "",
    ossUrl: file.downloadUrl || file.url || file.previewUrl || "",
    fileSize: file.size,
    resourceKey: file.resourceKey,
    relativePath: file.relativePath,
    originFileName: file.originFileName,
    version: file.version,
    modifiedAt: file.modifiedAt,
    missing: file.missing,
    missingReason: file.missingReason,
    mimeType: file.mimeType,
  };
}

function filterNamedFiles(files?: CHAT.TFile[] | null): CHAT.TFile[] {
  return (Array.isArray(files) ? files : []).filter((file) => Boolean(file?.name));
}

/**
 * 将用户上传附件合成 file 任务，供侧栏/工作区与工具产物同一套 collectWorkspaceFiles 消费。
 */
export function buildUserUploadFileTask(
  files?: CHAT.TFile[] | null,
  messageTime?: string
): PanelItemType | null {
  if (!Array.isArray(files) || !files.length) {
    return null;
  }
  const fileInfo = filterNamedFiles(files).map(mapTaskFileInfo);
  if (!fileInfo.length) {
    return null;
  }
  return {
    messageType: "file",
    messageTime: messageTime || "",
    command: "用户上传",
    fileInfo,
  } as unknown as PanelItemType;
}

/**
 * 将会话级 artifact 清单包装为普通 fileListOnly 任务，复用现有文件聚合链。
 */
export function buildSessionFileManifestTask(
  files?: CHAT.TFile[] | null,
  messageTime?: string
): PanelItemType | null {
  const fileInfo = filterNamedFiles(files).map((file) => ({
    ...mapTaskFileInfo(file),
    displayName: file.name,
    previewUrl: file.previewUrl || file.url || file.downloadUrl || "",
    downloadUrl: file.downloadUrl || file.url || file.previewUrl || "",
    artifactType: file.type,
    version: file.version,
    modifiedAt: file.modifiedAt,
  }));
  if (!fileInfo.length) {
    return null;
  }
  return {
    messageType: "file",
    messageTime: messageTime || "",
    fileListOnly: true,
    fileInfo,
  } as unknown as PanelItemType;
}

/**
 * 收集单轮会话的文件任务，供流式更新时按 chat 对象复用历史结果。
 */
export function collectChatFileTasks(chat?: CHAT.SessionTurnSummary | null): PanelItemType[] {
  if (!chat) {
    return [];
  }

  const collected: PanelItemType[] = [];
  const uploadTask = buildUserUploadFileTask(
    chat.files,
    chat.startedAt || chat.requestId
  );
  if (uploadTask) {
    collected.push(uploadTask);
  }
  for (const group of chat.tasks || []) {
    collected.push(...flattenTasksWithFiles(group));
  }
  if (chat.conclusion) {
    collected.push(...flattenTasksWithFiles([chat.conclusion]));
  }
  if (chat.generatedFiles?.length) {
    const generatedTask = buildSessionFileManifestTask(
      chat.generatedFiles,
      chat.startedAt || chat.requestId
    );
    if (generatedTask) {
      collected.push(generatedTask);
    }
  }
  return collected;
}

/**
 * 从会话全部轮次 + 当前流式 taskList 聚合可展示任务（会话级，不清空历史轮次）。
 * 含用户上传 chat.files，避免上传图不进侧栏、终答相对引用解析失败。
 */
export function collectSessionFileTasks(
  chatList?: CHAT.SessionTurnSummary[] | null,
  liveTaskList?: PanelItemType[] | null
): PanelItemType[] {
  const collected: PanelItemType[] = [];
  for (const chat of chatList || []) {
    collected.push(...collectChatFileTasks(chat));
  }
  collected.push(...flattenTasksWithFiles(liveTaskList));
  return collected;
}

/**
 * 左侧「会话文件」列表的来源选择。
 *
 * <p>workspace 清单是唯一事实源：它按根会话血缘覆盖整棵 Agent 树，父子会话看到
 * 同一份文件。只有清单尚未加载时，才用会话产物兜底（草稿会话、首屏请求中）。
 * 两者混用会让父会话多出按 run 登记的产物条目（URL 与 workspace 相对路径是
 * 不同身份键，还会重复），而子会话没有这些 run，看起来就像“文件变少”。</p>
 */
export function buildSidebarFileTasks(params: {
  manifestTask: PanelItemType | null;
  chatTaskGroups?: PanelItemType[][];
  liveTasks?: PanelItemType[];
  workspaceLoaded: boolean;
}): PanelItemType[] {
  const tasks: PanelItemType[] = [];
  if (params.manifestTask) {
    tasks.push(params.manifestTask);
  }
  if (!params.workspaceLoaded) {
    for (const group of params.chatTaskGroups || []) {
      tasks.push(...group);
    }
  }
  tasks.push(...(params.liveTasks || []));
  return tasks;
}

export function collectWorkspaceFiles(
  taskList?: PanelItemType[]
): WorkspaceFileItem[] {
  const seen = new Map<string, WorkspaceFileItem>();
  // 会话级列表可能已扁平化，仍再 walk 一次 children 防止遗漏
  for (const task of flattenTasksWithFiles(taskList)) {
    for (const file of getTaskFiles(task)) {
      const key = workspaceFileKey(file);
      if (!key) {
        continue;
      }
      const existing = seen.get(key);
      // workspace 清单里的文件带 version，是当前事实；工具卡里同一路径的文件
      // 只是本次产物快照，不能把版本化 URL 盖回去。清单尚未命中时才用工具卡兜底。
      if (existing?.version && !file.version) {
        continue;
      }
      // 后写覆盖：同 key 保留较新 task（会话后轮优先）
      seen.set(key, {
        ...file,
        task,
        messageTime: formatTimestamp(task.messageTime),
      });
    }
  }
  return [...seen.values()];
}

/**
 * 工作区文件身份：优先相对路径（workspace 的稳定身份），其次 resourceKey /
 * URL；工具卡里的 artifact URL 只是某一次快照，不能作为文件身份。
 */
export function workspaceFileKey(
  file?: Pick<
    CHAT.TFile,
    "resourceKey" | "relativePath" | "originFileName" | "name" | "url" | "downloadUrl"
  > | null
) {
  if (!file) {
    return "";
  }
  const relativePath =
    normalizeRelativePath(file.relativePath) ||
    normalizeRelativePath(file.originFileName);
  return relativePath ||
    file.resourceKey ||
    file.url ||
    file.downloadUrl ||
    file.name ||
    "";
}

export function workspaceRelativePath(
  file?: Pick<CHAT.TFile, "relativePath" | "originFileName" | "name"> | null
): string {
  if (!file) {
    return "";
  }
  return normalizeRelativePath(file.relativePath) ||
    normalizeRelativePath(file.originFileName) ||
    normalizeRelativePath(file.name) ||
    "";
}

export function formatWorkspaceBytes(size?: number | null): string {
  const value = size || 0;
  if (value < 1024) {
    return `${value} B`;
  }
  if (value < 1024 * 1024) {
    return `${(value / 1024).toFixed(1)} KB`;
  }
  return `${(value / (1024 * 1024)).toFixed(2)} MB`;
}

/**
 * 把一个工具入参里的绝对 / 相对路径映射到会话产物文件。
 *
 * 决策点 B（TASKS.md §5）：前端没有「按任意绝对路径读文件」的接口，工具读写的文件
 * 只有出现在会话产物清单里才可预览。匹配按「路径后缀」做，因为工具给的常是绝对路径
 * （`/workspace/src/a.ts`），而产物清单里是相对路径（`src/a.ts`）。
 */
export function findWorkspaceFileByPath(
  files: WorkspaceFileItem[] | CHAT.TFile[] | null | undefined,
  path: string | null | undefined
): WorkspaceFileItem | CHAT.TFile | undefined {
  const target = normalizeRelativePath(path);
  if (!target) return undefined;
  const list = files || [];
  // 优先精确命中，再退化为后缀命中（绝对路径 → 相对路径）
  let suffixHit: WorkspaceFileItem | CHAT.TFile | undefined;
  for (const file of list) {
    const relative = workspaceRelativePath(file) || normalizeRelativePath(file.name);
    if (!relative) continue;
    if (relative === target) return file;
    if (!suffixHit && (target.endsWith(`/${relative}`) || relative.endsWith(`/${target}`))) {
      suffixHit = file;
    }
  }
  return suffixHit;
}

function workspaceStatPathCandidates(path: string | null | undefined): string[] {
  const normalized = normalizeRelativePath(path);
  if (!normalized) {
    return [];
  }
  const candidates = new Set<string>([normalized]);
  const lower = normalized.toLowerCase();
  const workspaceMarker = "/workspace/";
  const markerIndex = lower.lastIndexOf(workspaceMarker);
  if (markerIndex >= 0) {
    const relative = normalized.slice(markerIndex + workspaceMarker.length);
    if (relative) {
      candidates.add(relative);
    }
  }
  if (lower.startsWith("workspace/")) {
    const relative = normalized.slice("workspace/".length);
    if (relative) {
      candidates.add(relative);
    }
  }
  return [...candidates];
}

/**
 * 把工具路径解析成会话产物；内存目录没命中时，按精确路径 stat 一次，
 * 不再刷新整棵工作区文件树。
 */
export async function resolveWorkspaceFileByPathWithStat(
  files: CHAT.TFile[] | null | undefined,
  path: string | null | undefined,
  stat: (
    relativePath: string
  ) => Promise<WorkspaceFileEntry | null | undefined>,
  options: {
    /**
     * 刚写完的文件，服务端产物索引可能比文件事件晚一拍。
     * 默认只等一次权威刷新；文件 tab 的点击入口可以多等几次，避免把
     * “索引还没追上”误报成“文件不存在”。
     */
    attempts?: number;
    retryDelayMs?: number;
  } = {}
): Promise<WorkspaceFileItem | CHAT.TFile | undefined> {
  const cached = findWorkspaceFileByPath(files, path);
  if (cached) {
    return cached;
  }
  const candidates = workspaceStatPathCandidates(path);
  if (!candidates.length) {
    return undefined;
  }
  const attempts = Math.max(1, Math.floor(options.attempts ?? 1));
  const retryDelayMs = Math.max(0, options.retryDelayMs ?? 120);
  for (let attempt = 0; attempt < attempts; attempt += 1) {
    if (attempt > 0 && retryDelayMs > 0) {
      await new Promise((resolve) => window.setTimeout(resolve, retryDelayMs));
    }
    for (const candidate of candidates) {
      try {
        const entry = await stat(candidate);
        if (!entry || entry.directory) {
          continue;
        }
        const file = toChatWorkspaceFile(entry);
        return {
          ...file,
          task: { messageType: "file" } as PanelItemType,
        } as WorkspaceFileItem;
      } catch {
        // 精确路径 stat 失败不能伪装成「文件不存在」；尝试下一个候选，
        // 最终由调用方走降级提示。
      }
    }
  }
  return undefined;
}

function compareTreeNodes(left: WorkspaceTreeNode, right: WorkspaceTreeNode): number {
  if (left.kind !== right.kind) {
    return left.kind === "dir" ? -1 : 1;
  }
  return left.name.localeCompare(right.name, "zh");
}

function sortTree(nodes: WorkspaceTreeNode[]): WorkspaceTreeNode[] {
  const sorted = [...nodes].sort(compareTreeNodes);
  for (const node of sorted) {
    if (node.kind === "dir") {
      node.children = sortTree(node.children);
      node.size = node.children.reduce((sum, child) => sum + child.size, 0);
    }
  }
  return sorted;
}

export function buildWorkspaceTree(files: WorkspaceFileItem[]): WorkspaceTreeNode[] {
  const root: WorkspaceTreeNode[] = [];
  const dirs = new Map<string, WorkspaceTreeDirNode>();

  const ensureDir = (dirPath: string): WorkspaceTreeDirNode => {
    const existing = dirs.get(dirPath);
    if (existing) {
      return existing;
    }
    const parentPath = dirPath.includes("/")
      ? dirPath.slice(0, dirPath.lastIndexOf("/"))
      : "";
    const node: WorkspaceTreeDirNode = {
      kind: "dir",
      name: basenameOfPath(dirPath) || dirPath,
      path: dirPath,
      size: 0,
      children: [],
    };
    dirs.set(dirPath, node);
    if (!parentPath) {
      root.push(node);
    } else {
      ensureDir(parentPath).children.push(node);
    }
    return node;
  };

  for (const file of files) {
    const relative = workspaceRelativePath(file) || file.name || "未命名文件";
    const parts = relative.split("/").filter(Boolean);
    const fileName = parts.pop() || file.name || "未命名文件";
    const dirPath = parts.join("/");
    const node: WorkspaceTreeFileNode = {
      kind: "file",
      name: fileName,
      path: relative,
      size: file.size || 0,
      file,
    };
    if (!dirPath) {
      root.push(node);
    } else {
      ensureDir(dirPath).children.push(node);
    }
  }

  return sortTree(root);
}

export function collectWorkspaceTreeFiles(
  nodes: WorkspaceTreeNode[]
): WorkspaceFileItem[] {
  const files: WorkspaceFileItem[] = [];
  const walk = (items: WorkspaceTreeNode[]) => {
    for (const node of items) {
      if (node.kind === "dir") {
        walk(node.children);
      } else {
        files.push(node.file);
      }
    }
  };
  walk(nodes);
  return files;
}
