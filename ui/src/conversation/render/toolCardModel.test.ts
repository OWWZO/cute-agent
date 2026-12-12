import { describe, expect, it } from "vitest";
import type { ConversationRow, ToolCallPayload } from "../protocol/rows";
import {
  toToolCardModel,
  toToolCardModelFromTask,
} from "./toolCardModel";

function task(partial: Partial<CHAT.Task>): CHAT.Task {
  return {
    id: "t1",
    messageId: "t1",
    messageType: "tool_call",
    messageTime: "1",
    requestId: "r1",
    status: "success", isFinal: true,
    ...partial,
  } as CHAT.Task;
}

function row(
  payload: ToolCallPayload
): Extract<ConversationRow, { kind: "toolCall" }> {
  return {
    protocolVersion: "1.0",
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
  it("collects flat display facts once at the boundary", () => {
    const model = toToolCardModelFromTask(
      task({
        toolName: "Bash",
          input: { command: "ls -la" },
          argumentsText: '{"command":"ls -la"}',
          toolResult: "a.txt\nb.txt",
          status: "success",
      })
    );

    expect(model.presentation.kind).toBe("generic");
    expect(model.toolName).toBe("Bash");
    expect(model.inputText).toBe('{"command":"ls -la"}');
    expect(model.status).toBe("ok");
    expect(model.output).toContain("a.txt");
    expect(model.output).toContain("b.txt");
    expect(model.truncated).toBe(false);
    expect(model.showArgStream).toBe(false);
  });

  it.each([
    ["Edit", undefined, "edit"],
    ["Write", undefined, "edit"],
    ["MultiEdit", undefined, "edit"],
    ["Read", undefined, "read"],
    ["mcp__GitHubServer__listIssues", undefined, "mcp"],
    ["Agent", undefined, "agent"],
    ["AskUserQuestion", undefined, "askuser"],
    ["RequestDesktopControl", undefined, "desktop"],
    ["Bash", undefined, "generic"],
    ["Bash", "ask_user_question", "askuser"],
    ["Bash", "desktop_control", "desktop"],
  ])("routes %s (%s) to %s", (toolName, messageType, expected) => {
    const model = toToolCardModelFromTask(
      task({
        ...(messageType ? { messageType } : {}),
        toolName,
          input:
            toolName === "Agent"
              ? { prompt: "x", subagent_type: "Explore" }
              : {},
      })
    );
    expect(model.presentation.kind).toBe(expected);
  });

  it("keeps subagent identity and prompt inside the agent presentation", () => {
    const model = toToolCardModelFromTask(
      task({
        toolName: "Agent",
          toolCallId: "call-agent-1",
          childSessionId: "sub_agent-1",
          childRequestId: "req-child-1",
          subAgentType: "Explore",
          status: "running",
          input: { prompt: "research react 19", subagent_type: "Explore" },
      })
    );

    if (model.presentation.kind !== "agent") {
      throw new Error("expected agent card model");
    }
    expect(model.presentation.view).toMatchObject({
      childSessionId: "sub_agent-1",
      childRequestId: "req-child-1",
      prompt: "research react 19",
      subagentType: "Explore",
      status: "running",
    });
  });

  it("keeps read snippet and notice inside the read presentation", () => {
    const model = toToolCardModelFromTask(
      task({
        toolName: "Read",
          input: { path: "src/app.ts" },
          toolResult: JSON.stringify({
            type: "text",
            content: "const a = 1;",
            path: "src/app.ts",
          }),
      })
    );

    if (model.presentation.kind !== "read") {
      throw new Error("expected read model");
    }
    expect(model.presentation.snippet?.content).toBe("const a = 1;");
    expect(model.presentation.snippet?.path).toBe("src/app.ts");
    expect(model.presentation.notice).toBeNull();
  });

  it("builds the same display model from a canonical row", () => {
    const model = toToolCardModel(
      row({
        toolName: "Bash",
        input: { command: "ls" },
        argumentsText: '{"command":"ls"}',
        output: "ok",
      })
    );

    expect(model.presentation.kind).toBe("generic");
    expect(model.toolName).toBe("Bash");
    expect(model.status).toBe("ok");
    expect(model.output).toContain("ok");
  });

  it("builds ask-user and desktop views inside the presentation", () => {
    const ask = toToolCardModelFromTask(
      task({
        toolName: "AskUserQuestion",
        messageType: "ask_user_question",
        status: "success",
        isFinal: true,
        questions: [{ question: "继续吗？" }],
        answers: { 继续吗: "继续" },
      } as Partial<CHAT.Task>)
    );
    if (ask.presentation.kind !== "askuser") {
      throw new Error("expected askuser model");
    }
    expect(ask.presentation.view.questions[0]?.question).toBe("继续吗？");
    expect(ask.presentation.view.settled).toBe(true);

    const desktop = toToolCardModelFromTask(
      task({
        toolName: "RequestDesktopControl",
        messageType: "desktop_control",
        controlId: "ctrl-1",
        status: "completed",
        streamUrl: "https://example.com/desktop",
        sessionId: "session-1",
      })
    );
    if (desktop.presentation.kind !== "desktop") {
      throw new Error("expected desktop model");
    }
    expect(desktop.presentation.view).toMatchObject({
      controlId: "ctrl-1",
      streamUrl: "https://example.com/desktop",
      done: true,
    });
  });

  it("builds the browser card view from steps", () => {
    const model = toToolCardModelFromTask(
      task({
        toolName: "browser",
        messageType: "browser",
        steps: [
          { goal: "打开首页", status: "running" },
          { goal: "已完成的步骤", status: "completed" },
        ],
      })
    );

    if (model.presentation.kind !== "browser") {
      throw new Error("expected browser model");
    }
    expect(model.presentation.view.steps).toHaveLength(2);
    expect(model.presentation.view.steps[0]?.goal).toBe("打开首页");
    expect(model.presentation.view.action).toBe("正在调用工具");
  });

  it("maps a canonical read row into the read presentation", () => {
    const model = toToolCardModel(
      row({
        toolName: "Read",
        input: { path: "src/app.ts" },
        argumentsText: '{"path":"src/app.ts"}',
        output: JSON.stringify({
          type: "text",
          content: "const a = 1;",
          path: "src/app.ts",
        }),
      })
    );

    if (model.presentation.kind !== "read") {
      throw new Error("expected read model");
    }
    expect(model.presentation.snippet?.content).toBe("const a = 1;");
    expect(model.rawResult).toBe(
      JSON.stringify({
        type: "text",
        content: "const a = 1;",
        path: "src/app.ts",
      })
    );
  });

  it("keeps the raw result for the empty-card fallback", () => {
    const model = toToolCardModelFromTask(
      task({
        toolName: "Fetch",
          toolResult: { status: 204, message: "no content" },
      })
    );

    expect(model.rawResult).toEqual({ status: 204, message: "no content" });
  });

  it("builds the deep search card view inside the presentation", () => {
    const model = toToolCardModelFromTask(
      task({
        messageType: "deep_search",
        stage: { messageType: "search" },
          searchResult: {
            query: ["AI agent"],
            docs: [
              {
                title: "Agent 综述",
                link: "https://example.com/a",
                doc_type: "web",
                content: "agent summary",
              },
            ],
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
});
