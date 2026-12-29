/**
 * 文件面板的刷新恢复状态：面板开关、展开目录、当前预览文件。
 *
 * 与 viewedSessionStorage / conversationDraftStorage 同口径：sessionStorage
 * 按账号 scope 隔离，再按会话分键——刷新（同 tab reload）恢复，切会话
 * 各自一份不串，关 tab 即弃。预览只存 homePath 身份，不存带票 URL
 * （票会过期），恢复时按路径重新 stat 拿新票。
 */
export type FilePanelState = {
  open: boolean;
  expandedPaths: string[];
  selectedFilePath: string;
};

const FILE_PANEL_PREFIX = "cute.filePanel.v1:";

const emptyState = (): FilePanelState => ({
  open: false,
  expandedPaths: [],
  selectedFilePath: "",
});

function storageKey(scope: string, sessionId: string) {
  return `${FILE_PANEL_PREFIX}${scope || "default"}:${sessionId}`;
}

function normalizeState(value: unknown): FilePanelState {
  if (!value || typeof value !== "object") {
    return emptyState();
  }
  const raw = value as Partial<FilePanelState>;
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

export function readFilePanelState(
  scope: string,
  sessionId: string
): FilePanelState {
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

export function writeFilePanelState(
  scope: string,
  sessionId: string,
  state: FilePanelState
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
export function updateFilePanelState(
  scope: string,
  sessionId: string,
  patch: Partial<FilePanelState>
): FilePanelState {
  const next = normalizeState({
    ...readFilePanelState(scope, sessionId),
    ...patch,
  });
  writeFilePanelState(scope, sessionId, next);
  return next;
}
