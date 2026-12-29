import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { useConversationProjectionStore } from "./conversationProjectionStore";
import {
  dispatchConversationProjectionProgress,
  resetConversationProjectionSyncForTest,
} from "./conversationProjectionSync";

const mocks = vi.hoisted(() => ({
  querySSE: vi.fn(),
  getSnapshot: vi.fn(),
  getSessionStatus: vi.fn(),
}));

vi.mock("@/utils/querySSE", () => ({ default: mocks.querySSE }));
vi.mock("@/services/agentConversation", () => ({
  conversationHistoryApi: { getSessionStatus: mocks.getSessionStatus },
}));
vi.mock("@/services/conversationProjection", () => ({
  chooseConversationDelivery: () => "continuous",
  buildConversationRowsStreamUrl: (
    sessionId: string,
    tailRuns: number,
    _detail?: string,
    base?: { logEpoch: string; seq: number } | null
  ) =>
    `stream:${sessionId}:${tailRuns}` +
    (base ? `@${base.logEpoch}:${base.seq}` : ""),
  conversationProjectionApi: {
    getSnapshot: mocks.getSnapshot,
    getOlderSnapshot: vi.fn(),
  },
}));

import {
  SESSION_CONNECTION_IDLE_TIMEOUT_MS,
  SESSION_CONNECTION_KEEP_WARM_MS,
  acquireSessionConnection,
  resetSessionConnectionsForTest,
  resyncSessionConnection,
} from "./sessionConnection";
import { subscribeSessionNotice } from "./sessionNoticeBus";
import type { ConversationRow } from "../protocol/rows";

type QuerySSEConfig = {
  signal: AbortSignal;
  handleOpen: () => void;
  handleMessage: (raw: unknown) => void;
  handleError: (error: Error) => void;
  handleClose: () => void;
};

let calls: Array<{ config: QuerySSEConfig; url: string }> = [];

function session(sessionId: string) {
  return useConversationProjectionStore.getState().sessions[sessionId];
}

function rowText(row?: ConversationRow): string | undefined {
  return row?.kind === "assistantText" ? row.payload.text : undefined;
}

