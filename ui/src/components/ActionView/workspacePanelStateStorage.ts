/**
 * 右侧工作区面板的刷新恢复状态：面板开关、展开目录、全部已打开标签与选中标签。
 *
 * 与左侧文件面板 filePanelStateStorage 同机制（localStorage 按账号
 * scope 隔离、再按会话分键，刷新恢复、切会话不串、关 tab 即弃），但
 * 独立键前缀：左右两处面板的开关/展开/预览互不覆盖。预览只存
 * homePath 身份，不存带票 URL（票会过期），恢复时按路径重新 stat
 * 拿新票。
 */
export type WorkspacePanelState = {
  open: boolean;
  expandedPaths: string[];
  selectedFilePath: string;
  /** 已打开的文件标签（homePath，顺序即标签顺序）；刷新恢复全部，不只当前文件。 */
  openFilePaths: string[];
  /** 工作区首页（文件树）标签是否开着。 */
  homeTabOpen: boolean;
  /** 选中标签：文件 homePath 或 "workspace-home"。 */
  selectedTabKey: string;
};

const WORKSPACE_PANEL_PREFIX = "cute.workspacePanel.v1:";

const emptyState = (): WorkspacePanelState => ({
  open: false,
  expandedPaths: [],
  selectedFilePath: "",
  openFilePaths: [],
  homeTabOpen: false,
  selectedTabKey: "",
});

function normalizePaths(value: unknown): string[] {
  if (!Array.isArray(value)) return [];
  return [
    ...new Set(
      value
        .filter((path): path is string => typeof path === "string")
        .map((path) => path.trim())
        .filter(Boolean)
    ),
  ].slice(0, 30);
}

function storageKey(scope: string, sessionId: string) {
  return `${WORKSPACE_PANEL_PREFIX}${scope || "default"}:${sessionId}`;
}

function normalizeState(value: unknown): WorkspacePanelState {
  if (!value || typeof value !== "object") {
    return emptyState();
  }
  const raw = value as Partial<WorkspacePanelState>;
  const selectedFilePath =
    typeof raw.selectedFilePath === "string" ? raw.selectedFilePath.trim() : "";
  // 旧存档没有 openFilePaths 字段、只有 selectedFilePath：把它当唯一
  // 已打开标签迁移。字段存在但为空是用户已关完标签，绝不靠旧
  // selectedFilePath 复活已关标签（刷新后标签越积越多就是它）。
  const openFilePaths = normalizePaths(raw.openFilePaths);
  if (!Array.isArray(raw.openFilePaths) && selectedFilePath) {
    openFilePaths.push(selectedFilePath);
  }
  const selectedTabKey =
    typeof raw.selectedTabKey === "string" && raw.selectedTabKey.trim()
      ? raw.selectedTabKey.trim()
      : selectedFilePath;
  return {
    open: raw.open === true,
    expandedPaths: normalizePaths(raw.expandedPaths),
    selectedFilePath,
    openFilePaths,
    homeTabOpen: raw.homeTabOpen === true,
    selectedTabKey,
  };
}

export function readWorkspacePanelState(
  scope: string,
  sessionId: string
): WorkspacePanelState {
  if (!sessionId || typeof window === "undefined") {
    return emptyState();
  }
  try {
    const raw = window.localStorage.getItem(storageKey(scope, sessionId));
    return raw ? normalizeState(JSON.parse(raw)) : emptyState();
  } catch {
    return emptyState();
  }
}

/** 是否有存档：区分「用户关过面板」与「从没打开过」（后者不挡自动跟随）。 */
export function hasWorkspacePanelState(
  scope: string,
  sessionId: string
): boolean {
  if (!sessionId || typeof window === "undefined") {
    return false;
  }
  try {
    return window.localStorage.getItem(storageKey(scope, sessionId)) !== null;
  } catch {
    return false;
  }
}

export function writeWorkspacePanelState(
  scope: string,
  sessionId: string,
  state: Partial<WorkspacePanelState>
) {
  if (!sessionId || typeof window === "undefined") {
    return;
  }
  try {
    window.localStorage.setItem(
      storageKey(scope, sessionId),
      JSON.stringify(normalizeState(state))
    );
  } catch {
    // 存储不可用时只影响刷新恢复，不挡当前面板操作。
  }
}

/** 局部更新：开关、展开、预览三处写入互不覆盖。 */
export function updateWorkspacePanelState(
  scope: string,
  sessionId: string,
  patch: Partial<WorkspacePanelState>
): WorkspacePanelState {
  const next = normalizeState({
    ...readWorkspacePanelState(scope, sessionId),
    ...patch,
  });
  writeWorkspacePanelState(scope, sessionId, next);
  return next;
}
