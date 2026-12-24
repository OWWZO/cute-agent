import { describe, expect, it } from "vitest";

import type { ConversationRow } from "../protocol/rows";
import {
  buildTurnRenderUnits,
  type CachedTurnRenderUnit,
  isTurnRunSettled,
  resolveCanonicalRunSettled,
  resolveRunPresenceActive,
} from "./buildTurnRenderUnits";

function row(overrides: Record<string, unknown> = {}): ConversationRow {
  return {
    protocolVersion: "1.0",
    rowId: "row",
    entityId: "row",
    sessionId: "session-1",
    runId: "run-1",
    turnId: "turn-1",
    kind: "assistantText",
    status: "COMPLETED",
    orderKey: 10,
    createdAt: "2026-12-08T10:00:00.000Z",
    updatedAt: "2026-12-08T10:00:00.000Z",
    payload: {},
    ...overrides,
  } as unknown as ConversationRow;
}

describe("buildTurnRenderUnits", () => {
  it("groups only by turnId and keeps the server order", () => {
    const turns = buildTurnRenderUnits([
      row({
        rowId: "turn:1",
        kind: "userInput",
        orderKey: 1,
        payload: { text: "first question" },
      }),
      row({ rowId: "llm:1", orderKey: 2 }),
      row({
        rowId: "turn:2",
        kind: "userInput",
        orderKey: 100,
        turnId: "turn-2",
        runId: "run-2",
        payload: { text: "second question" },
      }),
      row({ rowId: "llm:2", orderKey: 101, turnId: "turn-2", runId: "run-2" }),
    ]);

    expect(turns.map((turn) => turn.turnId)).toEqual(["turn-1", "turn-2"]);
    expect(turns[0].userInput?.rowId).toBe("turn:1");
    expect(turns[0].rows.map((item) => item.rowId)).toEqual(["llm:1"]);
    expect(
      turns[1].userInput?.kind === "userInput"
        ? turns[1].userInput.payload.text
        : undefined
    ).toBe("second question");
  });

  it("treats a continuation run as the same turn", () => {
    const turns = buildTurnRenderUnits([
      row({ rowId: "llm:1", orderKey: 2 }),
      row({ rowId: "llm:resume", orderKey: 3, runId: "resume_1" }),
    ]);
    expect(turns).toHaveLength(1);
    expect(turns[0].rows.map((item) => item.rowId)).toEqual([
      "llm:1",
      "llm:resume",
    ]);
  });

  it("keeps the turn running when the server header is still running", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:t:header",
        kind: "turnHeader",
        status: "RUNNING",
        orderKey: 1,
        payload: {
          title: "写文件",
          state: "RUNNING",
          startedAt: "2026-12-09T10:00:00.000Z",
        },
      }),
      row({ rowId: "llm:1", status: "COMPLETED", orderKey: 2 }),
    ]);

    expect(turn.status).toBe("RUNNING");
    expect(turn.runStatus).toBe("RUNNING");
    expect(isTurnRunSettled(turn)).toBe(false);
  });

  it("settles only when the ledger run status is terminal too", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:t:header",
        kind: "turnHeader",
        status: "COMPLETED",
        orderKey: 1,
        payload: {
          title: "写文件",
          state: "COMPLETED",
          startedAt: "2026-12-09T10:00:00.000Z",
        },
      }),
      row({ rowId: "llm:1", status: "COMPLETED", orderKey: 2 }),
    ]);

    expect(turn.runStatus).toBe("COMPLETED");
    expect(isTurnRunSettled(turn)).toBe(true);
  });

  it("trusts the server state instead of inferring from body rows", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:t:header",
        kind: "turnHeader",
        status: "COMPLETED",
        orderKey: 1,
        payload: {
          title: "续跑",
          state: "COMPLETED",
          startedAt: "2026-12-09T10:00:00.000Z",
        },
      }),
      row({ rowId: "llm:1", status: "COMPLETED", orderKey: 2 }),
      row({
        rowId: "llm:resume",
        runId: "resume_1",
        status: "RUNNING",
        orderKey: 3,
      }),
    ]);

    expect(turn.runStatus).toBe("COMPLETED");
    // 后端在续跑开始时会把 turnHeader.state 重新打开；前端不再用
    // “body 里还有 RUNNING 行”去覆盖服务端结论。
    expect(turn.status).toBe("COMPLETED");
    expect(isTurnRunSettled(turn)).toBe(true);
  });

  it("keeps a turn running when its server header says running", () => {
    const turns = buildTurnRenderUnits([
      row({
        rowId: "turn:1:header",
        kind: "turnHeader",
        status: "RUNNING",
        orderKey: 1,
        payload: { state: "RUNNING" },
      }),
      row({ rowId: "tool:1", kind: "toolCall", orderKey: 2, status: "COMPLETED" }),
      row({ rowId: "tool:2", kind: "toolCall", orderKey: 3, status: "RUNNING" }),
    ]);
    expect(turns[0].status).toBe("RUNNING");
  });

  it("reads activeMs from the server instead of estimating from row timestamps", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:t:header",
        kind: "turnHeader",
        status: "COMPLETED",
        orderKey: 1,
        payload: {
          title: "写文件",
          state: "COMPLETED",
          startedAt: "2026-12-09T10:00:00.000Z",
          durationMs: 42_000,
          activeMs: 65_000,
        },
      }),
      row({
        rowId: "llm:1",
        orderKey: 2,
        createdAt: "2026-12-09T10:00:42.000Z",
        updatedAt: "2026-12-09T10:00:54.000Z",
      }),
    ]);

    expect(turn.durationMs).toBe(65_000);
  });

  it("parses work segments from the header", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:t:header",
        kind: "turnHeader",
        status: "COMPLETED",
        orderKey: 1,
        payload: {
          state: "COMPLETED",
          workSegments: [
            {
              runId: "req-1",
              state: "COMPLETED",
              startedAt: "2026-12-09T10:00:00.000Z",
              endedAt: "2026-12-09T10:00:30.000Z",
            },
            {
              runId: "resume_1",
              state: "WAITING_INPUT",
              startedAt: "2026-12-09T10:01:00.000Z",
            },
          ],
        },
      }),
      row({ rowId: "llm:1", orderKey: 2 }),
    ]);

    const segments = turn.workSegments ?? [];
    expect(segments).toHaveLength(2);
    expect(segments[1]).toMatchObject({
      runId: "resume_1",
      state: "WAITING_INPUT",
    });
  });

  it("reads the server run outcome instead of inferring it from rows", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:t:header",
        kind: "turnHeader",
        status: "CANCELLED",
        orderKey: 1,
        payload: {
          state: "CANCELLED",
          runOutcome: "stopped",
          startedAt: "2026-12-09T10:00:00.000Z",
        },
      }),
      row({ rowId: "llm:1", status: "CANCELLED", orderKey: 2 }),
    ]);

    expect(turn.outcome).toBe("stopped");
  });

  it("reads hasToolFailure from the server header without tool rows", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:t:header",
        kind: "turnHeader",
        status: "COMPLETED",
        orderKey: 1,
        payload: {
          state: "COMPLETED",
          runOutcome: "success",
          hasToolFailure: true,
        },
      }),
      row({ rowId: "llm:final", orderKey: 2 }),
    ]);

    expect(turn.status).toBe("COMPLETED");
    expect(turn.outcome).toBe("success");
    expect(turn.hasToolFailure).toBe(true);
  });

  it("falls back to loaded tool rows when the header lacks hasToolFailure", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:t:header",
        kind: "turnHeader",
        status: "COMPLETED",
        orderKey: 1,
        payload: { state: "COMPLETED", runOutcome: "success" },
      }),
      row({
        rowId: "tool:1",
        kind: "toolCall",
        status: "FAILED",
        orderKey: 2,
        payload: {
          status: "error",
          error: { message: "ENOENT: no such file" },
        },
      }),
      row({ rowId: "llm:final", orderKey: 3 }),
    ]);

    expect(turn.hasToolFailure).toBe(true);
  });

  it("does not let a stale RUNNING header payload reopen a terminal turn", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:t:header",
        kind: "turnHeader",
        status: "FAILED",
        orderKey: 1,
        payload: {
          state: "RUNNING",
          workSegments: [{ runId: "run-1", state: "FAILED" }],
        },
      }),
      row({ rowId: "llm:1", status: "FAILED", orderKey: 2 }),
    ]);

    expect(turn.status).toBe("FAILED");
    expect(turn.runStatus).toBe("FAILED");
    expect(isTurnRunSettled(turn)).toBe(true);
  });

  it("keeps a continuation reopen running when the latest segment runs", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:t:header",
        kind: "turnHeader",
        status: "COMPLETED",
        orderKey: 1,
        payload: {
          state: "RUNNING",
          workSegments: [
            { runId: "run-1", state: "COMPLETED" },
            { runId: "resume_1", state: "RUNNING" },
          ],
        },
      }),
      row({ rowId: "llm:resume", runId: "resume_1", status: "RUNNING", orderKey: 2 }),
    ]);

    expect(turn.status).toBe("RUNNING");
    expect(isTurnRunSettled(turn)).toBe(false);
  });

  it("reuses the same unit object while the turn revision is unchanged", () => {
    const cache = new Map<string, CachedTurnRenderUnit>();
    const rows = [row({ rowId: "llm:1", orderKey: 2 })];
    const revisions = { "turn-1": 1 };

    const first = buildTurnRenderUnits(rows, { cache, revisions });
    const second = buildTurnRenderUnits(rows, { cache, revisions });

    expect(second[0]).toBe(first[0]);
  });

  it("replaces only the turn whose revision changed", () => {
    const cache = new Map<string, CachedTurnRenderUnit>();
    const firstRows = [
      row({ rowId: "llm:1", orderKey: 2 }),
      row({
        rowId: "llm:2",
        orderKey: 102,
        turnId: "turn-2",
        runId: "run-2",
      }),
    ];
    const first = buildTurnRenderUnits(firstRows, {
      cache,
      revisions: { "turn-1": 1, "turn-2": 1 },
    });

    const second = buildTurnRenderUnits(
      [
        row({
          rowId: "llm:1",
          orderKey: 2,
          updatedAt: "2026-12-08T10:00:05.000Z",
          payload: { text: "hello again" },
        }),
        firstRows[1],
      ],
      {
        cache,
        revisions: { "turn-1": 2, "turn-2": 1 },
      }
    );

    expect(second[0]).not.toBe(first[0]);
    expect(second[1]).toBe(first[1]);
  });
});

