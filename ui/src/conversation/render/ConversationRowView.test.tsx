import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";

vi.mock("@/components/openui/OpenUiMarkdown", () => ({
  OpenUiMarkdown: ({
    content,
    streaming,
  }: {
    content: string;
    streaming?: boolean;
  }) => (
    <div data-testid="openui-markdown" data-streaming={streaming ? "1" : "0"}>
      {content}
    </div>
  ),
}));

import type { ConversationRow } from "../protocol/rows";
import { ConversationRowView } from "./ConversationRowView";

function row(overrides: Record<string, unknown>): ConversationRow {
  return {
    protocolVersion: "1.0",
    rowId: "row",
    entityId: "row",
    sessionId: "session-1",
    runId: "req-1",
    turnId: "req-1",
    kind: "assistantText",
    status: "RUNNING",
    orderKey: 1,
    createdAt: "2026-12-09T09:00:00Z",
    updatedAt: "2026-12-09T09:00:00Z",
    payload: {},
    ...overrides,
  } as unknown as ConversationRow;
}

describe("ConversationRowView assistant body", () => {
  it("renders intermediate assistant text through the OpenUI renderer", () => {
    const html = renderToStaticMarkup(
      <ConversationRowView
        row={row({
          payload: {
            text: "]]>openui:content\nroot = Col([title])\ntitle = Title(\"Q3\")",
            phase: "INTERMEDIATE",
          },
        })}
        chat={{} as CHAT.SessionTurnSummary}
        sessionId="session-1"
        streaming
      />
    );

    expect(html).toContain('data-testid="openui-markdown"');
    expect(html).toContain('data-streaming="1"');
  });

  it("does not split the renderer by phase for final rows either", () => {
    const html = renderToStaticMarkup(
      <ConversationRowView
        row={row({
          status: "COMPLETED",
          payload: { text: "完成", phase: "final" },
        })}
        chat={{} as CHAT.SessionTurnSummary}
        sessionId="session-1"
      />
    );

    expect(html).toContain('data-testid="openui-markdown"');
    expect(html).toContain('data-streaming="0"');
  });

  it("drops a subagent row without dispatch identity", () => {
    const html = renderToStaticMarkup(
      <ConversationRowView
        row={row({
          kind: "subagent",
          payload: {
            agentName: "Explore",
            description: "正在扫描项目",
            state: "running",
          },
        })}
        chat={{} as CHAT.SessionTurnSummary}
        sessionId="session-1"
        streaming
      />
    );

    expect(html).toBe("");
  });

  it("renders a canonical read tool row through the typed card model", () => {
    const html = renderToStaticMarkup(
      <ConversationRowView
        row={row({
          kind: "toolCall",
          status: "COMPLETED",
          payload: {
            toolName: "Read",
            messageType: "tool_call",
            input: { path: "src/app.ts" },
            argumentsText: '{"path":"src/app.ts"}',
            output: JSON.stringify({
              type: "text",
              content: "const a = 1;",
              path: "src/app.ts",
            }),
          },
        })}
        chat={{} as CHAT.SessionTurnSummary}
        sessionId="session-1"
      />
    );

    expect(html).toContain("app.ts");
    expect(html).toContain("kimi-tool-row");
    expect(html).not.toContain("历史身份缺失");
  });

  it("renders a canonical edit tool row with its file chip", () => {
    const html = renderToStaticMarkup(
      <ConversationRowView
        row={row({
          kind: "toolCall",
          status: "COMPLETED",
          payload: {
            toolName: "Edit",
            messageType: "tool_call",
            input: {
              path: "src/app.ts",
              old_string: "const a = 1;",
              new_string: "const a = 2;",
            },
            argumentsText: JSON.stringify({
              path: "src/app.ts",
              old_string: "const a = 1;",
              new_string: "const a = 2;",
            }),
          },
        })}
        chat={{} as CHAT.SessionTurnSummary}
        sessionId="session-1"
      />
    );

    expect(html).toContain("app.ts");
    expect(html).toContain("kimi-tool-row");
  });

  it("renders a canonical MCP tool row with the MCP label", () => {
    const html = renderToStaticMarkup(
      <ConversationRowView
        row={row({
          kind: "toolCall",
          status: "COMPLETED",
          payload: {
            toolName: "mcp__filesystem__read_file",
            messageType: "tool_call",
            input: { path: "a.ts" },
            argumentsText: '{"path":"a.ts"}',
            output: "ok",
          },
        })}
        chat={{} as CHAT.SessionTurnSummary}
        sessionId="session-1"
      />
    );

    expect(html).toContain("MCP");
    expect(html).toContain("filesystem");
  });

  it("renders a canonical deep search row from its typed presentation", () => {
    const html = renderToStaticMarkup(
      <ConversationRowView
        row={row({
          kind: "toolCall",
          status: "RUNNING",
          payload: {
            messageType: "deep_search",
            stage: {
              messageType: "search",
              searchResult: {
                query: ["AI agent"],
                docs: [[{ title: "Agent 综述", link: "https://example.com/a" }]],
              },
            },
          },
        })}
        chat={{} as CHAT.SessionTurnSummary}
        sessionId="session-1"
      />
    );

    expect(html).toContain("AI agent");
    expect(html).toContain("搜索完成");
  });

  it("renders a self-contained artifact row as a file card", () => {
    const html = renderToStaticMarkup(
      <ConversationRowView
        row={row({
          kind: "artifact",
          status: "COMPLETED",
          payload: {
            path: "reports/报告.pdf",
            title: "报告.pdf",
            previewUrl: "https://files.example.com/reports/report.pdf",
            downloadUrl: "https://oss.example.com/reports/report.pdf",
            size: 2048,
          },
        })}
        chat={{} as CHAT.SessionTurnSummary}
        sessionId="session-1"
      />
    );

    expect(html).toContain("报告.pdf");
    expect(html).toContain("data-conversation-kind=\"artifact\"");
  });

  it("drops an artifact row without any readable URL", () => {
    const html = renderToStaticMarkup(
      <ConversationRowView
        row={row({
          kind: "artifact",
          status: "COMPLETED",
          payload: {
            path: "hw8-detail.png",
            title: "hw8-detail.png",
          },
        })}
        chat={{} as CHAT.SessionTurnSummary}
        sessionId="session-1"
      />
    );

    expect(html).toBe("");
  });
});
