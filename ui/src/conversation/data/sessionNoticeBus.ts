/**
 * canonical 会话流上的轻量通知总线。
 *
 * <p>通知只在当前进程内转发，不进入行投影、不落库、不补发。它承载
 * “前端需要立即反应，但不该变成一行”的事件，例如工作区文件失效。</p>
 *
 * <p>未知 kind 一律忽略：服务端新增通知类型时，旧客户端不能因此报错
 * 或断开连接。</p>
 */

export type SessionNotice = {
  kind: string;
  payload: Record<string, unknown>;
};

type Handler = (notice: SessionNotice) => void;

const subscribers = new Map<string, Set<Handler>>();

function asRecord(value: unknown): Record<string, unknown> | null {
  return value && typeof value === "object" && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : null;
}

/**
 * 从 SSE 帧 payload 解析通知；缺少 kind 的帧直接丢弃。
 */
export function normalizeSessionNotice(raw: unknown): SessionNotice | null {
  const source = asRecord(raw);
  const kind = source && typeof source.kind === "string" ? source.kind.trim() : "";
  if (!source || !kind) {
    return null;
  }
  return { kind, payload: source };
}

export function subscribeSessionNotice(
  sessionId: string,
  handler: Handler
): () => void {
  const normalized = sessionId?.trim();
  if (!normalized) {
    return () => {};
  }
  let handlers = subscribers.get(normalized);
  if (!handlers) {
    handlers = new Set();
    subscribers.set(normalized, handlers);
  }
  handlers.add(handler);
  return () => {
    const current = subscribers.get(normalized);
    if (!current) {
      return;
    }
    current.delete(handler);
    if (current.size === 0) {
      subscribers.delete(normalized);
    }
  };
}

export function emitSessionNotice(
  sessionId: string,
  notice: SessionNotice
): void {
  const normalized = sessionId?.trim();
  if (!normalized) {
    return;
  }
  const handlers = subscribers.get(normalized);
  if (!handlers) {
    return;
  }
  for (const handler of [...handlers]) {
    try {
      handler(notice);
    } catch (error) {
      console.error("处理会话通知失败", error);
    }
  }
}
