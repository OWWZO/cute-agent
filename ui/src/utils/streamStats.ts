/**
 * 前端 SSE 连接计数（仅观测，不改变任何连接行为）。
 *
 * <p>浏览器同源 HTTP/1.1 默认只有 6 条连接，且同一 profile 的标签页共享。
 * 排查“普通请求排队 10 秒超时”时，先要能证明到底开了几条长连接，
 * 而不是靠猜哪条流没关。</p>
 *
 * <p>生产环境不挂全局变量，只保留模块内计数；开发环境可用
 * {@code window.__cuteStreamStats()} 直接看当前活跃流。</p>
 */

export type StreamKind = "rows" | "control" | "follow" | "background";

export type StreamStat = {
  id: string;
  kind: StreamKind;
  sessionId: string;
  openedAt: number;
};

const active = new Map<string, StreamStat>();
let sequence = 0;

export function registerStream(
  kind: StreamKind,
  sessionId = ""
): string {
  sequence += 1;
  const id = `${kind}:${sequence}`;
  active.set(id, { id, kind, sessionId, openedAt: Date.now() });
  return id;
}

export function unregisterStream(id: string | undefined): void {
  if (!id) {
    return;
  }
  active.delete(id);
}

export function snapshotStreams(): StreamStat[] {
  return [...active.values()];
}

export function activeStreamCount(kind?: StreamKind): number {
  if (!kind) {
    return active.size;
  }
  let count = 0;
  for (const stat of active.values()) {
    if (stat.kind === kind) {
      count += 1;
    }
  }
  return count;
}

declare global {
  interface Window {
    __cuteStreamStats?: () => StreamStat[];
  }
}

if (import.meta.env?.DEV && typeof window !== "undefined") {
  window.__cuteStreamStats = snapshotStreams;
}
