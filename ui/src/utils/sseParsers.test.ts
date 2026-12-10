import { describe, expect, it } from "vitest";

import { parseAgentAnswer, parseEventData } from "./sseParsers";

function eventData(): MESSAGE.EventData {
  return {
    taskId: "task-1",
    taskOrder: 1,
    messageOrder: 1,
    messageType: "task",
    messageId: "msg-1",
    requestId: "req-1",
    result: "正文",
  };
}

describe("parseAgentAnswer timeline envelope", () => {
  it("accepts flat eventData without a resultMap key", () => {
    const parsed = parseEventData({
      messageType: "tool_call",
      toolCallId: "call-1",
      toolName: "Bash",
    });

    expect(parsed.messageType).toBe("tool_call");
    expect(parsed).toMatchObject({
      toolCallId: "call-1",
      toolName: "Bash",
    });
  });

  it("normalizes item events to legacy task frames", () => {
    const parsed = parseAgentAnswer({
      eventType: "item.delta",
      payload: { eventData: eventData() },
    });

    expect(parsed.packageType).toBe("task");
    expect(parsed.resultMap.eventData).toEqual(eventData());
  });

  it("normalizes run.failed to the existing result frame", () => {
    const parsed = parseAgentAnswer({
      eventType: "run.failed",
      status: "failed",
      finished: true,
      errorMsg: "失败",
    });

    expect(parsed.packageType).toBe("result");
    expect(parsed.status).toBe("failed");
    expect(parsed.finished).toBe(true);
  });

  it("keeps the explicit transport finished flag on stream.closed", () => {
    const parsed = parseAgentAnswer({
      eventType: "stream.closed",
      status: "success",
      finished: true,
    });

    expect(parsed.packageType).toBe("stream_settle");
    expect(parsed.finished).toBe(true);
  });

  it("keeps workspace_file control frames intact", () => {
    const parsed = parseAgentAnswer({
      status: "running",
      packageType: "workspace_file",
      eventType: "workspace.file",
      finished: false,
      resultMap: {
        eventData: {
          messageType: "file",
          rootSessionId: "root-1",
          fileInfo: [{ relativePath: "data/result.csv" }],
        },
      },
    });

    expect(parsed.packageType).toBe("workspace_file");
    expect(parsed.resultMap.eventData).toMatchObject({
      messageType: "file",
      rootSessionId: "root-1",
    });
  });

  it("treats a null resultMap on control frames as an empty payload", () => {
    const parsed = parseAgentAnswer({
      eventType: "stream.follow_idle",
      status: "success",
      finished: true,
      resultMap: null,
    });

    expect(parsed.packageType).toBe("follow_idle");
    expect(parsed.resultMap).toEqual({});
  });
});
