import { toChatWorkspaceFile, type WorkspaceFileEntry } from "@/services/agentWorkspace";
import {
  basenameOfPath,
  normalizeRelativePath,
} from "@/utils/taskArtifacts";
import type { AgentToolCardModel } from "@/conversation/render/toolCardModel";
import type { ToolPreviewRef } from "@/conversation/render/toolPreviewRef";

export type WorkspaceFileItem = CHAT.TFile & {
  messageTime?: string;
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
  status?: "running" | "approval" | "ok" | "error" | "suspended";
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
 * `fallbackModel` 只在父卡已被历史裁剪时兜底，保证 tab 不白屏。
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
 * 身份键是 canonical 行的 `rowId`；渲染时由宿主按它回找最新 `WorkspaceItem`
 * （流式过程中字段会不断补全），`fallbackItem` 只兜底。
 */
export type WorkspaceTaskTab = WorkspaceTabMeta & {
  kind: "task";
  key: string;
  taskKey: string;
  title: string;
  /** 打开时的 canonical 展示模型；流式补全由宿主按 `taskKey` 回找。 */
  fallbackItem: import("@/conversation/render/workspaceItem").WorkspaceItem;
  /** 该 tab 预览的主产物身份；用于与文件 tab 去重。 */
  primaryFileKey?: string;
  /** DeepSearch 章节定位；同一任务的不同章节各自一个 tab。 */
  chapterId?: string;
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

export function createWorkspaceHomeTab(openedAt = Date.now()): WorkspaceHomeTab {
  return {
    kind: "workspace-home",
    key: WORKSPACE_HOME_TAB_KEY,
    openedAt,
  };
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
 * 一个 tab「正在预览的产物文件身份」；不预览任何文件时是空串。
 *
 * - 文件 tab：它自己就是那个文件；
 * - 任务 tab：打开时记录的主产物身份；
 * - source（补丁 / 内联文本）、子智能体、目录：没有文件身份。
 */
export function tabPreviewFileKey(tab: WorkspaceTab): string {
  if (isTaskTab(tab)) {
    return tab.primaryFileKey || "";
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
 * 存档恢复与已打开标签合并：存档顺序在前、当前独有标签追加在后，
 * 同身份只留一份（恢复那份刚 stat，含新票 URL）。
 *
 * 恢复是异步 stat，期间自动定位交付 / 用户点击都可能先开标签；
 * 旧实现见已有标签就整份放弃恢复，存档标签丢失且失效标签永远
 * 清不掉、每次刷新复活。合并后恢复落定再持久化，失效存档随之
 * 被清掉，标签不累积。
 */
export function mergeRestoredWorkspaceTabs(
  current: WorkspaceTab[],
  restored: WorkspaceTab[]
): WorkspaceTab[] {
  const currentByKey = new Map(
    current.map((tab) => [workspaceTabKey(tab), tab] as const)
  );
  const merged: WorkspaceTab[] = [];
  const seen = new Set<string>();
  for (const tab of restored) {
    const key = workspaceTabKey(tab);
    if (!key || seen.has(key)) continue;
    seen.add(key);
    // 恢复标签刚 stat 拿了新票，已开标签可能还挂旧票 URL：
    // 同身份以恢复份为准（保留已开份的 openedAt），旧票不复活。
    const current = currentByKey.get(key);
    merged.push(
      current
        ? { ...tab, openedAt: workspaceTabOpenedAt(current) }
        : tab
    );
  }
  for (const tab of current) {
    const key = workspaceTabKey(tab);
    if (!key || seen.has(key)) continue;
    seen.add(key);
    merged.push(tab);
  }
  return merged;
}

/**
 * 关闭一个 tab，并给出相邻落点。
 *
 * 最后一个普通 tab 被关掉时直接补上单例「工作区」首页，保证面板不会因为 0 个
 * tab 变成空白；这也是宿主不再用「tab 数归零」收起整个工作区的根因修复。
 * 如果当前 tab 没被关闭且仍存在，则保持当前选区不变。
 */
export function removeWorkspaceTab(
  tabs: WorkspaceTab[],
  currentKey: string,
  closingKey: string,
  openedAt = Date.now()
): { tabs: WorkspaceTab[]; selectedKey: string } | null {
  const index = tabs.findIndex((tab) => workspaceTabKey(tab) === closingKey);
  if (index < 0) {
    return null;
  }

  const remaining = tabs.filter((tab) => workspaceTabKey(tab) !== closingKey);
  if (remaining.length === 0) {
    return {
      tabs: [createWorkspaceHomeTab(openedAt)],
      selectedKey: WORKSPACE_HOME_TAB_KEY,
    };
  }

  const remainingKeys = new Set(remaining.map((tab) => workspaceTabKey(tab)));
  if (currentKey && currentKey !== closingKey && remainingKeys.has(currentKey)) {
    return { tabs: remaining, selectedKey: currentKey };
  }

  const fallback =
    remaining[index] || remaining[index - 1] || remaining[remaining.length - 1];
  return {
    tabs: remaining,
    selectedKey: workspaceTabKey(fallback),
  };
}

/**
 * 工作区内容区渲染哪一屏 —— **由选中的 tab 决定，没有第二套模式**。
 *
 * `empty` 只表示「没有选中任何 tab」这个瞬时状态；ActionView 会在没有 tab 时
 * 回退到工作区首页，不再把它交给宿主解释成「收起整个工作区」。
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
  /** 可见子项数（懒加载一层才有，未知为 undefined）。 */
  childCount?: number | null;
  hasChildren?: boolean | null;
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
 * 合并 canonical 产物文件清单。
 *
 * <p>侧栏文件只来自两处：会话 workspace 清单，以及工具 `display.artifacts`
 * 声明的文件身份（不含 URL）。同名同路径以带版本号的清单为准。</p>
 */
export function collectWorkspaceFiles(
  files?: CHAT.TFile[] | null
): WorkspaceFileItem[] {
  const seen = new Map<string, WorkspaceFileItem>();
  for (const file of files || []) {
    const key = workspaceFileKey(file);
    if (!key) {
      continue;
    }
    const existing = seen.get(key);
    if (existing?.version && !file.version) {
      continue;
    }
    seen.set(key, file);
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
    | "resourceKey"
    | "homePath"
    | "relativePath"
    | "originFileName"
    | "name"
    | "url"
    | "downloadUrl"
  > | null
) {
  if (!file) {
    return "";
  }
  const relativePath =
    normalizeRelativePath(file.homePath) ||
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
  file?:
    | Pick<CHAT.TFile, "homePath" | "relativePath" | "originFileName" | "name">
    | null
): string {
  if (!file) {
    return "";
  }
  return normalizeRelativePath(file.homePath) ||
    normalizeRelativePath(file.relativePath) ||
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
 * 按 homePath 精确映射到会话产物文件（阶段2子段C）。
 *
 * 文件身份统一为 homePath（Home 相对逻辑 POSIX 路径，如
 * `workspace/reports/a.md`）：工具 display.path、产物 relativePath、
 * 面板清单 relativePath 同一基准。这里只做精确命中，不再后缀匹配 /
 * 剥 `workspace/` 猜目录——旧回放卡片的 cwd 相对路径命中不了就走
 * 缺失提示（存量全丢弃口径），不猜错文件。
 */
export function findWorkspaceFileByPath(
  files: WorkspaceFileItem[] | CHAT.TFile[] | null | undefined,
  path: string | null | undefined
): WorkspaceFileItem | CHAT.TFile | undefined {
  const target = normalizeRelativePath(path);
  if (!target) return undefined;
  for (const file of files || []) {
    const relative = workspaceRelativePath(file) || normalizeRelativePath(file.name);
    if (relative && relative === target) return file;
  }
  // 旧 workspace 根相对身份缺 workspace/ 前缀：补前缀是确定
  // 映射（旧根 = Home 的 workspace/），只认补完的全路径，
  // 不做任意后缀猜测，避免同名串文件。
  if (!/^(?:workspace|memory|skills|\.cute)\//.test(target)) {
    const prefixed = `workspace/${target}`;
    for (const file of files || []) {
      const relative =
        workspaceRelativePath(file) || normalizeRelativePath(file.name);
      if (relative && relative === prefixed) return file;
    }
  }
  return undefined;
}

/**
 * 把 homePath 解析成会话产物；内存目录没命中时按精确 homePath stat
 * 一次（后端返回 previewUrl），不再刷新整棵工作区文件树。
 * 跨会话文件同属一个 Home，stat 以当前 sessionId 定位 owner 即可达。
 */
export async function resolveWorkspaceFileByPathWithStat(
  files: CHAT.TFile[] | null | undefined,
  path: string | null | undefined,
  stat: (
    homePath: string
  ) => Promise<WorkspaceFileEntry | null | undefined>,
  options: {
    /**
     * 刚写完的文件，服务端产物索引可能比文件事件晚一拍。
     * 默认只等一次权威刷新；文件 tab 的点击入口可以多等几次，避免把
     * “索引还没追上”误报成“文件不存在”。
     */
    attempts?: number;
    retryDelayMs?: number;
    /**
     * 恢复/重开场景：catalog 命中也 stat 拿新票。catalog 可能是
     * 长驻 SPA 缓存，签名 URL 已过期时命中旧票预览必失败、
     * 只能手动刷新；stat 失败回退 catalog，不丢标签。
     */
    preferFreshStat?: boolean;
  } = {}
): Promise<WorkspaceFileItem | CHAT.TFile | undefined> {
  const cached = findWorkspaceFileByPath(files, path);
  if (cached && !options.preferFreshStat) {
    return cached;
  }
  const homePath = cached
    ? workspaceRelativePath(cached) || normalizeRelativePath(path)
    : normalizeRelativePath(path);
  if (!homePath) {
    return cached;
  }
  const attempts = Math.max(1, Math.floor(options.attempts ?? 1));
  const retryDelayMs = Math.max(0, options.retryDelayMs ?? 120);
  for (let attempt = 0; attempt < attempts; attempt += 1) {
    if (attempt > 0 && retryDelayMs > 0) {
      await new Promise((resolve) => window.setTimeout(resolve, retryDelayMs));
    }
    try {
      const entry = await stat(homePath);
      if (entry && !entry.directory) {
        return toChatWorkspaceFile(entry);
      }
    } catch {
      // 精确 homePath stat 失败不能伪装成「文件不存在」；有界重试后
      // 最终由调用方走降级提示。
    }
  }
  return cached;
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
