import { describe, expect, it } from "vitest";

import type { ConversationRow, ConversationSnapshot } from "../protocol/rows";
import {
  REPLAY_CHILD_START_OFFSET_MS,
  buildReplayTimeline,
  nextAnomalyMarker,
  splitReplayText,
} from "./replayScript";
import { normalizeTurnReplayBundle } from "./types";

function row(overrides: Record<string, unknown>): ConversationRow {
  return {
    protocolVersion: "3.0",
    rowId: "row",
    entityId: "row",
    sessionId: "session-root",
    runId: "req-root",
    turnId: "turn-root",
    kind: "assistantText",
    status: "COMPLETED",
    orderKey: 1,
    createdAt: "2026-12-14T10:00:00.000Z",
    updatedAt: "2026-12-14T10:00:00.000Z",
    payload: {},
    ...overrides,
  } as unknown as ConversationRow;
}

function snapshot(
  sessionId: string,
  rows: ConversationRow[]
): ConversationSnapshot {
  return {
    sessionId,
    logEpoch: "epoch",
    seq: 1,
    watermark: 1,
    status: "COMPLETED",
    state: null,
    rows,
    hasOlder: false,
    oldestCursor: null,
    latestRequestId: rows[0]?.runId ?? null,
  };
}

function replayFixture() {
  const rootRows = [
    row({
      rowId: "turn:turn-root:header",
      kind: "turnHeader",
      orderKey: 1,
      payload: {
        state: "COMPLETED",
        status: "COMPLETED",
        runOutcome: "success",
        closed: true,
        conclusionRowId: "llm:final",
        runIds: ["req-root"],
        startedAt: "2026-12-14T10:00:00.000Z",
        endedAt: "2026-12-14T10:01:00.000Z",
        activeMs: 60000,
        workSegments: [
          {
            runId: "req-root",
            state: "COMPLETED",
            startedAt: "2026-12-14T10:00:00.000Z",
            endedAt: "2026-12-14T10:01:00.000Z",
          },
        ],
        hasTrajectory: true,
      },
    }),
    row({
      rowId: "turn:turn-root",
      kind: "userInput",
      orderKey: 2,
      payload: { text: "帮我排查一下" },
    }),
    row({
      rowId: "llm:reasoning",
      kind: "reasoning",
      orderKey: 3,
      payload: {
        text: "第一步先读取配置，然后检查构建日志，接着核对工具参数和返回结果，最后确认整条调用链是否一致，并整理需要复核的细节。",
      },
    }),
    row({
      rowId: "tool:read",
      kind: "toolCall",
      orderKey: 4,
      payload: {
        toolName: "Read",
        toolCallId: "call-read",
        status: "success",
        input: { file_path: "README.md" },
        inputText: '{"file_path":"README.md"}',
        output: { text: "读取完成", display: { kind: "text", summary: "读取完成" } },
      },
    }),
    row({
      rowId: "hitl:1",
      kind: "hitl",
      orderKey: 5,
      status: "COMPLETED",
      payload: {
        interactionType: "ask_user_question",
        questionId: "q-1",
        questions: [{ question: "是否继续？" }],
        answers: { "q-1": "继续" },
        resolved: true,
        hitlStatus: "answered",
      },
    }),
    row({
      rowId: "subagent:call-1",
      kind: "subagent",
      orderKey: 6,
      status: "COMPLETED",
      payload: {
        toolCallId: "call-1",
        childSessionId: "session-child",
        childRequestId: "req-child",
        agentName: "Explore",
        description: "调查子任务",
        summary: "子任务完成",
        subAgentPhase: "completed",
        subAgentElapsedMs: 1200,
        totalTokens: 321,
      },
    }),
    row({
      rowId: "llm:intermediate",
      kind: "assistantText",
      orderKey: 7,
      payload: { text: "先同步一下中间结论。", phase: "intermediate" },
    }),
    row({
      rowId: "llm:final",
      kind: "assistantText",
      orderKey: 8,
      payload: { text: "最终答案已经确认。", phase: "final" },
    }),
  ];
  const childRows = [
    row({
      rowId: "turn:turn-child:header",
      entityId: "turn:turn-child:header",
      sessionId: "session-child",
      runId: "req-child",
      turnId: "turn-child",
      kind: "turnHeader",
      orderKey: 1,
      payload: {
        state: "COMPLETED",
        status: "COMPLETED",
        runOutcome: "success",
        closed: true,
        conclusionRowId: "llm:child-final",
        runIds: ["req-child"],
      },
    }),
    row({
      rowId: "llm:child-final",
      entityId: "llm:child-final",
      sessionId: "session-child",
      runId: "req-child",
      turnId: "turn-child",
      kind: "assistantText",
      orderKey: 2,
      payload: { text: "子 Agent 的排查结果。", phase: "final" },
    }),
  ];
  const bundle = normalizeTurnReplayBundle({
    protocolVersion: "3.0",
    sessionId: "session-root",
    turnId: "turn-root",
    requestId: "req-root",
    root: snapshot("session-root", rootRows),
    subSessions: [
      {
        childSessionId: "session-child",
        childRequestId: "req-child",
        parentToolCallId: "call-1",
        subAgentType: "Explore",
        description: "调查子任务",
        status: "COMPLETED",
        snapshot: snapshot("session-child", childRows),
        subSessions: [],
      },
    ],
    meta: {
      truncated: false,
      omittedSubSessionIds: [],
      missingSubSessionIds: [],
    },
  });
  if (!bundle) {
    throw new Error("fixture should normalize");
  }
  return {
    bundle,
    rootRows: bundle.root.rows,
    childRows: bundle.subSessions[0]?.snapshot.rows ?? [],
  };
}

