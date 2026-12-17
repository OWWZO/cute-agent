import { describe, expect, it } from "vitest";
import {
  isRunTerminal,
  timelineEnvelopeToLegacy,
} from "./timelineItems";
import { TimelineStore } from "./timeline/timelineStore";

function eventData(messageType: string, fields: Record<string, unknown>): MESSAGE.EventData {
  return {
    taskId: "task-1",
    taskOrder: 1,
    messageOrder: 1,
    messageType,
    messageId: "msg-1",
    requestId: "req-1",
    messageTime: "0",
    finish: false,
    isFinal: true,
    id: "task-1",
    ...fields,
  } as unknown as MESSAGE.EventData;
}

describe("timelineItems", () => {
  it("delta upsert keeps item metadata that the delta frame omitted", () => {
    const store = new TimelineStore([{
      eventType: "item.upserted",
      itemId: "tool:call-1",
      kind: "TOOL_CALL",
      phase: "INTERMEDIATE",
      itemStatus: "RUNNING",
      orderKey: 12,
      subOrder: 1,
      payload: {
        eventData: eventData("task", {
          messageType: "deep_search",
          toolCallId: "call-1",
        }),
      },
    }]);
    store.upsertMany([{
      eventType: "item.delta",
      itemId: "tool:call-1",
      delta: "下一段",
      responseAll: "完整输出",
    }]);

    const updated = store.values()[0];
    expect(updated.kind).toBe("TOOL_CALL");
    expect(updated.phase).toBe("INTERMEDIATE");
    expect(updated.itemStatus).toBe("RUNNING");
    expect(updated.orderKey).toBe(12);
    expect(updated.subOrder).toBe(1);
    expect(updated.responseAll).toBe("完整输出");
  });

  it("同一时间线项后续帧不能改写首次分配的 orderKey", () => {
    const store = new TimelineStore([{
      eventType: "item.upserted",
      itemId: "tool:call-1",
      kind: "TOOL_CALL",
      orderKey: 12,
      payload: {
        eventData: eventData("task", {
          messageType: "deep_search",
          toolCallId: "call-1",
        }),
      },
    }]);
    store.upsertMany([{
      eventType: "item.delta",
      itemId: "tool:call-1",
      orderKey: 99,
    }]);

    expect(store.values()[0].orderKey).toBe(12);
  });

  it("maps item.delta back to the existing canonical renderer envelope", () => {
    const event = eventData("task", {
      messageType: "agent_stream",
      result: "你好",
    });

    const normalized = timelineEnvelopeToLegacy({
      protocolVersion: "2",
      eventType: "item.delta",
      itemId: "llm:42",
      delta: "你好",
      payload: { eventData: event },
    });

    expect(normalized.packageType).toBe("task");
    expect(normalized.resultMap).toMatchObject({ eventData: event });
  });

  it("only treats completed, failed and stopped as terminal run events", () => {
    expect(isRunTerminal("run.completed")).toBe(true);
    expect(isRunTerminal("run.failed")).toBe(true);
    expect(isRunTerminal("run.stopped")).toBe(true);
    expect(isRunTerminal("run.wake")).toBe(false);
    expect(isRunTerminal("run.wake_failed")).toBe(false);
  });

  it("maps run.completed to the existing root result envelope", () => {
    const event = eventData("task", {
      messageType: "result",
      result: "最终答案",
    });

    const normalized = timelineEnvelopeToLegacy({
      eventType: "run.completed",
      payload: { eventData: event },
    });

    expect(normalized.packageType).toBe("result");
    expect(normalized.finished).toBe(true);
    expect(normalized.resultMap).toMatchObject({ eventData: event });
  });

  it("does not treat stream.closed as run completion", () => {
    const normalized = timelineEnvelopeToLegacy({
      eventType: "stream.closed",
      finished: false,
    });

    expect(normalized.packageType).toBe("stream_settle");
    expect(normalized.finished).toBe(false);
  });

  it("keeps the explicit transport finished flag for stream.closed", () => {
    const normalized = timelineEnvelopeToLegacy({
      eventType: "stream.closed",
      finished: true,
    });

    expect(normalized.packageType).toBe("stream_settle");
    expect(normalized.finished).toBe(true);
  });

  it("keeps the transport finished flag for nested run-like events", () => {
    const normalized = timelineEnvelopeToLegacy({
      eventType: "run.completed",
      finished: false,
      payload: { eventData: eventData("task", { messageType: "result" }) },
    });

    expect(normalized.finished).toBe(false);
  });

  it("deep_search 的多个阶段快照在同一条工具项下不会互相覆盖", () => {
    const events = [
      eventData("task", {
        messageType: "deep_search",
        toolCallId: "call-1",
        stage: {
          messageType: "extend",
          isFinal: false,
          searchFinish: false,
          searchResult: {
            query: ["子问题一"],
            docs: [],
          },
        },
      }),
      eventData("task", {
        messageType: "deep_search",
        toolCallId: "call-1",
        stage: {
          messageType: "chapter_summary",
          isFinal: false,
          chapterId: "C1",
          chapterTitle: "子问题一",
          chapterSummary: "章节总结",
          searchResult: {
            query: ["子问题一"],
            docs: [],
          },
        },
      }),
      eventData("task", {
        messageType: "deep_search",
        toolCallId: "call-1",
        stage: {
          messageType: "report",
          isFinal: true,
          answer: "完整报告",
        },
      }),
    ];

    const store = new TimelineStore(
      events.map((event, index) => ({
        eventType: "item.delta" as const,
        itemId: "tool:call-1",
        kind: "TOOL_CALL" as const,
        phase: "INTERMEDIATE" as const,
        itemStatus: "RUNNING" as const,
        orderKey: index + 1,
        payload: { eventData: event },
      }))
    );

    expect(store.values()[0]?.payload?.eventDataHistory?.map((history) => {
      const nested = history.stage as Record<string, unknown> | undefined;
      return nested?.messageType;
    })).toEqual(["extend", "chapter_summary", "report"]);
  });

  it("deep_search 搜索快照合并 query，报告增量合并后再由最终快照覆盖", () => {
    const events = [
      eventData("task", {
        messageType: "deep_search",
        toolCallId: "call-1",
        stage: {
          messageType: "search",
          searchResult: {
            query: ["query-a"],
            docs: [[{ title: "A", link: "https://example.com/a" }]],
          },
        },
      }),
      eventData("task", {
        messageType: "deep_search",
        toolCallId: "call-1",
        stage: {
          messageType: "search",
          searchResult: {
            query: ["query-b"],
            docs: [[{ title: "B", link: "https://example.com/b" }]],
          },
        },
      }),
      eventData("task", {
        messageType: "deep_search",
        toolCallId: "call-1",
        stage: {
          messageType: "report",
          isFinal: false,
          answer: "前半",
        },
      }),
      eventData("task", {
        messageType: "deep_search",
        toolCallId: "call-1",
        stage: {
          messageType: "report",
          isFinal: false,
          answer: "后半",
        },
      }),
      eventData("task", {
        messageType: "deep_search",
        toolCallId: "call-1",
        stage: {
          messageType: "report",
          isFinal: true,
          answer: "完整报告",
        },
      }),
    ];

    const store = new TimelineStore(
      events.map((event, index) => ({
        eventType: "item.delta" as const,
        itemId: "tool:call-1",
        kind: "TOOL_CALL" as const,
        phase: "INTERMEDIATE" as const,
        itemStatus: "RUNNING" as const,
        orderKey: index + 1,
        payload: { eventData: event },
      }))
    );
    const stages = (store.values()[0]?.payload?.eventDataHistory ?? []).map(
      (history) => history.stage as Record<string, unknown> | undefined
    );

    expect(stages.map((stage) => stage?.messageType)).toEqual(["search", "report"]);
    expect(stages[0]?.searchResult).toMatchObject({
      query: ["query-a", "query-b"],
    });
    expect(stages[1]?.answer).toBe("完整报告");
  });
});
