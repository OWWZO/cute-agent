/**
 * 提交命令的本地账本。
 *
 * ACK 可能丢，但“这条命令是否已经发出去”不能靠猜。上行前先落一条
 * pending，收到 ACK 或服务端对账结果后再收口；刷新后只对账，不自动重放。
 */
export type PendingCommand = {
  commandId: string;
  requestId: string;
  sessionId: string;
  text: string;
  issuedAt: number;
};

const STORAGE_PREFIX = "cute.pending-command.v1:";
const MAX_AGE_MS = 24 * 60 * 60 * 1000;

function storageKey(sessionId: string) {
  return `${STORAGE_PREFIX}${sessionId}`;
}

function read(sessionId: string): PendingCommand[] {
  if (!sessionId || typeof window === "undefined") {
    return [];
  }
  try {
    const raw = window.localStorage.getItem(storageKey(sessionId));
    if (!raw) {
      return [];
    }
    const parsed = JSON.parse(raw) as unknown;
    if (!Array.isArray(parsed)) {
      return [];
    }
    const cutoff = Date.now() - MAX_AGE_MS;
    return parsed.filter((item): item is PendingCommand => {
      if (!item || typeof item !== "object" || Array.isArray(item)) {
        return false;
      }
      const record = item as Record<string, unknown>;
      return (
        typeof record.commandId === "string" &&
        typeof record.requestId === "string" &&
        typeof record.sessionId === "string" &&
        typeof record.text === "string" &&
        typeof record.issuedAt === "number" &&
        record.issuedAt >= cutoff
      );
    });
  } catch {
    return [];
  }
}

function write(sessionId: string, items: PendingCommand[]) {
  if (!sessionId || typeof window === "undefined") {
    return;
  }
  try {
    if (!items.length) {
      window.localStorage.removeItem(storageKey(sessionId));
      return;
    }
    window.localStorage.setItem(storageKey(sessionId), JSON.stringify(items));
  } catch {
    // 本地存储不可用时宁可退化为无对账，也不能阻断发送。
  }
}

export const pendingCommandRegistry = {
  list(sessionId: string): PendingCommand[] {
    return read(sessionId);
  },

  hasInflightText(sessionId: string, text: string): boolean {
    const normalized = text.trim();
    return read(sessionId).some((item) => item.text.trim() === normalized);
  },

  add(item: Omit<PendingCommand, "issuedAt">): number {
    const items = read(item.sessionId).filter(
      (existing) => existing.commandId !== item.commandId
    );
    const issuedAt = Date.now();
    items.push({ ...item, issuedAt });
    write(item.sessionId, items);
    return issuedAt;
  },

  /** 服务端已确认接受该命令；不代表乐观行可以立刻删除，由快照/队列对账回收。 */
  resolveAccepted(sessionId: string, commandId: string) {
    const items = read(sessionId);
    const next = items.filter((item) => item.commandId !== commandId);
    if (next.length !== items.length) {
      write(sessionId, next);
    }
  },

  resolveRejected(sessionId: string, commandId: string) {
    const next = read(sessionId).filter((item) => item.commandId !== commandId);
    write(sessionId, next);
  },
};
