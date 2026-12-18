import { describe, expect, it } from "vitest";

import { mergeRecentSessions } from "./homeState";

function sessionItem(
  sessionId: string,
  lastActiveAt: string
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
  };
}

describe("mergeRecentSessions", () => {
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
});
