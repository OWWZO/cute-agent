import { describe, expect, it } from "vitest";
import { applySettledRunStatus, normalizeRunStatus } from "./runStatus";

describe("normalizeRunStatus", () => {
  it("uppercases known ledger statuses", () => {
    expect(normalizeRunStatus("success")).toBe("SUCCESS");
    expect(normalizeRunStatus(" waiting_input ")).toBe("WAITING_INPUT");
  });

  it("keeps the historical RUNNING default for empty values", () => {
    expect(normalizeRunStatus()).toBe("RUNNING");
    expect(normalizeRunStatus("")).toBe("RUNNING");
  });

  it("maps unenumerated statuses to UNKNOWN", () => {
    expect(normalizeRunStatus("CANCELLED")).toBe("UNKNOWN");
  });
});

describe("applySettledRunStatus", () => {
  const runningConversation = {
    id: "conversation-1",
    sessionId: "session-1",
    status: "RUNNING",
  } as CHAT.ConversationHistory;

  it("writes the canonical terminal status into the local conversation", () => {
    expect(applySettledRunStatus(runningConversation, "SUCCESS")).toMatchObject({
      status: "SUCCESS",
    });
  });

  it("does not revive a terminal conversation when a stale RUNNING arrives", () => {
    const completed = { ...runningConversation, status: "SUCCESS" };
    expect(applySettledRunStatus(completed, "RUNNING")).toBe(completed);
  });
});
