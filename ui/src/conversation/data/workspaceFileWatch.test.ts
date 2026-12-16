import { describe, expect, it } from "vitest";

import {
  normalizeWatchPath,
  parentWatchDirectory,
  readWorkspaceWatchNotice,
} from "./workspaceFileWatch";

describe("workspaceFileWatch", () => {
  it("解析 workspace.watch 通知并规范化相对路径", () => {
    const event = readWorkspaceWatchNotice({
      kind: "workspace.watch",
      payload: {
        kind: "workspace.watch",
        source: "watcher",
        rootSessionId: "root-1",
        sessionId: "view-1",
        watchId: "watch-1",
        dirPath: "./reports/",
        changedPath: "reports\\summary.pdf",
        eventType: "changed",
      },
    });

    expect(event).toMatchObject({
      kind: "workspace.watch",
      source: "watcher",
      rootSessionId: "root-1",
      sessionId: "view-1",
      watchId: "watch-1",
      dirPath: "reports",
      changedPath: "reports/summary.pdf",
      eventType: "changed",
      invalidated: false,
    });
  });

  it("invalidated 标记优先于 eventType，并忽略未知 kind", () => {
    expect(
      readWorkspaceWatchNotice({
        kind: "workspace.watch",
        payload: {
          kind: "workspace.watch",
          dirPath: "reports",
          eventType: "changed",
          invalidated: true,
        },
      })
    ).toMatchObject({ eventType: "invalidated", invalidated: true });
    expect(
      readWorkspaceWatchNotice({ kind: "unknown.notice", payload: {} })
    ).toBeNull();
    expect(parentWatchDirectory("reports/2026/summary.pdf")).toBe("reports/2026");
    expect(normalizeWatchPath("/root//file.txt")).toBe("root/file.txt");
  });

  it("解析统一变更类型与 RESYNC 信号", () => {
    const event = readWorkspaceWatchNotice({
      kind: "workspace.watch",
      payload: {
        kind: "workspace.watch",
        provider: "local",
        dirPath: "reports",
        changeKind: "RESYNC",
        sequence: 12,
        occurredAt: 1760000000000,
        eventType: "invalidated",
        invalidated: true,
      },
    });

    expect(event).toMatchObject({
      provider: "local",
      changeKind: "RESYNC",
      sequence: 12,
      occurredAt: 1760000000000,
      resync: true,
      invalidated: true,
    });
  });
});
