import type { SessionNotice } from "./sessionNoticeBus";

export type WorkspaceWatchNotice = {
  kind: "workspace.watch";
  source: "watcher";
  provider?: string;
  rootSessionId: string;
  sessionId: string;
  watchId?: string;
  dirPath: string;
  changedPath?: string;
  eventType: "changed" | "invalidated";
  invalidated: boolean;
  changeKind?:
    | "CREATED"
    | "MODIFIED"
    | "DELETED"
    | "RENAMED"
    | "INVALIDATED"
    | "RESYNC";
  sequence?: number;
  occurredAt?: number;
  resync: boolean;
};

export function normalizeWatchPath(path?: string | null): string {
  if (!path) {
    return "";
  }
  let normalized = String(path).trim().replace(/\\/g, "/");
  while (normalized.startsWith("./")) {
    normalized = normalized.slice(2);
  }
  while (normalized.startsWith("/")) {
    normalized = normalized.slice(1);
  }
  return normalized.replace(/\/+/g, "/").replace(/\/$/, "");
}

export function parentWatchDirectory(path?: string | null): string {
  const normalized = normalizeWatchPath(path);
  const index = normalized.lastIndexOf("/");
  return index > 0 ? normalized.slice(0, index) : "";
}

export function readWorkspaceWatchNotice(
  notice: SessionNotice | null | undefined
): WorkspaceWatchNotice | null {
  if (!notice || notice.kind !== "workspace.watch") {
    return null;
  }
  const payload = notice.payload;
  const invalidated =
    payload.invalidated === true || String(payload.eventType || "") === "invalidated";
  const eventType = invalidated ? "invalidated" : "changed";
  const rawKind =
    typeof payload.changeKind === "string"
      ? payload.changeKind.toUpperCase()
      : "";
  const changeKind: WorkspaceWatchNotice["changeKind"] =
    rawKind === "CREATED" ||
    rawKind === "MODIFIED" ||
    rawKind === "DELETED" ||
    rawKind === "RENAMED" ||
    rawKind === "INVALIDATED" ||
    rawKind === "RESYNC"
      ? rawKind
      : undefined;
  return {
    kind: "workspace.watch",
    source: "watcher",
    provider:
      typeof payload.provider === "string" && payload.provider
        ? payload.provider
        : undefined,
    rootSessionId: String(payload.rootSessionId || ""),
    sessionId: String(payload.sessionId || ""),
    watchId:
      typeof payload.watchId === "string" && payload.watchId
        ? payload.watchId
        : undefined,
    dirPath: normalizeWatchPath(
      typeof payload.dirPath === "string" ? payload.dirPath : ""
    ),
    changedPath:
      typeof payload.changedPath === "string" && payload.changedPath
        ? normalizeWatchPath(payload.changedPath)
        : undefined,
    eventType,
    invalidated,
    changeKind,
    sequence:
      typeof payload.sequence === "number" ? payload.sequence : undefined,
    occurredAt:
      typeof payload.occurredAt === "number" ? payload.occurredAt : undefined,
    resync: changeKind === "RESYNC",
  };
}
