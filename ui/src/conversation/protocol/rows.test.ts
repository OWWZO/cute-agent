import { describe, expect, it } from "vitest";
import {
  compareConversationRows,
  isConversationRowKind,
  normalizeConversationRow,
  normalizeConversationSessionState,
  sortConversationRows,
  type ConversationRow,
} from "./rows";

function row(overrides: Record<string, unknown> = {}): ConversationRow {
  return {
    protocolVersion: "2.0",
    rowId: "assistant:llm:42",
    entityId: "llm:42",
    sessionId: "session-fixture",
    runId: "run-fixture",
    turnId: "turn-fixture",
    assistantResponseId: "llm:42",
    kind: "assistantText",
    status: "COMPLETED",
    orderKey: 10,
    createdAt: "2026-12-01T10:00:00.000Z",
    updatedAt: "2026-12-01T10:00:01.000Z",
    payload: { text: "fixture assistant text", phase: "final" },
    ...overrides,
  } as unknown as ConversationRow;
}

function assistantText(row?: ConversationRow | null): string | undefined {
  return row?.kind === "assistantText" ? row.payload.text : undefined;
}

function unknownKind(row?: ConversationRow | null): string | null | undefined {
  return row?.kind === "systemNotice" ? row.payload.unknownKind : undefined;
}

describe("conversation row protocol", () => {
  it("keeps known rows unchanged", () => {
    const normalized = normalizeConversationRow(row());
    expect(normalized?.kind).toBe("assistantText");
    expect(assistantText(normalized)).toBe("fixture assistant text");
  });

  it("degrades unknown kind to systemNotice and keeps the raw kind", () => {
    const normalized = normalizeConversationRow(
      row({ kind: "futureRowKind" as ConversationRow["kind"] })
    );
    expect(normalized?.kind).toBe("systemNotice");
    expect(unknownKind(normalized)).toBe("futureRowKind");
    expect(normalized?.rowId).toBe("assistant:llm:42");
  });

  it("drops rows without rowId", () => {
    expect(normalizeConversationRow({ kind: "assistantText" })).toBeNull();
    expect(normalizeConversationRow(null)).toBeNull();
  });

  it("treats unknown status as running instead of success", () => {
    const normalized = normalizeConversationRow(
      row({ status: "NOT_A_STATUS" as ConversationRow["status"] })
    );
    expect(normalized?.status).toBe("RUNNING");
  });

  it("sorts by orderKey then rowId so ordering is stable", () => {
    const rows = [
      row({ rowId: "b", orderKey: 2 }),
      row({ rowId: "a", orderKey: 2 }),
      row({ rowId: "c", orderKey: 1 }),
    ];
    expect(sortConversationRows(rows).map((item) => item.rowId)).toEqual([
      "c",
      "a",
      "b",
    ]);
    expect(compareConversationRows(rows[0], rows[1])).toBeGreaterThan(0);
  });

  it("recognises exactly the ten frozen kinds", () => {
    expect(isConversationRowKind("subagent")).toBe(true);
    expect(isConversationRowKind("task")).toBe(false);
  });

  it("keeps only valid queue items and drops unknown states", () => {
    const state = normalizeConversationSessionState({
      control: { phase: "running" },
      queue: {
        items: [
          {
            itemId: "7",
            clientMessageId: "client-7",
            state: "PENDING",
            preview: "排队消息",
            createdAt: "2026-12-09T10:00:00.000Z",
            canCancel: true,
            canResume: false,
          },
          { itemId: "8", state: "DELIVERED" },
          { state: "PENDING" },
        ],
      },
    });

    expect(state?.queue.items).toEqual([
      {
        itemId: "7",
        clientMessageId: "client-7",
        state: "PENDING",
        preview: "排队消息",
        createdAt: "2026-12-09T10:00:00.000Z",
        canCancel: true,
        canResume: false,
        canRetry: false,
        attemptCount: 0,
        lastErrorCode: null,
        lastErrorMsg: null,
      },
    ]);
  });

  it("keeps failed queue items with retry metadata", () => {
    const state = normalizeConversationSessionState({
      control: { phase: "idle" },
      queue: {
        items: [
          {
            itemId: "9",
            state: "FAILED",
            preview: "失败消息",
            canCancel: true,
            canRetry: true,
            attemptCount: 3,
            lastErrorCode: "LLM_THINK_FAILED",
            lastErrorMsg: "大模型请求失败",
          },
        ],
      },
    });

    expect(state?.queue.items[0]).toMatchObject({
      itemId: "9",
      state: "FAILED",
      canRetry: true,
      attemptCount: 3,
      lastErrorCode: "LLM_THINK_FAILED",
      lastErrorMsg: "大模型请求失败",
    });
  });
});
