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
/** 本地账本容量上限：只服务「刚发出去还没对账」的短窗口，不能无限增长。 */
const MAX_ITEMS = 20;
/** 单条文本上限：超长正文对账只需要前缀，整段存进 localStorage 会顶爆配额。 */
const MAX_TEXT_CHARS = 8_000;

function boundText(text: string): string {
  return text.length > MAX_TEXT_CHARS ? text.slice(0, MAX_TEXT_CHARS) : text;
}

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
    const valid = parsed.filter((item): item is PendingCommand => {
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
    // 旧版本可能已经写超；读取时也按容量截断，避免把历史膨胀继续带下去。
    return valid.length > MAX_ITEMS ? valid.slice(valid.length - MAX_ITEMS) : valid;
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

  /** 命中时返回那条 pending，调用方据此给出可见提示，而不是静默丢弃。 */
  findInflightText(sessionId: string, text: string): PendingCommand | null {
    const normalized = text.trim();
    return read(sessionId).find((item) => item.text.trim() === normalized) ?? null;
  },

  hasInflightText(sessionId: string, text: string): boolean {
    return this.findInflightText(sessionId, text) !== null;
  },

  add(item: Omit<PendingCommand, "issuedAt">): number {
    const items = read(item.sessionId).filter(
      (existing) => existing.commandId !== item.commandId
    );
    const issuedAt = Date.now();
    items.push({ ...item, text: boundText(item.text), issuedAt });
    write(item.sessionId, items.slice(-MAX_ITEMS));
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
