/**
 * 同一会话的跨标签页单连接选主。
 *
 * <p>浏览器同源 HTTP/1.1 只有 6 条连接，且同一 profile 的所有标签页共享。
 * 同一个会话开两个标签页时，不应该各建一条 rows SSE：这里用 Web Locks
 * 选出一个 leader 持有连接，follower 只通过 BroadcastChannel 消费帧。</p>
 *
 * <p>Web Locks 或 BroadcastChannel 不可用时退回“每个标签页各连一条”，
 * 行为与旧实现一致，不阻断任何环境。</p>
 */

export type StreamRole = "pending" | "leader" | "follower";

type BroadcastMessage =
  | { type: "leader"; from: string }
  | { type: "hello"; from: string }
  | { type: "snapshot"; from: string; to: string; frame: unknown }
  | { type: "frame"; from: string; frame: unknown };

export type SessionStreamLeadershipOptions = {
  sessionId: string;
  /** 角色确定或切换时回调；leader 必须建立真实 SSE，follower 只需等帧。 */
  onRoleChange: (role: "leader" | "follower") => void;
  /** follower 收到 leader 转发的原始帧。 */
  onFrame: (frame: unknown) => void;
  /** leader 给新 follower 的当前快照；返回 null 表示还没准备好。 */
  getSnapshotFrame: () => unknown | null;
};

export type SessionStreamLeadership = {
  role: () => StreamRole;
  /** leader 把刚收到的原始帧转发给 follower；非 leader 是空操作。 */
  broadcastFrame: (frame: unknown) => void;
  /** follower 请求一次当前快照；leader/pending 是空操作。 */
  requestSnapshot: () => void;
  release: () => void;
};

const CHANNEL_PREFIX = "cute-stream:v1:";
/** 等待锁授予的宽限期；超过后先按 follower 处理，锁空出来时再升级。 */
const LEADER_GRACE_MS = 120;

function supportsLeadership(): boolean {
  return (
    typeof window !== "undefined" &&
    typeof navigator !== "undefined" &&
    typeof navigator.locks?.request === "function" &&
    typeof BroadcastChannel !== "undefined"
  );
}

function newTabId(): string {
  if (typeof crypto !== "undefined" && typeof crypto.randomUUID === "function") {
    return crypto.randomUUID();
  }
  return `tab-${Date.now()}-${Math.random().toString(36).slice(2)}`;
}

/**
 * 申请某个会话的流领导权。
 *
 * <p>没有 Web Locks / BroadcastChannel 时同步返回 leader，调用方可以继续
 * 走原来的“每标签页一条连接”。</p>
 */
export function acquireSessionStreamLeadership(
  options: SessionStreamLeadershipOptions
): SessionStreamLeadership {
  if (!supportsLeadership()) {
    return {
      role: () => "leader",
      broadcastFrame: () => undefined,
      requestSnapshot: () => undefined,
      release: () => undefined,
    };
  }

  const tabId = newTabId();
  const channelName = `${CHANNEL_PREFIX}${options.sessionId}`;
  const lockName = channelName;
  const channel = new BroadcastChannel(channelName);
  const lockAbort = new AbortController();
  let role: StreamRole = "pending";
  let released = false;
  let holdResolve: (() => void) | null = null;
  const hold = new Promise<void>((resolve) => {
    holdResolve = resolve;
  });
  let roleTimer: ReturnType<typeof setTimeout> | undefined;

  const setRole = (next: "leader" | "follower") => {
    if (released || role === next) {
      return;
    }
    role = next;
    if (roleTimer !== undefined) {
      clearTimeout(roleTimer);
      roleTimer = undefined;
    }
    options.onRoleChange(next);
  };

  const post = (message: BroadcastMessage) => {
    try {
      channel.postMessage(message);
    } catch {
      // 通道关闭或结构化克隆失败时，follower 会通过下一次快照请求自愈。
    }
  };

  const requestSnapshot = () => {
    if (released || role === "leader") {
      return;
    }
    post({ type: "hello", from: tabId });
  };

  channel.onmessage = (event: MessageEvent<BroadcastMessage>) => {
    const message = event.data;
    if (!message || typeof message !== "object" || released) {
      return;
    }
    if (message.type === "leader" && message.from !== tabId) {
      // 有人已经持有锁：先按 follower 等快照，避免重复建连。
      if (role === "pending") {
        setRole("follower");
      }
      return;
    }
    if (message.type === "hello" && role === "leader") {
      const frame = options.getSnapshotFrame();
      if (frame) {
        post({ type: "snapshot", from: tabId, to: message.from, frame });
      }
      return;
    }
    if (message.type === "snapshot" && message.to === tabId && role !== "leader") {
      setRole("follower");
      options.onFrame(message.frame);
      return;
    }
    if (message.type === "frame" && message.from !== tabId && role !== "leader") {
      if (role === "pending") {
        setRole("follower");
      }
      options.onFrame(message.frame);
    }
  };

  roleTimer = setTimeout(() => {
    roleTimer = undefined;
    // 锁还没批下来，说明别的标签页正在持有；先当 follower，锁释放后会自动升级。
    if (role === "pending") {
      setRole("follower");
      requestSnapshot();
    }
  }, LEADER_GRACE_MS);

  void navigator.locks
    .request(lockName, { mode: "exclusive", signal: lockAbort.signal }, async () => {
      if (released) {
        return;
      }
      setRole("leader");
      post({ type: "leader", from: tabId });
      await hold;
    })
    .catch(() => {
      // abort 只发生在 release；锁在 signal abort 后由浏览器释放。
    });

  return {
    role: () => role,
    broadcastFrame: (frame) => {
      if (role !== "leader" || released) {
        return;
      }
      post({ type: "frame", from: tabId, frame });
    },
    requestSnapshot,
    release: () => {
      if (released) {
        return;
      }
      released = true;
      if (roleTimer !== undefined) {
        clearTimeout(roleTimer);
        roleTimer = undefined;
      }
      channel.onmessage = null;
      try {
        channel.close();
      } catch {
        // 已关闭的通道不需要再处理。
      }
      holdResolve?.();
      lockAbort.abort();
    },
  };
}
