/**
 * 跨标签页会话投影水位同步。
 *
 * <p>这里只广播 `(logEpoch, seq)` 这条水位，不广播行内容。收到比自己新的
 * 水位时，本地连接重新取一次服务端完整快照，最终由服务端事实收敛。
 * 因此旧标签页的迟到广播不会覆盖新状态，也不会出现两份行集合互相对拼。</p>
 *
 * <p>本模块只负责传输与去抖，不认识 store，也不认识连接；监听方由
 * `sessionConnection` 注册，避免 store → sync → connection → store 的循环依赖。</p>
 */

export const CONVERSATION_PROJECTION_SYNC_CHANNEL =
  "cute-conversation-projection-v1";

/** 合并同一会话的连续增量，避免每个 token 都发一条广播。 */
const PUBLISH_DEBOUNCE_MS = 80;

export type ConversationProjectionProgress = {
  clientId: string;
  sessionId: string;
  logEpoch: string;
  seq: number;
};

type ProgressListener = (progress: ConversationProjectionProgress) => void;

const listeners = new Set<ProgressListener>();
const pending = new Map<string, { logEpoch: string; seq: number }>();
const publishTimers = new Map<string, ReturnType<typeof setTimeout>>();

let channel: BroadcastChannel | null | undefined;
let clientId = "";

function currentClientId(): string {
  if (clientId) {
    return clientId;
  }
  const cryptoApi = globalThis.crypto;
  clientId =
    cryptoApi && typeof cryptoApi.randomUUID === "function"
      ? cryptoApi.randomUUID()
      : `tab-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`;
  return clientId;
}

function normalizeProgress(raw: unknown): ConversationProjectionProgress | null {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) {
    return null;
  }
  const source = raw as Record<string, unknown>;
  if (
    typeof source.clientId !== "string" ||
    !source.clientId ||
    typeof source.sessionId !== "string" ||
    !source.sessionId ||
    typeof source.logEpoch !== "string" ||
    typeof source.seq !== "number" ||
    !Number.isFinite(source.seq)
  ) {
    return null;
  }
  return {
    clientId: source.clientId,
    sessionId: source.sessionId,
    logEpoch: source.logEpoch,
    seq: source.seq,
  };
}

function dispatchProgress(raw: unknown): void {
  const progress = normalizeProgress(raw);
  if (!progress || progress.clientId === currentClientId()) {
    return;
  }
  for (const listener of [...listeners]) {
    listener(progress);
  }
}

function getChannel(): BroadcastChannel | null {
  if (channel !== undefined) {
    return channel;
  }
  if (typeof BroadcastChannel === "undefined") {
    channel = null;
    return channel;
  }
  const created = new BroadcastChannel(CONVERSATION_PROJECTION_SYNC_CHANNEL);
  // Node 的 BroadcastChannel 会保持事件循环；浏览器没有 unref。
  (created as BroadcastChannel & { unref?: () => void }).unref?.();
  created.onmessage = (event: MessageEvent) => {
    dispatchProgress(event.data);
  };
  channel = created;
  return channel;
}

function flush(sessionId: string): void {
  publishTimers.delete(sessionId);
  const progress = pending.get(sessionId);
  if (!progress) {
    return;
  }
  pending.delete(sessionId);
  getChannel()?.postMessage({
    type: "progress",
    clientId: currentClientId(),
    sessionId,
    logEpoch: progress.logEpoch,
    seq: progress.seq,
  });
}

/**
 * 记录本地会话投影的最新水位，防抖后广播给其它标签页。
 * 没有 BroadcastChannel 的环境（SSR / 老浏览器 / 单测）静默降级。
 */
export function publishConversationProgress(
  sessionId: string,
  logEpoch: string,
  seq: number
): void {
  if (!sessionId || !Number.isFinite(seq)) {
    return;
  }
  const previous = pending.get(sessionId);
  pending.set(sessionId, {
    logEpoch,
    seq:
      previous && previous.logEpoch === logEpoch
        ? Math.max(previous.seq, seq)
        : seq,
  });
  if (publishTimers.has(sessionId)) {
    return;
  }
  publishTimers.set(
    sessionId,
    setTimeout(() => flush(sessionId), PUBLISH_DEBOUNCE_MS)
  );
}

/** 订阅其它标签页的水位；返回取消订阅函数。 */
export function subscribeConversationProjectionProgress(
  listener: ProgressListener
): () => void {
  getChannel();
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}

/** 仅供测试：清掉通道与未发送的水位，保留已注册的监听方。 */
export function resetConversationProjectionSyncForTest(): void {
  for (const timer of publishTimers.values()) {
    clearTimeout(timer);
  }
  publishTimers.clear();
  pending.clear();
  channel?.close();
  channel = undefined;
  clientId = "";
}

/** 仅供测试：模拟收到另一个标签页的广播。 */
export function dispatchConversationProjectionProgress(raw: unknown): void {
  dispatchProgress(raw);
}
