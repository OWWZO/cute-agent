import { describe, expect, it } from "vitest";

import {
  mergeRecentSessions,
  preserveTerminalSessionStatus,
} from "./homeState";

function sessionItem(
  sessionId: string,
  lastActiveAt: string,
  overrides?: Partial<CHAT.ConversationSessionItem>
): CHAT.ConversationSessionItem {
  return {
    sessionId,
    title: sessionId,
    status: "SUCCESS",
    latestQueryText: "",
    runCount: 1,
    finishedRunCount: 1,
    failedRunCount: 0,
    startedAt: lastActiveAt,
    lastActiveAt,
    ...overrides,
  };
}

describe("mergeRecentSessions", () => {
  it("置顶段在前、段内按置顶时刻倒序，压过活跃时间", () => {
    const remoteSessions = [
      sessionItem("recent", "2026-12-18T10:00:00.000Z"),
      sessionItem("pinned-a", "2026-12-10T10:00:00.000Z", {
        pinnedAt: "2026-12-18T09:00:00.000Z",
      }),
      sessionItem("pinned-b", "2026-12-09T10:00:00.000Z", {
        pinnedAt: "2026-12-18T11:00:00.000Z",
      }),
    ];
    expect(
      mergeRecentSessions(remoteSessions, []).map((session) => session.sessionId)
    ).toEqual(["pinned-b", "pinned-a", "recent"]);
  });

  it("本地快照不携带 pinnedAt 时以服务端为准，取消置顶不被本地复活", () => {
    const remoteSessions = [
      sessionItem("a", "2026-12-18T10:00:00.000Z", { pinnedAt: null }),
    ];
    const localSessions = [
      sessionItem("a", "2026-12-18T10:00:00.000Z", {
        pinnedAt: "2026-12-18T11:00:00.000Z",
      }),
    ];
    expect(mergeRecentSessions(remoteSessions, localSessions)[0]?.pinnedAt).toBeNull();
  });

  it("只打开旧会话时保持服务端顺序，不把本地缓存条目置顶", () => {
    const remoteSessions = [
      sessionItem("recent", "2026-12-18T10:00:00.000Z"),
      sessionItem("middle", "2026-12-18T09:00:00.000Z"),
      sessionItem("old", "2026-12-18T08:00:00.000Z"),
    ];
    const localSessions = [
      sessionItem("old", "2026-12-18T08:00:00.000Z"),
    ];

    expect(
      mergeRecentSessions(remoteSessions, localSessions).map(
        (session) => session.sessionId
      )
    ).toEqual(["recent", "middle", "old"]);
  });

  it("给旧会话发消息后按最新活动时间置顶", () => {
    const remoteSessions = [
      sessionItem("recent", "2026-12-18T10:00:00.000Z"),
      sessionItem("old", "2026-12-18T08:00:00.000Z"),
    ];
    const localSessions = [
      sessionItem("old", "2026-12-18T11:00:00.000Z"),
    ];

    expect(
      mergeRecentSessions(remoteSessions, localSessions).map(
        (session) => session.sessionId
      )
    ).toEqual(["old", "recent"]);
  });

  it("本地旧快照不会覆盖服务端更新的活跃时间", () => {
    const remoteSessions = [
      sessionItem("recent", "2026-12-18T10:00:00.000Z"),
      sessionItem("old", "2026-12-18T09:00:00.000Z"),
    ];
    const localSessions = [
      sessionItem("old", "2026-12-18T08:00:00.000Z"),
    ];

    expect(
      mergeRecentSessions(remoteSessions, localSessions).map(
        (session) => session.sessionId
      )
    ).toEqual(["recent", "old"]);
  });

  it("服务端终态覆盖本地乐观 RUNNING，蓝点随之消失", () => {
    const remoteSessions = [
      sessionItem("s1", "2026-12-18T10:05:00.000Z", {
        status: "SUCCESS",
        runCount: 2,
        finishedRunCount: 2,
      }),
    ];
    const localSessions = [
      sessionItem("s1", "2026-12-18T10:00:00.000Z", {
        status: "RUNNING",
        runCount: 1,
        finishedRunCount: 1,
      }),
    ];

    const merged = mergeRecentSessions(remoteSessions, localSessions);
    expect(merged[0]?.status).toBe("SUCCESS");
    expect(merged[0]?.finishedRunCount).toBe(2);
  });

  it("服务端 FAILED 终态覆盖本地 RUNNING 并带回错误码", () => {
    const remoteSessions = [
      sessionItem("s1", "2026-12-18T10:05:00.000Z", {
        status: "FAILED",
        latestErrorCode: "SERVER_ERROR",
        failedRunCount: 1,
        finishedRunCount: 0,
      }),
    ];
    const localSessions = [
      sessionItem("s1", "2026-12-18T10:00:00.000Z", { status: "RUNNING" }),
    ];

    const merged = mergeRecentSessions(remoteSessions, localSessions);
    expect(merged[0]?.status).toBe("FAILED");
    expect(merged[0]?.latestErrorCode).toBe("SERVER_ERROR");
    expect(merged[0]?.failedRunCount).toBe(1);
  });

  it("服务端滞后的 RUNNING 不覆盖本地终态，不闪回运行中", () => {
    const remoteSessions = [
      sessionItem("s1", "2026-12-18T10:00:00.000Z", { status: "RUNNING" }),
    ];
    const localSessions = [
      sessionItem("s1", "2026-12-18T10:05:00.000Z", { status: "SUCCESS" }),
    ];

    expect(mergeRecentSessions(remoteSessions, localSessions)[0]?.status).toBe(
      "SUCCESS"
    );
  });

  it("本地与服务端同为 RUNNING 时保持运行中", () => {
    const remoteSessions = [
      sessionItem("s1", "2026-12-18T10:05:00.000Z", { status: "RUNNING" }),
    ];
    const localSessions = [
      sessionItem("s1", "2026-12-18T10:00:00.000Z", { status: "RUNNING" }),
    ];

    expect(mergeRecentSessions(remoteSessions, localSessions)[0]?.status).toBe(
      "RUNNING"
    );
  });

  it("服务端非终态不覆盖本地 RUNNING", () => {
    const remoteSessions = [
      sessionItem("s1", "2026-12-18T10:05:00.000Z", {
        status: "WAITING_INPUT",
      }),
    ];
    const localSessions = [
      sessionItem("s1", "2026-12-18T10:00:00.000Z", { status: "RUNNING" }),
    ];

    expect(mergeRecentSessions(remoteSessions, localSessions)[0]?.status).toBe(
      "RUNNING"
    );
  });

  it("渠道会话同样适用服务端终态纠偏", () => {
    const remoteSessions = [
      sessionItem("s1", "2026-12-18T10:05:00.000Z", {
        status: "STOPPED",
        bindingId: 7,
        channelChatType: "C2C",
        visitorLabel: "访客 a1b2",
      }),
    ];
    const localSessions = [
      sessionItem("s1", "2026-12-18T10:00:00.000Z", { status: "RUNNING" }),
    ];

    const merged = mergeRecentSessions(remoteSessions, localSessions);
    expect(merged[0]?.status).toBe("STOPPED");
    expect(merged[0]?.bindingId).toBe(7);
  });

  it("仅本地新会话按活跃时间参与排序", () => {
    const remoteSessions = [
      sessionItem("recent", "2026-12-18T10:00:00.000Z"),
    ];
    const localSessions = [
      sessionItem("new-local", "2026-12-18T11:00:00.000Z"),
    ];

    expect(
      mergeRecentSessions(remoteSessions, localSessions).map(
        (session) => session.sessionId
      )
    ).toEqual(["new-local", "recent"]);
  });

  it("同一轮次的迟到 RUNNING 不覆盖已确认终态", () => {
    const previous = sessionItem("s1", "2026-12-18T10:00:00.000Z", {
      status: "SUCCESS",
      runCount: 2,
    });
    const incoming = sessionItem("s1", "2026-12-18T10:00:00.000Z", {
      status: "RUNNING",
      runCount: 2,
    });

    expect(preserveTerminalSessionStatus(previous, incoming).status).toBe(
      "SUCCESS"
    );
  });

  it("更高 runCount 的新一轮允许重新进入 RUNNING", () => {
    const previous = sessionItem("s1", "2026-12-18T10:00:00.000Z", {
      status: "SUCCESS",
      runCount: 2,
    });
    const incoming = sessionItem("s1", "2026-12-18T10:05:00.000Z", {
      status: "RUNNING",
      runCount: 3,
    });

    expect(preserveTerminalSessionStatus(previous, incoming).status).toBe(
      "RUNNING"
    );
  });
});
