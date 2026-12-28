import { describe, expect, it } from "vitest";

import { reuseStableSessionObjects } from "./useRecentSessions";

const base = {
  sessionId: "s1",
  title: "会话一",
  status: "SUCCESS",
  latestQueryText: "问题",
  runCount: 1,
  finishedRunCount: 1,
  failedRunCount: 0,
  startedAt: "2026-01-01T00:00:00",
  lastActiveAt: "2026-01-01T00:00:00",
};

describe("reuseStableSessionObjects", () => {
  it("整表字段没变时返回旧数组引用，刷新不触发列表重渲染", () => {
    const previous = [base, { ...base, sessionId: "s2", title: "会话二" }];
    const next = previous.map((session) => ({ ...session }));
    expect(reuseStableSessionObjects(previous, next)).toBe(previous);
  });

  it("只有变化的行换新对象，未变行复用旧引用", () => {
    const other = { ...base, sessionId: "s2", title: "会话二" };
    const previous = [base, other];
    const changed = { ...base, status: "RUNNING" };
    const result = reuseStableSessionObjects(previous, [
      changed,
      { ...other },
    ]);
    expect(result).not.toBe(previous);
    expect(result[0]).toBe(changed);
    expect(result[1]).toBe(other);
  });

  it("顺序变化时不返回旧数组，但对象仍复用", () => {
    const other = { ...base, sessionId: "s2", title: "会话二" };
    const previous = [base, other];
    const result = reuseStableSessionObjects(previous, [
      { ...other },
      { ...base },
    ]);
    expect(result).not.toBe(previous);
    expect(result[0]).toBe(other);
    expect(result[1]).toBe(base);
  });
});