describe("session connection leases", () => {
  beforeEach(() => {
    calls = [];
    mocks.querySSE.mockReset();
    mocks.querySSE.mockImplementation((config: QuerySSEConfig, url: string) => {
      calls.push({ config, url });
    });
    mocks.getSnapshot.mockReset();
    mocks.getSnapshot.mockRejectedValue(new Error("no snapshot"));
    mocks.getSessionStatus.mockReset();
    mocks.getSessionStatus.mockResolvedValue({
      sessionId: "session-1",
      status: "RUNNING",
    });
    useConversationProjectionStore.setState({ sessions: {} });
  });

  afterEach(() => {
    resetSessionConnectionsForTest();
    resetConversationProjectionSyncForTest();
    vi.useRealTimers();
    useConversationProjectionStore.setState({ sessions: {} });
  });

  it("shares one rows stream across consumers of the same session", () => {
    const first = acquireSessionConnection("session-1", 8);
    const second = acquireSessionConnection("session-1", 8);

    expect(mocks.querySSE).toHaveBeenCalledTimes(1);
    expect(calls[0]?.url).toBe("stream:session-1:8");
    expect(session("session-1")?.activeConsumers).toBe(1);

    first.release();
    expect(mocks.querySSE).toHaveBeenCalledTimes(1);
    expect(calls[0]?.config.signal.aborted).toBe(false);

    second.release();
  });

  it("keeps the connection warm after the last release, then tears it down", () => {
    vi.useFakeTimers();
    const handle = acquireSessionConnection("session-1", 8);
    calls[0]?.config.handleOpen();
    handle.release();

    vi.advanceTimersByTime(SESSION_CONNECTION_KEEP_WARM_MS - 1);
    expect(calls[0]?.config.signal.aborted).toBe(false);
    expect(session("session-1")?.activeConsumers).toBe(1);

    vi.advanceTimersByTime(1);
    expect(calls[0]?.config.signal.aborted).toBe(true);
    expect(session("session-1")?.activeConsumers).toBe(0);
    expect(session("session-1")?.connection).toBe("idle");
  });

  it("reuses a warm connection when a panel reopens during the grace period", () => {
    vi.useFakeTimers();
    const first = acquireSessionConnection("session-1", 8);
    calls[0]?.config.handleOpen();
    first.release();

    const second = acquireSessionConnection("session-1", 8);
    expect(mocks.querySSE).toHaveBeenCalledTimes(1);

    vi.advanceTimersByTime(SESSION_CONNECTION_KEEP_WARM_MS * 2);
    expect(calls[0]?.config.signal.aborted).toBe(false);

    second.release();
    vi.advanceTimersByTime(SESSION_CONNECTION_KEEP_WARM_MS);
    expect(calls[0]?.config.signal.aborted).toBe(true);
  });

  it("restarts once with a fresh snapshot when resynced", () => {
    const handle = acquireSessionConnection("session-1", 8);
    const firstSignal = calls[0]?.config.signal;

    handle.requestResync();

    expect(mocks.querySSE).toHaveBeenCalledTimes(2);
    expect(firstSignal?.aborted).toBe(true);
    expect(calls[1]?.url).toBe("stream:session-1:8");
  });

  it("restarts the stream when it stays silent past the idle timeout", () => {
    vi.useFakeTimers();
    acquireSessionConnection("session-1", 8);
    calls[0]?.config.handleOpen();

    vi.advanceTimersByTime(SESSION_CONNECTION_IDLE_TIMEOUT_MS - 1);
    expect(mocks.querySSE).toHaveBeenCalledTimes(1);

    vi.advanceTimersByTime(1);
    expect(mocks.querySSE).toHaveBeenCalledTimes(2);
    expect(calls[0]?.config.signal.aborted).toBe(true);
  });

  it("keeps the stream alive while heartbeat frames keep arriving", () => {
    vi.useFakeTimers();
    acquireSessionConnection("session-1", 8);
    calls[0]?.config.handleOpen();

    for (let i = 0; i < 4; i += 1) {
      vi.advanceTimersByTime(SESSION_CONNECTION_IDLE_TIMEOUT_MS - 5_000);
      calls[0]?.config.handleMessage({
        frameType: "heartbeat",
        sessionId: "session-1",
        seq: 0,
      });
    }

    expect(mocks.querySSE).toHaveBeenCalledTimes(1);
  });

  it("forwards notice frames without consuming the delta sequence", () => {
    const handler = vi.fn();
    const unsubscribe = subscribeSessionNotice("session-1", handler);
    acquireSessionConnection("session-1", 8);

    calls[0]?.config.handleMessage({
      protocolVersion: "3.0",
      frameType: "snapshot",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 3,
      payload: { sessionId: "session-1", logEpoch: "epoch-1", seq: 3, rows: [] },
    });
    handler.mockClear();

    calls[0]?.config.handleMessage({
      protocolVersion: "3.0",
      frameType: "notice",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 3,
      payload: { kind: "background.wake", rootSessionId: "session-1" },
    });

    expect(handler).toHaveBeenCalledWith({
      kind: "background.wake",
      payload: { kind: "background.wake", rootSessionId: "session-1" },
    });
    expect(session("session-1")?.seq).toBe(3);
    unsubscribe();
  });

  it("stops reconnecting when the server protocol major is incompatible", () => {
    vi.useFakeTimers();
    acquireSessionConnection("session-1", 8);
    calls[0]?.config.handleOpen();

    calls[0]?.config.handleMessage({
      protocolVersion: "4.0",
      frameType: "snapshot",
      sessionId: "session-1",
      logEpoch: "epoch-2",
      seq: 1,
      payload: { rows: [], seq: 1, logEpoch: "epoch-2" },
    });

    expect(session("session-1")?.connection).toBe("error");
    expect(session("session-1")?.error).toContain("协议版本不兼容");
    expect(session("session-1")?.logEpoch).toBe("");

    vi.advanceTimersByTime(60_000);
    expect(mocks.querySSE).toHaveBeenCalledTimes(1);
  });

  it("rejects the retired 2.0 conversation protocol major", () => {
    acquireSessionConnection("session-1", 8);
    calls[0]?.config.handleOpen();

    calls[0]?.config.handleMessage({
      protocolVersion: "2.0",
      frameType: "snapshot",
      sessionId: "session-1",
      logEpoch: "epoch-2",
      seq: 1,
      payload: { rows: [], seq: 1, logEpoch: "epoch-2" },
    });

    expect(session("session-1")?.connection).toBe("error");
    expect(session("session-1")?.error).toContain("协议版本不兼容");
  });

  it("does not restart while the connection is only kept warm", () => {
    vi.useFakeTimers();
    const handle = acquireSessionConnection("session-1", 8);
    calls[0]?.config.handleOpen();
    handle.release();

    vi.advanceTimersByTime(SESSION_CONNECTION_IDLE_TIMEOUT_MS + 1_000);
    expect(mocks.querySSE).toHaveBeenCalledTimes(1);
    expect(calls[0]?.config.signal.aborted).toBe(true);
  });

  it("resyncs by session id without an explicit handle", () => {
    acquireSessionConnection("session-1", 8);

    resyncSessionConnection("session-1");
    resyncSessionConnection("missing-session");

    expect(mocks.querySSE).toHaveBeenCalledTimes(2);
  });

  it("restarts with the larger tail when consumers ask for more history", () => {
    acquireSessionConnection("session-1", 8);
    acquireSessionConnection("session-1", 12);

    expect(mocks.querySSE).toHaveBeenCalledTimes(2);
    expect(calls[1]?.url).toBe("stream:session-1:12");
  });

  it("uses one connection per session, not one global connection", () => {
    acquireSessionConnection("session-1", 8);
    acquireSessionConnection("session-2", 8);

    expect(mocks.querySSE).toHaveBeenCalledTimes(2);
    expect(calls.map((call) => call.url)).toEqual([
      "stream:session-1:8",
      "stream:session-2:8",
    ]);
  });

  it("applies a snapshot frame to the shared store", () => {
    acquireSessionConnection("session-1", 8);

    calls[0]?.config.handleMessage({
      protocolVersion: "3.0",
      frameType: "snapshot",
      topic: "conversation",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 3,
      sentAt: "2026-12-09T10:00:00.000Z",
      payload: {
        sessionId: "session-1",
        logEpoch: "epoch-1",
        seq: 3,
        watermark: 3,
        status: "RUNNING",
        rows: [
          {
            rowId: "llm:1",
            kind: "assistantText",
            status: "RUNNING",
            orderKey: 10,
            payload: { text: "hello" },
          },
        ],
        hasOlder: false,
      },
    });

    const projection = session("session-1");
    expect(projection?.logEpoch).toBe("epoch-1");
    expect(projection?.seq).toBe(3);
    expect(rowText(projection?.rowsById["llm:1"])).toBe("hello");
  });

  it("drops a REST snapshot that returns after the SSE snapshot", async () => {
    let resolveRest: (value: unknown) => void = () => undefined;
    mocks.getSnapshot.mockImplementation(
      () =>
        new Promise((resolve) => {
          resolveRest = resolve;
        })
    );
    acquireSessionConnection("session-1", 8);

    // SSE 快照先建立纪元，REST 冷快照随后才返回：不得覆盖。
    calls[0]?.config.handleMessage({
      protocolVersion: "3.0",
      frameType: "snapshot",
      topic: "conversation",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 3,
      sentAt: "2026-12-09T10:00:00.000Z",
      payload: {
        sessionId: "session-1",
        logEpoch: "epoch-1",
        seq: 3,
        watermark: 3,
        status: "RUNNING",
        rows: [
          {
            rowId: "llm:1",
            kind: "assistantText",
            status: "RUNNING",
            orderKey: 10,
            payload: { text: "live" },
          },
        ],
        hasOlder: false,
      },
    });
    resolveRest({
      sessionId: "session-1",
      logEpoch: "epoch-rest",
      seq: 1,
      watermark: 1,
      status: "COMPLETED",
      rows: [
        {
          rowId: "llm:1",
          kind: "assistantText",
          status: "COMPLETED",
          orderKey: 5_000_010,
          payload: { text: "stale rest" },
        },
      ],
      hasOlder: false,
    });
    await Promise.resolve();
    await Promise.resolve();

    const projection = session("session-1");
    expect(projection?.logEpoch).toBe("epoch-1");
    expect(projection?.seq).toBe(3);
    expect(rowText(projection?.rowsById["llm:1"])).toBe("live");
  });

  it("coalesces consecutive deltas into one store commit", () => {
    vi.useFakeTimers();
    acquireSessionConnection("session-1", 8);
    calls[0]?.config.handleMessage({
      protocolVersion: "3.0",
      frameType: "snapshot",
      topic: "conversation",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 3,
      sentAt: "2026-12-09T10:00:00.000Z",
      payload: {
        sessionId: "session-1",
        logEpoch: "epoch-1",
        seq: 3,
        watermark: 3,
        status: "RUNNING",
        rows: [
          {
            rowId: "llm:1",
            kind: "assistantText",
            status: "RUNNING",
            orderKey: 10,
            payload: { text: "hello" },
          },
        ],
        hasOlder: false,
      },
    });

    const delta = (seq: number, text: string) => ({
      protocolVersion: "3.0",
      frameType: "delta",
      topic: "conversation",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq,
      sentAt: "2026-12-09T10:00:01.000Z",
      payload: { op: "appendText", rowId: "llm:1", text },
    });
    calls[0]?.config.handleMessage(delta(4, "a"));
    calls[0]?.config.handleMessage(delta(5, "b"));

    // 未到帧合并窗口前不提交（rAF/兜底定时器均未触发）。
    expect(session("session-1")?.seq).toBe(3);

    vi.advanceTimersByTime(16);

    expect(session("session-1")?.seq).toBe(5);
    expect(rowText(session("session-1")?.rowsById["llm:1"])).toBe(
      "helloab"
    );
  });

  it("flushes terminal deltas immediately without frame coalescing", () => {
    vi.useFakeTimers();
    acquireSessionConnection("session-1", 8);
    calls[0]?.config.handleMessage({
      protocolVersion: "3.0",
      frameType: "snapshot",
      topic: "conversation",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 3,
      sentAt: "2026-12-09T10:00:00.000Z",
      payload: {
        sessionId: "session-1",
        logEpoch: "epoch-1",
        seq: 3,
        watermark: 3,
        status: "RUNNING",
        rows: [
          {
            rowId: "llm:1",
            kind: "assistantText",
            status: "RUNNING",
            orderKey: 10,
            payload: { text: "hello" },
          },
        ],
        hasOlder: false,
      },
    });

    // 普通增量先入队合并；终态增量到达时整队立即提交，终答与运行态
    // 收口同一帧，不等 rAF 窗口。
    calls[0]?.config.handleMessage({
      protocolVersion: "3.0",
      frameType: "delta",
      topic: "conversation",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 4,
      sentAt: "2026-12-09T10:00:01.000Z",
      payload: { op: "appendText", rowId: "llm:1", text: "!" },
    });
    expect(session("session-1")?.seq).toBe(3);

    calls[0]?.config.handleMessage({
      protocolVersion: "3.0",
      frameType: "delta",
      topic: "conversation",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 5,
      sentAt: "2026-12-09T10:00:01.000Z",
      payload: { op: "updateStatus", rowId: "llm:1", status: "COMPLETED" },
    });
    expect(session("session-1")?.seq).toBe(5);
    expect(rowText(session("session-1")?.rowsById["llm:1"])).toBe("hello!");
  });

  it("resubscribes with the applied watermark when a delta sequence is missed", () => {
    acquireSessionConnection("session-1", 8);
    calls[0]?.config.handleMessage({
      protocolVersion: "3.0",
      frameType: "snapshot",
      topic: "conversation",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 3,
      sentAt: "2026-12-09T10:00:00.000Z",
      payload: {
        sessionId: "session-1",
        logEpoch: "epoch-1",
        seq: 3,
        watermark: 3,
        status: "RUNNING",
        rows: [],
        hasOlder: false,
      },
    });

    calls[0]?.config.handleMessage({
      protocolVersion: "3.0",
      frameType: "delta",
      topic: "conversation",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 5,
      fromSeq: 4,
      toSeq: 5,
      sentAt: "2026-12-09T10:00:01.000Z",
      payload: { op: "appendText", rowId: "llm:1", text: "x" },
    });

    // 断档不猜：携已应用水位 epoch-1:3 重新订阅，服务端补 4、5 或回落快照。
    expect(mocks.querySSE).toHaveBeenCalledTimes(2);
    expect(calls[1]?.url).toBe("stream:session-1:8@epoch-1:3");
  });

  it("resyncs when another tab reports a newer watermark", () => {
    vi.useFakeTimers();
    acquireSessionConnection("session-1", 8);
    useConversationProjectionStore.getState().applySnapshot("session-1", {
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 2,
      watermark: 2,
      status: "RUNNING",
      rows: [],
      hasOlder: false,
      latestRequestId: null,
    });

    dispatchConversationProjectionProgress({
      clientId: "tab-b",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 3,
    });

    expect(mocks.querySSE).toHaveBeenCalledTimes(1);

    vi.advanceTimersByTime(200);

    expect(mocks.querySSE).toHaveBeenCalledTimes(2);
  });

  it("ignores an older watermark from another tab", () => {
    acquireSessionConnection("session-1", 8);
    useConversationProjectionStore.getState().applySnapshot("session-1", {
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 5,
      watermark: 5,
      status: "RUNNING",
      rows: [],
      hasOlder: false,
      latestRequestId: null,
    });

    dispatchConversationProjectionProgress({
      clientId: "tab-b",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 4,
    });

    expect(mocks.querySSE).toHaveBeenCalledTimes(1);
  });

  it("resyncs when another tab reports a different projection epoch", () => {
    vi.useFakeTimers();
    acquireSessionConnection("session-1", 8);
    useConversationProjectionStore.getState().applySnapshot("session-1", {
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 5,
      watermark: 5,
      status: "RUNNING",
      rows: [],
      hasOlder: false,
      latestRequestId: null,
    });

    dispatchConversationProjectionProgress({
      clientId: "tab-b",
      sessionId: "session-1",
      logEpoch: "epoch-2",
      seq: 1,
    });

    vi.advanceTimersByTime(200);

    expect(mocks.querySSE).toHaveBeenCalledTimes(2);
  });

  it("ignores progress for a session this tab has not opened", () => {
    acquireSessionConnection("session-1", 8);

    dispatchConversationProjectionProgress({
      clientId: "tab-b",
      sessionId: "session-2",
      logEpoch: "epoch-1",
      seq: 9,
    });

    expect(mocks.querySSE).toHaveBeenCalledTimes(1);
  });

  it("throttles remote resyncs and retries with the latest watermark", () => {
    vi.useFakeTimers();
    acquireSessionConnection("session-1", 8);
    useConversationProjectionStore.getState().applySnapshot("session-1", {
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 2,
      watermark: 2,
      status: "RUNNING",
      rows: [],
      hasOlder: false,
      latestRequestId: null,
    });

    dispatchConversationProjectionProgress({
      clientId: "tab-b",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 3,
    });
    dispatchConversationProjectionProgress({
      clientId: "tab-b",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 4,
    });

    vi.advanceTimersByTime(200);

    expect(mocks.querySSE).toHaveBeenCalledTimes(2);

    dispatchConversationProjectionProgress({
      clientId: "tab-b",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 5,
    });

    vi.advanceTimersByTime(1_000);

    expect(mocks.querySSE).toHaveBeenCalledTimes(3);
  });

  it("polls server status when RUNNING goes business-idle past 60s and resyncs on terminal", async () => {
    vi.useFakeTimers();
    mocks.getSessionStatus.mockResolvedValue({
      sessionId: "session-1",
      status: "SUCCESS",
    });
    acquireSessionConnection("session-1", 8);
    calls[0]?.config.handleOpen();
    calls[0]?.config.handleMessage({
      protocolVersion: "3.0",
      frameType: "snapshot",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 3,
      payload: {
        sessionId: "session-1",
        logEpoch: "epoch-1",
        seq: 3,
        status: "RUNNING",
        rows: [],
      },
    });
    expect(session("session-1")?.status).toBe("RUNNING");

    // 心跳续命连接，但不重置业务 idle：75 秒后必须对账。
    for (let i = 0; i < 3; i += 1) {
      await vi.advanceTimersByTimeAsync(25_000);
      calls[0]?.config.handleMessage({
        frameType: "heartbeat",
        sessionId: "session-1",
        seq: 3,
      });
    }
    await vi.advanceTimersByTimeAsync(1_000);

    expect(mocks.getSessionStatus).toHaveBeenCalledWith("session-1");
    // 服务端已终态：重开连接拉快照收尾，而不是继续假活。
    expect(mocks.querySSE).toHaveBeenCalledTimes(2);
  });

  it("does not resync while the server still reports RUNNING", async () => {
    vi.useFakeTimers();
    acquireSessionConnection("session-1", 8);
    calls[0]?.config.handleOpen();
    calls[0]?.config.handleMessage({
      protocolVersion: "3.0",
      frameType: "snapshot",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 3,
      payload: {
        sessionId: "session-1",
        logEpoch: "epoch-1",
        seq: 3,
        status: "RUNNING",
        rows: [],
      },
    });

    for (let i = 0; i < 4; i += 1) {
      await vi.advanceTimersByTimeAsync(25_000);
      calls[0]?.config.handleMessage({
        frameType: "heartbeat",
        sessionId: "session-1",
        seq: 3,
      });
    }

    expect(mocks.getSessionStatus).toHaveBeenCalled();
    expect(mocks.querySSE).toHaveBeenCalledTimes(1);
  });

  it("reconnects with the applied watermark and applies replayed deltas", () => {
    vi.useFakeTimers();
    acquireSessionConnection("session-1", 8);
    const snapshot = {
      protocolVersion: "3.0",
      frameType: "snapshot",
      topic: "conversation",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 3,
      sentAt: "2026-12-09T10:00:00.000Z",
      payload: {
        sessionId: "session-1",
        logEpoch: "epoch-1",
        seq: 3,
        watermark: 3,
        status: "RUNNING",
        rows: [
          {
            rowId: "llm:1",
            kind: "assistantText",
            status: "RUNNING",
            orderKey: 10,
            payload: { text: "hello" },
          },
        ],
        hasOlder: false,
      },
    };
    calls[0]?.config.handleMessage(snapshot);
    const delta = (seq: number, text: string) => ({
      protocolVersion: "3.0",
      frameType: "delta",
      topic: "conversation",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq,
      fromSeq: seq - 1,
      toSeq: seq,
      sentAt: "2026-12-09T10:00:01.000Z",
      payload: { op: "appendText", rowId: "llm:1", text },
    });
    calls[0]?.config.handleMessage(delta(4, "a"));
    vi.advanceTimersByTime(16);
    expect(session("session-1")?.seq).toBe(4);

    // 断线后按退避重连，URL 携已应用水位 epoch-1:4。
    calls[0]?.config.handleError(new Error("boom"));
    vi.advanceTimersByTime(1_000);
    expect(mocks.querySSE).toHaveBeenCalledTimes(2);
    expect(calls[1]?.url).toBe("stream:session-1:8@epoch-1:4");

    // 服务端只补增量不发快照：hello 同纪元 + 补发 5、6 后转实时。
    calls[1]?.config.handleMessage({
      protocolVersion: "3.0",
      frameType: "hello",
      topic: "conversation",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 6,
      payload: { connectionId: "conn-2", heartbeatMillis: 10_000 },
    });
    calls[1]?.config.handleMessage(delta(5, "b"));
    calls[1]?.config.handleMessage(delta(6, "c"));
    vi.advanceTimersByTime(16);
    expect(session("session-1")?.seq).toBe(6);
    expect(rowText(session("session-1")?.rowsById["llm:1"])).toBe("helloabc");
    expect(mocks.querySSE).toHaveBeenCalledTimes(2);
  });

  it("drops duplicate deltas instead of restarting", () => {
    vi.useFakeTimers();
    acquireSessionConnection("session-1", 8);
    calls[0]?.config.handleMessage({
      protocolVersion: "3.0",
      frameType: "snapshot",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 3,
      payload: {
        sessionId: "session-1",
        logEpoch: "epoch-1",
        seq: 3,
        status: "RUNNING",
        rows: [
          {
            rowId: "llm:1",
            kind: "assistantText",
            status: "RUNNING",
            orderKey: 10,
            payload: { text: "hello" },
          },
        ],
      },
    });
    const delta = {
      protocolVersion: "3.0",
      frameType: "delta",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 4,
      fromSeq: 3,
      toSeq: 4,
      payload: { op: "appendText", rowId: "llm:1", text: "a" },
    };
    calls[0]?.config.handleMessage(delta);
    calls[0]?.config.handleMessage(delta);
    vi.advanceTimersByTime(16);

    expect(session("session-1")?.seq).toBe(4);
    expect(rowText(session("session-1")?.rowsById["llm:1"])).toBe("helloa");
    expect(mocks.querySSE).toHaveBeenCalledTimes(1);
  });

  it("explicit resync and tail upgrade force a full snapshot without a base", () => {
    const handle = acquireSessionConnection("session-1", 8);
    calls[0]?.config.handleMessage({
      protocolVersion: "3.0",
      frameType: "snapshot",
      sessionId: "session-1",
      logEpoch: "epoch-1",
      seq: 3,
      payload: {
        sessionId: "session-1",
        logEpoch: "epoch-1",
        seq: 3,
        status: "RUNNING",
        rows: [],
      },
    });

    handle.requestResync();
    expect(calls[1]?.url).toBe("stream:session-1:8");

    acquireSessionConnection("session-1", 12);
    expect(calls[2]?.url).toBe("stream:session-1:12");
  });

  it("follower takeover reconnects with the forwarded watermark", async () => {
    const channels: Array<{
      onmessage: ((event: { data: unknown }) => void) | null;
      postMessage: (data: unknown) => void;
      close: () => void;
    }> = [];
    class TestBroadcastChannel {
      onmessage: ((event: { data: unknown }) => void) | null = null;
      constructor() {
        channels.push(this);
      }
      postMessage(): void {
        // leader 在另一个标签页，这里只记录通道供手动投递。
      }
      close(): void {
        // no-op
      }
    }
    let releaseOtherLeader: () => void = () => undefined;
    const locks = {
      request: async (
        _name: string,
        _options: unknown,
        callback: () => Promise<void>
      ): Promise<void> => {
        // 锁先被另一个标签页持有，本标签页排队当 follower；
        // 对方释放后回调执行，本标签页升级 leader。
        await new Promise<void>((resolve) => {
          releaseOtherLeader = resolve;
        });
        await callback();
      },
    };
    const realNavigator = globalThis.navigator;
    vi.stubGlobal("window", {
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
    });
    vi.stubGlobal("BroadcastChannel", TestBroadcastChannel);
    Object.defineProperty(globalThis, "navigator", {
      configurable: true,
      value: { locks },
    });
    try {
      acquireSessionConnection("session-1", 8);
      // 等选主宽限期过完，本标签页确认 follower 身份，不建真实连接。
      await new Promise((resolve) => setTimeout(resolve, 160));
      expect(mocks.querySSE).toHaveBeenCalledTimes(0);
      const channel = channels[channels.length - 1];
      const deliver = (frame: unknown) =>
        channel?.onmessage?.({ data: { type: "frame", from: "other-tab", frame } });
      deliver({
        protocolVersion: "3.0",
        frameType: "snapshot",
        sessionId: "session-1",
        logEpoch: "epoch-1",
        seq: 3,
        payload: {
          sessionId: "session-1",
          logEpoch: "epoch-1",
          seq: 3,
          status: "RUNNING",
          rows: [
            {
              rowId: "llm:1",
              kind: "assistantText",
              status: "RUNNING",
              orderKey: 10,
              payload: { text: "hello" },
            },
          ],
        },
      });
      deliver({
        protocolVersion: "3.0",
        frameType: "delta",
        sessionId: "session-1",
        logEpoch: "epoch-1",
        seq: 4,
        fromSeq: 3,
        toSeq: 4,
        payload: { op: "updateStatus", rowId: "llm:1", status: "COMPLETED" },
      });
      expect(session("session-1")?.seq).toBe(4);

      // leader 标签页关闭释放锁：follower 接任，携转发同步的水位建连。
      releaseOtherLeader();
      await new Promise((resolve) => setTimeout(resolve, 20));
      expect(mocks.querySSE).toHaveBeenCalledTimes(1);
      expect(calls[0]?.url).toBe("stream:session-1:8@epoch-1:4");
      // window 撤桩前先拆连接，监听解绑还要用 window。
      resetSessionConnectionsForTest();
    } finally {
      Object.defineProperty(globalThis, "navigator", {
        configurable: true,
        value: realNavigator,
      });
      vi.unstubAllGlobals();
    }
  });

  it("marks the connection interrupted after reconnect attempts are exhausted", async () => {
    vi.useFakeTimers();
    acquireSessionConnection("session-1", 8);
    for (let attempt = 0; attempt < 12; attempt += 1) {
      const call = calls[calls.length - 1];
      call?.config.handleError(new Error("boom"));
      await vi.advanceTimersByTimeAsync(20_000);
      if (session("session-1")?.connection === "error") break;
    }
    expect(session("session-1")?.connection).toBe("error");
    expect(session("session-1")?.error).toContain("boom");
  });
});
