type Handler = () => void;

const subscribers = new Map<string, Set<Handler>>();

/**
 * canonical 会话流拿到完整快照（首连/重连/切回）时触发，用于 watcher 重新对齐。
 * 它不冒充工作区文件事件，也不承载文件数据。
 */
export function emitSessionSnapshot(sessionId: string): void {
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
      handler();
    } catch (error) {
      console.error("处理会话快照信号失败", error);
    }
  }
}

export function subscribeSessionSnapshot(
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
