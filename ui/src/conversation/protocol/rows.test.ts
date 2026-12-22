import { describe, expect, it } from "vitest";
import {
  CONVERSATION_PROTOCOL_VERSION,
  compareConversationRows,
  isConversationRowKind,
  normalizeConversationRow,
  normalizeConversationSessionState,
  normalizeToolDisplay,
  sortConversationRows,
  type ConversationRow,
} from "./rows";

function row(overrides: Record<string, unknown> = {}): ConversationRow {
  return {
    protocolVersion: CONVERSATION_PROTOCOL_VERSION,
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

  it("retains optimistic reconciliation fields on userInput rows", () => {
    const normalized = normalizeConversationRow({
      protocolVersion: CONVERSATION_PROTOCOL_VERSION,
      rowId: "turn:req-1",
      entityId: "turn:req-1",
      sessionId: "session-1",
      runId: "req-1",
      turnId: "req-1",
      kind: "userInput",
      status: "COMPLETED",
      orderKey: 10,
      createdAt: "2026-12-01T10:00:00.000Z",
      updatedAt: "2026-12-01T10:00:00.000Z",
      payload: {
        text: "带对账字段的消息",
        accepted: true,
        sourceCommandId: "cmd-1",
        provisional: true,
      },
    });

    expect(normalized?.kind).toBe("userInput");
    if (normalized?.kind === "userInput") {
      expect(normalized.payload.sourceCommandId).toBe("cmd-1");
      expect(normalized.payload.provisional).toBe(true);
    }
  });

  it("normalizes unknown input routing to reject and clamps queueSize", () => {
    const unknown = normalizeConversationSessionState({
      inputRouting: { mode: "future_mode", reasonCode: "", queueSize: "3" },
    });
    expect(unknown?.inputRouting).toEqual({
      mode: "reject",
      reasonCode: "ROUTING_UNSUPPORTED",
      queueSize: 3,
    });

    for (const invalid of [-1, Number.POSITIVE_INFINITY, "abc", null]) {
      const state = normalizeConversationSessionState({
        inputRouting: { mode: "enqueue", reasonCode: null, queueSize: invalid },
      });
      expect(state?.inputRouting?.queueSize).toBe(0);
    }
  });

  it("normalizes typed running subagents and background works", () => {
    const state = normalizeConversationSessionState({
      subagents: {
        revision: 2,
        childSessionIds: ["sub_1", "sub_2"],
        running: [
          {
            childSessionId: "sub_1",
            title: "扫描项目",
            subagentType: "Explore",
            status: "running",
            startedAt: "2026-12-14T10:00:00Z",
          },
          "legacy-string",
          {
            childSessionId: "sub_2",
            title: "坏状态",
            subagentType: "Explore",
            status: "unknown-status",
          },
        ],
        endedTotal: 3,
      },
      backgroundWorks: [
        {
          workId: "task-1",
          kind: "subagent",
          title: "后台任务",
          status: "running",
          childSessionId: "sub_1",
          cancellable: true,
        },
        { workId: "task-2", kind: "nope", title: "坏类型", status: "running" },
        { workId: "task-3", kind: "bash", title: "坏状态", status: "done" },
      ],
    });

    expect(state?.subagents.running).toHaveLength(1);
    expect(state?.subagents.running[0]).toMatchObject({
      childSessionId: "sub_1",
      title: "扫描项目",
      status: "running",
    });
    expect(state?.subagents.endedTotal).toBe(3);
    expect(state?.backgroundWorks).toHaveLength(1);
    expect(state?.backgroundWorks[0]).toMatchObject({
      workId: "task-1",
      kind: "subagent",
      status: "running",
    });
  });

  it("keeps closed conclusion and typed origin meta on turn headers", () => {
    const normalized = normalizeConversationRow(
      row({
        protocolVersion: "3.0",
        rowId: "turn:req-1:header",
        kind: "turnHeader",
        payload: {
          title: "子 Agent 完成",
          origin: "backgroundResult",
          originMeta: {
            backgroundSource: "subagent",
            workId: "task-1",
            title: "子 Agent 完成",
          },
          closed: true,
          conclusionRowId: "assistant:llm:7",
        },
      })
    );

    expect(normalized?.kind).toBe("turnHeader");
    if (normalized?.kind === "turnHeader") {
      expect(normalized.payload.origin).toBe("backgroundResult");
      expect(normalized.payload.originMeta).toEqual({
        backgroundSource: "subagent",
        workId: "task-1",
        title: "子 Agent 完成",
      });
      expect(normalized.payload.closed).toBe(true);
      expect(normalized.payload.conclusionRowId).toBe("assistant:llm:7");
    }
  });

  it("retains subagent background task, tokens, phase and error on normalize", () => {
    const normalized = normalizeConversationRow(
      row({
        rowId: "subagent:call-1",
        entityId: "subagent:call-1",
        kind: "subagent",
        payload: {
          childSessionId: "sub_1",
          childRequestId: "req-1",
          toolCallId: "call-1",
          agentId: "agent-1",
          agentName: "Explore",
          description: "扫描项目",
          state: "running",
          subAgentPhase: "working",
          backgroundTaskId: "agent-1",
          totalTokens: 256,
          errorMsg: "执行失败",
        },
      })
    );

    expect(normalized?.kind).toBe("subagent");
    if (normalized?.kind === "subagent") {
      expect(normalized.payload).toMatchObject({
        childSessionId: "sub_1",
        childRequestId: "req-1",
        toolCallId: "call-1",
        agentId: "agent-1",
        agentName: "Explore",
        description: "扫描项目",
        subAgentPhase: "working",
        backgroundTaskId: "agent-1",
        totalTokens: 256,
        errorMsg: "执行失败",
      });
    }
  });

  it("normalizes tool display by kind and drops unknown fields", () => {
    const normalized = normalizeConversationRow(
      row({
        kind: "toolCall",
        payload: {
          toolName: "workspace_edit",
          status: "success",
          inputText: "{}",
          output: {
            text: "done",
            display: {
              kind: "file_diff",
              path: "src/app.ts",
              additions: 2,
              deletions: 1,
              patch: "@@",
              internalUrl: "https://files.example.com/app.ts",
            },
          },
          messageType: "legacy",
          stage: { messageType: "legacy" },
        },
      })
    );

    if (normalized?.kind !== "toolCall") {
      throw new Error("expected toolCall");
    }
    expect(normalized.payload.output?.display).toEqual({
      kind: "file_diff",
      path: "src/app.ts",
      additions: 2,
      deletions: 1,
      patch: "@@",
      truncated: undefined,
    });
    expect(normalized.payload).not.toHaveProperty("messageType");
    expect(normalized.payload).not.toHaveProperty("stage");
  });

  it("degrades unknown display kind to text", () => {
    const normalized = normalizeConversationRow(
      row({
        kind: "toolCall",
        payload: {
          toolName: "future_tool",
          status: "success",
          output: {
            text: "ok",
            display: { kind: "future_kind", summary: "future" },
          },
        },
      })
    );

    if (normalized?.kind !== "toolCall") {
      throw new Error("expected toolCall");
    }
    expect(normalized.payload.output?.display).toEqual({
      kind: "text",
      summary: "future",
      text: "future",
    });
  });

  it("keeps tool artifact previewUrl as previewable url", () => {
    const normalized = normalizeConversationRow(
      row({
        kind: "toolCall",
        payload: {
          toolName: "deep_search",
          status: "success",
          output: {
            text: "ok",
            display: { kind: "text", summary: "ok", text: "ok" },
          },
          artifacts: [
            {
              resourceKey: "e2e-ds-fix.md",
              name: "e2e-ds-fix.md",
              relativePath: "reports/e2e-ds-fix.md",
              previewUrl: "http://127.0.0.1:1601/v1/file_tool/preview/abc",
              downloadUrl: "http://127.0.0.1:1601/v1/file_tool/download/abc",
              size: 39468,
              missing: false,
            },
          ],
        },
      })
    );

    if (normalized?.kind !== "toolCall") {
      throw new Error("expected toolCall");
    }
    expect(normalized.payload.artifacts).toEqual([
      {
        name: "e2e-ds-fix.md",
        path: "reports/e2e-ds-fix.md",
        relativePath: "reports/e2e-ds-fix.md",
        mime: undefined,
        size: 39468,
        url: "http://127.0.0.1:1601/v1/file_tool/preview/abc",
      },
    ]);
  });

  it("normalizes new tool display kinds and drops unknown fields", () => {
    const normalized = normalizeConversationRow(
      row({
        kind: "toolCall",
        payload: {
          toolName: "mcp__filesystem__read_file",
          status: "success",
          output: {
            text: "ok",
            display: {
              kind: "mcp",
              serverName: "filesystem",
              toolName: "read_file",
              description: "读取文件",
              parameters: { path: "a.ts" },
              result: "ok",
              truncated: false,
              leaked: "drop-me",
            },
          },
        },
      })
    );

    if (normalized?.kind !== "toolCall") {
      throw new Error("expected toolCall");
    }
    expect(normalized.payload.output?.display).toEqual({
      kind: "mcp",
      serverName: "filesystem",
      toolName: "read_file",
      description: "读取文件",
      parameters: { path: "a.ts" },
      result: "ok",
      progressText: undefined,
      progressPercent: undefined,
      truncated: false,
    });

    const todo = normalizeConversationRow(
      row({
        kind: "toolCall",
        payload: {
          toolName: "todo_write",
          status: "success",
          output: {
            display: {
              kind: "todo",
              steps: [
                { id: "1", title: "完成改造", status: "in_progress" },
                { id: "2", title: "坏步骤", status: "unknown" },
              ],
              extra: "drop-me",
            },
          },
        },
      })
    );
    if (todo?.kind !== "toolCall") {
      throw new Error("expected toolCall");
    }
    expect(todo.payload.output?.display).toEqual({
      kind: "todo",
      steps: [{ id: "1", title: "完成改造", status: "in_progress" }],
    });
  });

  it("keeps plan approval toolCallId and editedPlanContent on hitl rows", () => {
    const normalized = normalizeConversationRow(
      row({
        kind: "hitl",
        payload: {
          interactionType: "plan_approval",
          approvalId: "pa-1",
          toolCallId: "call-plan-1",
          planContent: "## 原计划",
          editedPlanContent: "## 修订计划",
          planFilePath: ".cute/plan.md",
          hitlStatus: "decided",
        },
      })
    );

    if (normalized?.kind !== "hitl") {
      throw new Error("expected hitl");
    }
    expect(normalized.payload.toolCallId).toBe("call-plan-1");
    expect(normalized.payload.planContent).toBe("## 原计划");
    expect(normalized.payload.editedPlanContent).toBe("## 修订计划");
    expect(normalized.payload.planFilePath).toBe(".cute/plan.md");
  });

  it("normalizes keyvalue and table tool displays with closed fields", () => {
    expect(
      normalizeToolDisplay({
        kind: "keyvalue",
        summary: "新增记忆",
        fields: [
          { label: "操作", value: "新增记忆", tone: "warning" },
          { label: "坏字段", value: "x", tone: "unknown" },
        ],
        extra: "drop",
      })
    ).toEqual({
      kind: "keyvalue",
      summary: "新增记忆",
      fields: [
        { label: "操作", value: "新增记忆", tone: "warning" },
        { label: "坏字段", value: "x", tone: undefined },
      ],
      note: undefined,
    });

    expect(
      normalizeToolDisplay({
        kind: "table",
        summary: "查询成功",
        columns: [{ name: "金额", type: "DECIMAL" }],
        rows: [["12.5"], [3]],
        rowCount: 2,
        file: { name: "a.csv", path: "data/a.csv", url: "https://drop" },
        extra: "drop",
      })
    ).toEqual({
      kind: "table",
      summary: "查询成功",
      columns: [{ name: "金额", type: "DECIMAL" }],
      rows: [["12.5"], ["3"]],
      rowCount: 2,
      truncated: undefined,
      file: { name: "a.csv", path: "data/a.csv", mime: undefined, size: undefined },
      hint: undefined,
      planRows: undefined,
    });
  });

  it("normalizes web_search display with closed hit fields", () => {
    expect(
      normalizeToolDisplay({
        kind: "web_search",
        query: "中国人平均每天工作时间",
        durationSec: 14.0,
        hits: [
          {
            title: "2025各国平均工作时长",
            url: "https://www.xiaohongshu.com/explore/1",
            domain: "xiaohongshu.com",
            faviconUrl: "https://cdn.example.com/xhs.png",
            publishedDate: "2026-12-18",
            imageUrls: ["https://cdn.example.com/a.png", ""],
            extra: "drop",
          },
          { url: "https://mp.weixin.qq.com/s/abc" },
          { title: "" },
        ],
        extra: "drop",
      })
    ).toEqual({
      kind: "web_search",
      query: "中国人平均每天工作时间",
      durationSec: 14,
      hits: [
        {
          title: "2025各国平均工作时长",
          url: "https://www.xiaohongshu.com/explore/1",
          domain: "xiaohongshu.com",
          faviconUrl: "https://cdn.example.com/xhs.png",
          publishedDate: "2026-12-18",
          imageUrls: ["https://cdn.example.com/a.png"],
        },
        {
          title: undefined,
          url: "https://mp.weixin.qq.com/s/abc",
          domain: undefined,
          faviconUrl: undefined,
          publishedDate: undefined,
          imageUrls: undefined,
        },
      ],
    });
  });

  it("normalizes search display with structured items, keeping empty items", () => {
    expect(
      normalizeToolDisplay({
        kind: "search",
        mode: "find",
        query: "Controller",
        path: "src",
        items: [
          { path: "src/A.java", line: 12, text: "class AController", extra: "drop" },
          { path: "src/B.java", count: 3 },
          { nope: true },
        ],
        totalCount: 60,
        matchCount: 61,
        truncated: true,
        extra: "drop",
      })
    ).toEqual({
      kind: "search",
      mode: "find",
      query: "Controller",
      path: "src",
      items: [
        {
          path: "src/A.java",
          line: 12,
          text: "class AController",
          type: undefined,
          bytes: undefined,
          count: undefined,
        },
        {
          path: "src/B.java",
          line: undefined,
          text: undefined,
          type: undefined,
          bytes: undefined,
          count: 3,
        },
      ],
      totalCount: 60,
      matchCount: 61,
      truncated: true,
    });

    // 空 items = 无匹配，不能被吞成 undefined（那是结果未回/旧帧）。
    expect(
      normalizeToolDisplay({ kind: "search", mode: "find", items: [], totalCount: 0 })
    ).toMatchObject({ items: [], totalCount: 0 });
  });

  it("normalizes web_fetch display with closed fields", () => {
    expect(
      normalizeToolDisplay({
        kind: "web_fetch",
        url: "https://www.sgpjbg.com/baogao/123.html",
        domain: "sgpjbg.com",
        durationMs: 5800,
        content: "drop-me",
        extra: "drop",
      })
    ).toEqual({
      kind: "web_fetch",
      url: "https://www.sgpjbg.com/baogao/123.html",
      domain: "sgpjbg.com",
      durationMs: 5800,
    });
  });

  it("normalizes each terminal tool display independently", () => {
    expect(
      normalizeToolDisplay({
        kind: "exec_command",
        command: "ls",
        output: "a.txt",
        sessionId: "sess-1",
        status: "exited",
        exitCode: 0,
        cwd: ".",
        tty: true,
        truncated: false,
        extra: "drop",
      })
    ).toEqual({
      kind: "exec_command",
      command: "ls",
      output: "a.txt",
      sessionId: "sess-1",
      status: "exited",
      exitCode: 0,
      cwd: ".",
      tty: true,
      truncated: false,
    });

    expect(
      normalizeToolDisplay({
        kind: "write_stdin",
        sessionId: "sess-1",
        commandId: "cmd-2",
        chars: "ls\n",
        output: "a.txt",
        status: "idle",
        exitCode: 0,
        extra: "drop",
      })
    ).toEqual({
      kind: "write_stdin",
      sessionId: "sess-1",
      commandId: "cmd-2",
      chars: "ls\n",
      output: "a.txt",
      status: "idle",
      exitCode: 0,
      truncated: undefined,
    });

    expect(
      normalizeToolDisplay({
        kind: "code_execution",
        source: "print(1)",
        workspaceFile: "scripts/a.py",
        stdout: "1\n",
        stderr: "",
        result: "1",
        status: "ok",
        extra: "drop",
      })
    ).toEqual({
      kind: "code_execution",
      source: "print(1)",
      workspaceFile: "scripts/a.py",
      stdout: "1\n",
      stderr: "",
      result: "1",
      status: "ok",
      truncated: undefined,
    });

    expect(
      normalizeToolDisplay({
        kind: "code_mode",
        source: "async function main() {}",
        workspaceFile: "scripts/a.js",
        result: "ok",
        logs: "started\ndone",
        toolCalls: 2,
        failedCalls: 1,
        status: "completed",
        extra: "drop",
      })
    ).toEqual({
      kind: "code_mode",
      source: "async function main() {}",
      workspaceFile: "scripts/a.js",
      result: "ok",
      logs: "started\ndone",
      toolCalls: 2,
      failedCalls: 1,
      status: "completed",
      truncated: undefined,
    });

    expect(
      normalizeToolDisplay({
        kind: "host_cli",
        tool: "git",
        args: ["status", "--short", 3],
        stdout: "M a.ts",
        stderr: "",
        exitCode: 0,
        status: "completed",
        extra: "drop",
      })
    ).toEqual({
      kind: "host_cli",
      tool: "git",
      args: ["status", "--short"],
      stdout: "M a.ts",
      stderr: "",
      exitCode: 0,
      status: "completed",
      truncated: undefined,
    });
  });
});