describe("resolveCanonicalRunSettled", () => {
  it("settles from the canonical last turn without any legacy chatList", () => {
    expect(
      resolveCanonicalRunSettled({
        ready: true,
        lastTurn: { status: "COMPLETED", runStatus: "COMPLETED" },
      })
    ).toBe(true);
  });

  it("does not wait for control.canStop to flip after the final answer lands", () => {
    // 动效审计问题 2：终答已落账、canStop 快照迟到时运行态必须同帧收口，
    // 收口判定里根本不再有 canStop 这个输入。
    expect(
      resolveCanonicalRunSettled({
        ready: true,
        lastTurn: { status: "FAILED", runStatus: "FAILED" },
      })
    ).toBe(true);
    expect(
      resolveCanonicalRunSettled({
        ready: false,
        lastTurn: { status: "COMPLETED", runStatus: "COMPLETED" },
      })
    ).toBe(false);
  });
});

describe("resolveRunPresenceActive", () => {
  const base = {
    canStop: false,
    hasControlSnapshot: true,
    streamLoading: false,
    hasPendingSubmit: false,
  };

  it("terminal ledger turn wins over lagging canStop/streamLoading snapshots", () => {
    expect(
      resolveRunPresenceActive({
        ...base,
        canStop: true,
        streamLoading: true,
        lastTurn: { status: "COMPLETED", runStatus: "COMPLETED" },
      })
    ).toBe(false);
  });

  it("running or waiting ledger turn is active even before canStop arrives", () => {
    expect(
      resolveRunPresenceActive({
        ...base,
        lastTurn: { status: "RUNNING", runStatus: "RUNNING" },
      })
    ).toBe(true);
    expect(
      resolveRunPresenceActive({
        ...base,
        lastTurn: { status: "WAITING_INPUT", runStatus: "WAITING_INPUT" },
      })
    ).toBe(true);
  });

  it("pending submit is active before the ledger reconciles, even over a settled turn", () => {
    expect(
      resolveRunPresenceActive({
        ...base,
        hasPendingSubmit: true,
        lastTurn: { status: "COMPLETED", runStatus: "COMPLETED" },
      })
    ).toBe(true);
  });

  it("falls back to control/stream only when there is no turn yet", () => {
    expect(resolveRunPresenceActive({ ...base, canStop: true })).toBe(true);
    // 有 control 快照且 canStop=false：迟到的 streamLoading 不拉回 busy。
    expect(resolveRunPresenceActive({ ...base, streamLoading: true })).toBe(false);
    expect(
      resolveRunPresenceActive({
        ...base,
        hasControlSnapshot: false,
        streamLoading: true,
      })
    ).toBe(true);
    expect(resolveRunPresenceActive(base)).toBe(false);
  });
});
