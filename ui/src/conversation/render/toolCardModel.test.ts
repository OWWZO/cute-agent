import { describe, expect, it } from "vitest";
import type {
  ConversationRow,
  SubagentPayload,
  ToolCallPayload,
} from "../protocol/rows";
import {
  humanizeToolErrorText,
  humanizeToolOutputText,
  toToolCardModel,
} from "./toolCardModel";

function row(
  payload: ToolCallPayload
): Extract<ConversationRow, { kind: "toolCall" }> {
  return {
    protocolVersion: "3.0",
    rowId: "row-1",
    entityId: "entity-1",
    sessionId: "session-1",
    runId: "run-1",
    turnId: "turn-1",
    kind: "toolCall",
    status: "COMPLETED",
    orderKey: 1,
    createdAt: "2026-12-11T00:00:00Z",
    updatedAt: "2026-12-11T00:00:00Z",
    payload,
  };
}

describe("toolCardModel", () => {
  it("入参流中断后行终态收口，不留僵尸草稿卡", () => {
    const cases = [
      ["FAILED", "error"],
      ["CANCELLED", "suspended"],
      ["COMPLETED", "ok"],
    ] as const;
    for (const [rowStatus, status] of cases) {
      const r = row({
        toolName: "workspace_write",
        status: "inputStreaming",
        inputText: '{"file_path":"a.ts","content":"half',
      });
      r.status = rowStatus;
      const model = toToolCardModel(r);
      expect(model.argsStreaming).toBe(false);
      expect(model.showArgStream).toBe(false);
      expect(model.status).toBe(status);
    }
    const live = row({
      toolName: "workspace_write",
      status: "inputStreaming",
      inputText: '{"file_path":"a.ts","content":"half',
    });
    live.status = "RUNNING";
    const liveModel = toToolCardModel(live);
    expect(liveModel.argsStreaming).toBe(true);
    expect(liveModel.showArgStream).toBe(true);
    expect(liveModel.status).toBe("running");
  });

  it("内部字段文案换人话，不展示 ok=false / failed=", () => {
    expect(humanizeToolErrorText("tool result ok=false")).toBe("未通过");
    expect(
      humanizeToolErrorText("tool result ok=false: IndentationError: bad indent")
    ).toBe("IndentationError: bad indent");
    expect(humanizeToolErrorText("shell command exited with code 1")).toBe(
      "退出码 1"
    );
    expect(humanizeToolErrorText("tool result reports connection failure")).toBe(
      "连接失败"
    );
    const json = humanizeToolOutputText(
      '{"tool":"exec_command","ok":false,"failed":true,"exit_code":1,"output":"boom"}'
    );
    expect(json).not.toContain("ok");
    expect(json).not.toContain("failed");
    expect(json).toContain('"退出码":1');
    expect(JSON.parse(json).output).toBe("boom");
    // 命令本身的输出原样保留，不清洗用户内容。
    expect(humanizeToolOutputText("ok=false")).toBe("ok=false");
    const model = toToolCardModel(
      row({
        toolName: "exec_command",
        status: "error",
        error: { message: "tool result ok=false" },
        output: { text: "shell command exited with code 2" },
      })
    );
    expect(model.errorMessage).toBe("未通过");
    expect(model.outputText).toBe("退出码 2");
  });

  it("pendingApproval 独立为 approval，不并入 running", () => {
    const model = toToolCardModel(
      row({ toolName: "Bash", status: "pendingApproval" })
    );
    expect(model.status).toBe("approval");
    expect(model.durationMs).toBeUndefined();
  });

  it("终态耗时由行时间戳派生为约数，运行中与坏时间戳不给耗时", () => {
    const done = row({ toolName: "workspace_grep", status: "success" });
    done.updatedAt = "2026-12-11T00:00:02.500Z";
    expect(toToolCardModel(done).durationMs).toBe(2500);

    const running = row({ toolName: "workspace_grep", status: "running" });
    running.updatedAt = "2026-12-11T00:00:02.500Z";
    expect(toToolCardModel(running).durationMs).toBeUndefined();

    const broken = row({ toolName: "workspace_grep", status: "success" });
    broken.createdAt = "not-a-date";
    expect(toToolCardModel(broken).durationMs).toBeUndefined();
  });

  it("只按 display.kind 分流，不再读旧 messageType/stage", () => {
    const model = toToolCardModel(
      row({
        toolName: "exec_command",
        status: "success",
        inputText: '{"command":"ls"}',
        input: { command: "ls" },
        output: {
          text: "a.txt\nb.txt",
          display: {
            kind: "exec_command",
            command: "ls",
            output: "a.txt\nb.txt",
          },
        },
      })
    );

    expect(model.presentation.kind).toBe("exec_command");
    expect(model.display.kind).toBe("exec_command");
    expect(model.status).toBe("ok");
    expect(model.output).toEqual(["a.txt", "b.txt"]);
  });

  it("file_diff 走 edit，read 走 read 片段", () => {
    const edit = toToolCardModel(
      row({
        toolName: "workspace_edit",
        status: "success",
        inputText: '{"file_path":"src/app.ts"}',
        output: {
          text: "",
          display: {
            kind: "file_diff",
            path: "src/app.ts",
            additions: 1,
            deletions: 1,
            patch: "--- a/src/app.ts\n+++ b/src/app.ts\n@@ -1 +1 @@\n-a\n+b",
          },
        },
      })
    );
    expect(edit.presentation.kind).toBe("edit");

    const read = toToolCardModel(
      row({
        toolName: "workspace_read",
        status: "success",
        inputText: '{"file_path":"src/app.ts"}',
        output: {
          text: "",
          display: {
            kind: "read",
            path: "src/app.ts",
            snippet: "const a = 1;",
          },
        },
      })
    );
    if (read.presentation.kind !== "read") {
      throw new Error("expected read model");
    }
    expect(read.presentation.snippet).toEqual({
      content: "const a = 1;",
      path: "src/app.ts",
    });
    expect(read.presentation.notice).toBeNull();
  });

  it("deep_search display 直接生成时间线视图", () => {
    const model = toToolCardModel(
      row({
        toolName: "deep_search",
        status: "success",
        inputText: '{"query":"AI agent"}',
        output: {
          text: "",
          display: {
            kind: "deep_search",
            query: "AI agent",
            stage: "search",
            queries: ["AI agent"],
            sources: [
              {
                title: "Agent 综述",
                link: "https://example.com/a",
                summary: "agent summary",
              },
            ],
          },
        },
      })
    );

    if (model.presentation.kind !== "deep_search") {
      throw new Error("expected deep search model");
    }
    expect(model.presentation.view?.query).toBe("AI agent");
    expect(model.presentation.view?.statusLabel).toBe("搜索完成");
    expect(model.presentation.view?.resultCount).toBe(1);
  });

  it("缺少 display 时降级为 text，不铺原始 JSON", () => {
    const model = toToolCardModel(
      row({
        toolName: "Fetch",
        status: "success",
        output: { text: "no content" },
      })
    );
    expect(model.display.kind).toBe("text");
    expect(model.presentation.kind).toBe("generic");
    expect(model.output).toEqual(["no content"]);
  });

  it("AgentList 查询结果不得渲染为 Agent 卡", () => {
    const model = toToolCardModel(
      row({
        toolName: "agent_list",
        status: "success",
        inputText: "{}",
        input: {},
        output: {
          text: '{"count":0,"agents":[]}',
          display: {
            kind: "text",
            summary: "只列出当前 Agent 直接派发的子 Agent；唤醒用 SendMessage，停止用 TaskStop。",
            text: '{"count":0,"agents":[]}',
          },
        },
      })
    );
    expect(model.presentation.kind).toBe("generic");
  });

  it("无真实派发身份的 agent display 也降级为普通工具卡", () => {
    const model = toToolCardModel(
      row({
        toolName: "agent_list",
        status: "success",
        inputText: "{}",
        output: {
          text: '{"count":0,"agents":[]}',
          display: {
            kind: "agent",
            status: "completed",
            summary: "只列出当前 Agent 直接派发的子 Agent",
          },
        },
      })
    );
    expect(model.presentation.kind).toBe("generic");
  });

  it("SendMessage resumed_background 的 agent display 生成 Agent 卡", () => {
    const model = toToolCardModel(
      row({
        toolName: "send_message",
        status: "success",
        inputText: '{"to":"agent-1","summary":"续跑","message":"继续"}',
        output: {
          text: '{"delivery":"resumed_background","agentId":"agent-1"}',
          display: {
            kind: "agent",
            agentId: "agent-1",
            status: "completed",
            summary: "Agent agent-1 resumed in the background.",
          },
        },
      })
    );
    if (model.presentation.kind !== "agent") {
      throw new Error("expected agent model");
    }
    expect(model.presentation.view.agentId).toBe("agent-1");
    expect(model.presentation.view.status).toBe("completed");
  });

  it("subagent 行直接生成 agent 卡", () => {
    const payload: SubagentPayload = {
      toolCallId: "call-1",
      childSessionId: "sub_1",
      childRequestId: "sub:req",
      agentName: "Explore",
      description: "扫描项目",
      summary: "完成",
      subAgentPhase: "completed",
    };
    const subagentRow: Extract<ConversationRow, { kind: "subagent" }> = {
      ...row({}),
      kind: "subagent",
      payload,
    };
    const model = toToolCardModel(subagentRow);
    if (model.presentation.kind !== "agent") {
      throw new Error("expected agent model");
    }
    expect(model.presentation.view.childSessionId).toBe("sub_1");
    expect(model.presentation.view.subagentType).toBe("Explore");
    expect(model.presentation.view.status).toBe("completed");
  });
});