describe("turn replay script", () => {
  it("按有限块切分长文本且不丢字符", () => {
    const text = "一".repeat(180);
    const chunks = splitReplayText(text);

    expect(chunks.length).toBeGreaterThan(1);
    expect(chunks.length).toBeLessThanOrEqual(72);
    expect(chunks.join("")).toBe(text);
    expect(splitReplayText("")).toEqual([]);
  });

  it("规范化后端回放树并保留缺失子会话标记", () => {
    const { bundle } = replayFixture();
    const normalized = normalizeTurnReplayBundle({
      ...bundle,
      meta: {
        truncated: true,
        omittedSubSessionIds: ["session-omitted"],
        missingSubSessionIds: ["session-missing"],
      },
    });

    expect(normalized?.root.sessionId).toBe("session-root");
    expect(normalized?.subSessions[0]?.childSessionId).toBe("session-child");
    expect(normalized?.meta).toEqual({
      truncated: true,
      omittedSubSessionIds: ["session-omitted"],
      missingSubSessionIds: ["session-missing"],
    });
    expect(normalizeTurnReplayBundle({ sessionId: "only-id" })).toBeNull();
  });

  it("按记录顺序生成文本、工具、HITL、子 Agent 与最终快照时间轴", () => {
    const { bundle, rootRows, childRows } = replayFixture();
    const timeline = buildReplayTimeline(bundle);

    expect(timeline.sessionIds).toEqual(["session-root", "session-child"]);
    expect(timeline.durationMs).toBeGreaterThan(0);

    const rootEvents = timeline.events.filter(
      (event) => event.sessionId === "session-root"
    );
    const childEvents = timeline.events.filter(
      (event) => event.sessionId === "session-child"
    );
    expect(rootEvents.length).toBeGreaterThan(0);
    expect(childEvents.length).toBeGreaterThan(0);

    const subagentStart = rootEvents.find(
      (event) =>
        event.kind === "delta" &&
        event.delta.op === "upsertRow" &&
        event.delta.row &&
        event.delta.row.rowId === "subagent:call-1"
    );
    expect(subagentStart).toBeDefined();
    expect(
      childEvents.every(
        (event) =>
          event.atMs >=
          (subagentStart?.atMs ?? 0) + REPLAY_CHILD_START_OFFSET_MS
      )
    ).toBe(true);
    expect(timeline.childStartAtMs["session-root"]).toBe(0);
    expect(timeline.childStartAtMs["session-child"]).toBe(
      (subagentStart?.atMs ?? 0) + REPLAY_CHILD_START_OFFSET_MS
    );

    const toolRows = rootEvents
      .filter(
        (event) =>
          event.kind === "delta" &&
          event.delta.op === "upsertRow" &&
          event.delta.row &&
          event.delta.row.rowId === "tool:read"
      )
      .map((event) =>
        event.kind === "delta" && event.delta.op === "upsertRow"
          ? event.delta.row
          : null
      );
    expect(toolRows[0]?.status).toBe("RUNNING");
    expect(
      (toolRows[0]?.payload as { output?: unknown } | undefined)?.output
    ).toBeUndefined();
    expect(toolRows[toolRows.length - 1]?.status).toBe("COMPLETED");
    expect(
      (
        toolRows[toolRows.length - 1]?.payload as
          | { output?: { text?: string } }
          | undefined
      )?.output?.text
    ).toBe("读取完成");

    const hitlRows = rootEvents
      .filter(
        (event) =>
          event.kind === "delta" &&
          event.delta.op === "upsertRow" &&
          event.delta.row &&
          event.delta.row.rowId === "hitl:1"
      )
      .map((event) =>
        event.kind === "delta" && event.delta.op === "upsertRow"
          ? event.delta.row
          : null
      );
    expect(hitlRows[0]?.status).toBe("WAITING_INPUT");
    expect(hitlRows[0]?.payload).toMatchObject({
      resolved: false,
      hitlStatus: "waiting_input",
    });
    expect(hitlRows[hitlRows.length - 1]?.status).toBe("COMPLETED");
    expect(hitlRows[hitlRows.length - 1]?.payload).toMatchObject({
      resolved: true,
      hitlStatus: "answered",
    });

    const subagentRows = rootEvents
      .filter(
        (event) =>
          event.kind === "delta" &&
          event.delta.op === "upsertRow" &&
          event.delta.row &&
          event.delta.row.rowId === "subagent:call-1"
      )
      .map((event) =>
        event.kind === "delta" && event.delta.op === "upsertRow"
          ? event.delta.row
          : null
      );
    expect(subagentRows[0]?.status).toBe("RUNNING");
    expect(subagentRows[0]?.payload).toMatchObject({
      state: "running",
      subAgentPhase: "running",
    });
    expect(
      (subagentRows[0]?.payload as { summary?: unknown }).summary
    ).toBeUndefined();
    expect(
      (subagentRows[0]?.payload as { totalTokens?: unknown }).totalTokens
    ).toBeUndefined();

    const reasoningEvents = rootEvents.filter(
      (event) => event.kind === "delta" && event.delta.op === "appendText"
        ? event.delta.rowId === "llm:reasoning"
        : false
    );
    expect(reasoningEvents.length).toBeGreaterThan(0);

    const rootFinal = rootEvents.find(
      (event) => event.kind === "final"
    );
    const childFinal = childEvents.find(
      (event) => event.kind === "final"
    );
    expect(rootFinal?.kind === "final" && rootFinal.snapshot.rows).toEqual(
      rootRows
    );
    expect(childFinal?.kind === "final" && childFinal.snapshot.rows).toEqual(
      childRows
    );
  });

  it("时间轨标记区分异常/等待/派发/工具，真实耗时与演示节奏分开", () => {
    const { bundle } = replayFixture();
    // 把工具行改成失败终态，验证异常标记只认真实状态。
    const toolRow = bundle.root.rows.find((r) => r.kind === "toolCall");
    if (toolRow) {
      (toolRow as { status: string }).status = "FAILED";
    }
    const timeline = buildReplayTimeline(bundle);
    const kinds = timeline.markers.map((marker) => marker.kind);
    expect(kinds).toContain("anomaly");
    expect(kinds).toContain("waiting");
    expect(kinds).toContain("subagent");
    // 标记带真实 createdAt，位置在演示时钟内且有序。
    for (const marker of timeline.markers) {
      expect(marker.realAt).toBe("2026-12-14T10:00:00.000Z");
      expect(marker.atMs).toBeGreaterThanOrEqual(0);
      expect(marker.atMs).toBeLessThanOrEqual(timeline.durationMs);
    }
    const atList = timeline.markers.map((marker) => marker.atMs);
    expect(atList).toEqual([...atList].sort((a, b) => a - b));
    // fixture 头部 activeMs=60000 是真实耗时，不等于演示 durationMs。
    expect(timeline.realDurationMs).toBe(60000);
    expect(timeline.durationMs).not.toBe(60000);
    const next = nextAnomalyMarker(timeline.markers, -1);
    expect(next?.kind === "anomaly" || next?.kind === "waiting").toBe(true);
    expect(nextAnomalyMarker(timeline.markers, timeline.durationMs)).toBeNull();
  });

  it("真实耗时未记录时为 null，不拿演示节奏冒充", () => {
    const { bundle } = replayFixture();
    const header = bundle.root.rows.find((r) => r.kind === "turnHeader");
    if (header && header.kind === "turnHeader") {
      delete header.payload.activeMs;
      delete header.payload.durationMs;
      delete header.payload.startedAt;
      delete header.payload.endedAt;
    }
    expect(buildReplayTimeline(bundle).realDurationMs).toBeNull();
  });
});
