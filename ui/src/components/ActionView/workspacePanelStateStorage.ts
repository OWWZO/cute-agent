/**
 * 右侧工作区面板的刷新恢复状态：面板开关、展开目录、当前预览文件。
 *
 * 与左侧文件面板 filePanelStateStorage 同机制（sessionStorage 按账号
 * scope 隔离、再按会话分键，刷新恢复、切会话不串、关 tab 即弃），但
 * 独立键前缀：左右两处面板的开关/展开/预览互不覆盖。预览只存
 * homePath 身份，不存带票 URL（票会过期），恢复时按路径重新 stat
 * 拿新票。
 */
export type WorkspacePanelState = {
  open: boolean;
  expandedPaths: string[];
  selectedFilePath: string;
};

const WORKSPACE_PANEL_PREFIX = "cute.workspacePanel.v1:";

const emptyState = (): WorkspacePanelState => ({
  open: false,
  expandedPaths: [],
  selectedFilePath: "",
});

function storageKey(scope: string, sessionId: string) {
  return `${WORKSPACE_PANEL_PREFIX}${scope || "default"}:${sessionId}`;
}

function normalizeState(value: unknown): WorkspacePanelState {
  if (!value || typeof value !== "object") {
    return emptyState();
  }
  const raw = value as Partial<WorkspacePanelState>;
  const expandedPaths = Array.isArray(raw.expandedPaths)
    ? [
        ...new Set(
          raw.expandedPaths
            .filter((path): path is string => typeof path === "string")
            .map((path) => path.trim())
            .filter(Boolean)
        ),
      ]
    : [];
  return {
    open: raw.open === true,
    expandedPaths,
    selectedFilePath:
      typeof raw.selectedFilePath === "string"
        ? raw.selectedFilePath.trim()
        : "",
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
    const raw = window.sessionStorage.getItem(storageKey(scope, sessionId));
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
    return window.sessionStorage.getItem(storageKey(scope, sessionId)) !== null;
  } catch {
    return false;
  }
}

export function writeWorkspacePanelState(
  scope: string,
  sessionId: string,
  state: WorkspacePanelState
) {
  if (!sessionId || typeof window === "undefined") {
    return;
  }
  try {
    window.sessionStorage.setItem(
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
