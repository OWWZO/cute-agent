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

function row(overrides: Partial<ConversationRow>): ConversationRow {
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
  };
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
        chat={{} as CHAT.ChatItem}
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
        chat={{} as CHAT.ChatItem}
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
            status: "running",
          },
        })}
        chat={{} as CHAT.ChatItem}
        sessionId="session-1"
        streaming
      />
    );

    expect(html).toBe("");
  });
});
