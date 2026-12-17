import { describe, expect, it } from "vitest";

import type { TurnRenderUnit } from "@/conversation/render/buildTurnRenderUnits";
import type { ConversationRow } from "@/conversation/protocol/rows";
import { findAgentCardByToolCallId } from "./index";

function subagentRow(payload: Record<string, unknown>): ConversationRow {
  return {
    protocolVersion: "1.0",
    rowId: "row-agent",
    entityId: "row-agent",
    sessionId: "session-1",
    runId: "req-1",
    turnId: "req-1",
    kind: "subagent",
    status: "RUNNING",
    orderKey: 1,
    createdAt: "2026-12-16T09:00:00Z",
    updatedAt: "2026-12-16T09:00:00Z",
    payload,
  } as unknown as ConversationRow;
}

function turn(rows: ConversationRow[]): TurnRenderUnit {
  return {
    key: "req-1",
    turnId: "req-1",
    runId: "req-1",
    rows,
    runStatus: "RUNNING",
    status: "RUNNING",
    outcome: "running",
  };
}

describe("canonical agent card lookup", () => {
  it("resolves by toolCallId before childSessionId arrives", () => {
    const match = findAgentCardByToolCallId(
      [
        turn([
          subagentRow({
            toolCallId: "tool-1",
            agentName: "Explore",
            description: "扫描项目",
            subAgentPhase: "running",
          }),
        ]),
      ],
      "tool-1"
    );

    expect(match?.toolCallId).toBe("tool-1");
    expect(match?.model.presentation.view.childSessionId).toBe("");
  });

  it("recovers the child session as soon as the canonical row is updated", () => {
    const match = findAgentCardByToolCallId(
      [
        turn([
          subagentRow({
            toolCallId: "tool-1",
            agentName: "Explore",
            description: "扫描项目",
            subAgentPhase: "running",
            childSessionId: "child-1",
          }),
        ]),
      ],
      "tool-1"
    );

    expect(match?.model.presentation.view.childSessionId).toBe("child-1");
  });
});
