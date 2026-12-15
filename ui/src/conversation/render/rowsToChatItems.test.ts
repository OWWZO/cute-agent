import { describe, expect, it } from "vitest";

import {
  CONVERSATION_PROTOCOL_VERSION,
  type ConversationRow,
} from "../protocol/rows";
import type { TurnRenderUnit } from "./buildTurnRenderUnits";
import { conversationUnitsToTurnSummaries } from "./rowsToChatItems";

function row(
  kind: ConversationRow["kind"],
  payload: Record<string, unknown>,
  overrides?: Partial<ConversationRow>
): ConversationRow {
  return {
    protocolVersion: CONVERSATION_PROTOCOL_VERSION,
    rowId: `${kind}:1`,
    entityId: `${kind}:1`,
    sessionId: "session-1",
    runId: "req-1",
    turnId: "turn-1",
    status: "COMPLETED",
    orderKey: 0,
    createdAt: "2026-12-11T00:00:00.000Z",
    updatedAt: "2026-12-11T00:00:00.000Z",
    kind,
    payload,
    ...overrides,
  } as ConversationRow;
}

function unit(rows: ConversationRow[]): TurnRenderUnit {
  const userInput = rows.find((item) => item.kind === "userInput");
  return {
    key: "turn-1",
    turnId: "turn-1",
    runId: "req-1",
    userInput,
    rows,
    runStatus: "COMPLETED",
    status: "COMPLETED",
    outcome: "success",
    startedAt: "2026-12-11T00:00:00.000Z",
  };
}

describe("conversationUnitsToTurnSummaries", () => {
  it("产出轮次身份、任务树与结论，不再要求完整 ChatItem", () => {
    const [summary] = conversationUnitsToTurnSummaries(
      [
        unit([
          row("userInput", { text: "查一下杭州天气", accepted: true }),
          row(
            "toolCall",
            {
              messageType: "tool_result",
              toolCallId: "call-1",
              toolName: "search",
              output: "晴",
            },
            { rowId: "tool:call-1" }
          ),
          row("assistantText", { text: "杭州今天晴。", phase: "final" }),
        ]),
      ],
      "session-1"
    );

    expect(summary).toMatchObject({
      sessionId: "session-1",
      requestId: "req-1",
      query: "查一下杭州天气",
      loading: false,
      metrics: { status: "SUCCESS" },
    });
    expect(summary.tasks).toHaveLength(1);
    expect(summary.tasks[0][0]).toMatchObject({ toolName: "search" });
    expect(summary.conclusion).toMatchObject({
      messageType: "agent_stream",
      result: "杭州今天晴。",
    });
  });

  it("没有终答行时不伪造结论", () => {
    const [summary] = conversationUnitsToTurnSummaries(
      [unit([row("userInput", { text: "在吗", accepted: true })])],
      "session-1"
    );

    expect(summary.conclusion).toBeUndefined();
    expect(summary.tasks).toEqual([]);
  });

  it("不把没有 URL 的 artifact 行注入任务树", () => {
    const [summary] = conversationUnitsToTurnSummaries(
      [
        unit([
          row("userInput", { text: "截个图", accepted: true }),
          row(
            "artifact",
            {
              path: "hw8-detail.png",
              title: "hw8-detail.png",
            },
            { rowId: "artifact:browser-shot" }
          ),
          row(
            "artifact",
            {
              path: "reports/报告.pdf",
              title: "报告.pdf",
              previewUrl: "https://files.example.com/reports/report.pdf",
              downloadUrl: "https://oss.example.com/reports/report.pdf",
            },
            { rowId: "artifact:doc-1" }
          ),
        ]),
      ],
      "session-1"
    );

    expect(summary.tasks).toHaveLength(1);
    expect(summary.tasks[0]).toHaveLength(1);
    expect(summary.tasks[0][0]).toMatchObject({
      messageType: "file",
      fileInfo: [{ fileName: "报告.pdf" }],
    });
  });
});
