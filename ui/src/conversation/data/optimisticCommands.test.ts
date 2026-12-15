import { describe, expect, it } from "vitest";

import {
  CONVERSATION_PROTOCOL_VERSION,
  type ConversationRow,
} from "../protocol/rows";
import {
  type OptimisticCommand,
  buildOptimisticRows,
  reconcileOptimisticCommands,
} from "./optimisticCommands";

const command: OptimisticCommand = {
  commandId: "cmd-1",
  requestId: "req-1",
  sessionId: "s1",
  text: "帮我跑一个长任务",
  createdAt: Date.parse("2026-12-16T10:00:00.000Z"),
  interrupted: false,
};

function canonicalInputRow(turnId: string): ConversationRow {
  return {
    protocolVersion: CONVERSATION_PROTOCOL_VERSION,
    rowId: `turn:${turnId}`,
    entityId: `turn:${turnId}`,
    sessionId: "s1",
    runId: turnId,
    turnId,
    status: "COMPLETED",
    orderKey: 10,
    createdAt: "2026-12-16T10:00:01.000Z",
    updatedAt: "2026-12-16T10:00:01.000Z",
    kind: "userInput",
    payload: { text: "帮我跑一个长任务", accepted: true },
  };
}

describe("optimisticCommands", () => {
  it("提交后立刻生成一个可展示的临时轮次", () => {
    const rows = buildOptimisticRows([command], [], "s1");

    expect(rows.map((row) => row.kind)).toEqual(["turnHeader", "userInput"]);
    expect(rows.every((row) => row.turnId === "req-1")).toBe(true);
    expect(rows[0].status).toBe("RUNNING");
    if (rows[0].kind === "turnHeader") {
      expect(rows[0].payload.runOutcome).toBe("running");
      expect(rows[0].payload.closed).toBe(false);
    }
  });

  it("快照出现同一 turnId 后回收占位，不产生第二条用户消息", () => {
    const next = reconcileOptimisticCommands(
      { "cmd-1": command },
      "s1",
      [canonicalInputRow("req-1")],
      null
    );

    expect(next).toEqual({});
  });

  it("服务端以队列项确认时同样回收", () => {
    const next = reconcileOptimisticCommands(
      { "cmd-1": command },
      "s1",
      [],
      {
        control: {
          phase: "running",
          canStop: true,
          stopState: "stoppable",
          lastError: null,
        },
        queue: {
          items: [
            {
              itemId: "q1",
              clientMessageId: "req-1",
              state: "PENDING",
              preview: "帮我跑一个长任务",
              createdAt: "2026-12-16T10:00:01.000Z",
              canCancel: true,
              canResume: false,
              canRetry: false,
              attemptCount: 0,
              lastErrorCode: null,
              lastErrorMsg: null,
            },
          ],
          autoDrain: true,
          pauseReason: null,
        },
        pendingInteractions: [],
        subagents: {
          revision: 0,
          childSessionIds: [],
          running: [],
          endedTotal: 0,
          degraded: false,
        },
        backgroundWorks: [],
        plan: null,
        contextUsage: null,
        inputRouting: {
          mode: "enqueue",
          reasonCode: null,
          queueSize: 1,
        },
      }
    );

    expect(next).toEqual({});
  });

  it("队列项的 itemId 与 optimistic runId 一致时也能回收", () => {
    const next = reconcileOptimisticCommands(
      { "cmd-1": command },
      "s1",
      [],
      {
        control: {
          phase: "running",
          canStop: true,
          stopState: "stoppable",
          lastError: null,
        },
        queue: {
          items: [
            {
              itemId: "req-1",
              clientMessageId: "inject-1",
              state: "PENDING",
              preview: "帮我跑一个长任务",
              createdAt: "2026-12-16T10:00:01.000Z",
              canCancel: true,
              canResume: false,
              canRetry: false,
              attemptCount: 0,
              lastErrorCode: null,
              lastErrorMsg: null,
            },
          ],
          autoDrain: true,
          pauseReason: null,
        },
        pendingInteractions: [],
        subagents: {
          revision: 0,
          childSessionIds: [],
          running: [],
          endedTotal: 0,
          degraded: false,
        },
        backgroundWorks: [],
        plan: null,
        contextUsage: null,
        inputRouting: {
          mode: "guide",
          reasonCode: null,
          queueSize: 1,
        },
      }
    );

    expect(next).toEqual({});
  });

  it("停止后保持同一轮次身份，只把状态收敛为 stopped", () => {
    const rows = buildOptimisticRows(
      [{ ...command, interrupted: true }],
      [],
      "s1"
    );

    expect(rows.map((row) => row.turnId)).toEqual(["req-1", "req-1"]);
    expect(rows[0].status).toBe("CANCELLED");
    expect(rows[0].kind).toBe("turnHeader");
    if (rows[0].kind === "turnHeader") {
      expect(rows[0].payload.runOutcome).toBe("stopped");
      expect(rows[0].payload.closed).toBe(true);
    }
  });

  it("临时轮次按原始提交时间排序，而不是水合时刻", () => {
    const rows = buildOptimisticRows(
      [
        { ...command, commandId: "cmd-late", requestId: "req-late", text: "后发", createdAt: 2000 },
        { ...command, commandId: "cmd-early", requestId: "req-early", text: "先发", createdAt: 1000 },
      ],
      [],
      "s1"
    );

    const userInputs = rows.filter((row) => row.kind === "userInput");
    expect(userInputs.map((row) => row.runId)).toEqual(["req-early", "req-late"]);
  });
});
