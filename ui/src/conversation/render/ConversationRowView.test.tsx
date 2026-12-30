import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";

vi.mock("@/components/cuteui/AssistantMarkdown", () => ({
  AssistantMarkdown: ({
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
import {
  ConversationRowView,
  conversationPlanFromRow,
} from "./ConversationRowView";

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

describe("conversationPlanFromRow", () => {
  it("保留每步真实状态，计划卡进度随 stepStatus 更新而不是恒为 0/N", () => {
    const plan = conversationPlanFromRow(
      row({
        kind: "plan",
        status: "RUNNING",
        payload: {
          title: "执行计划",
          stages: ["调研", "实现", "验证"],
          steps: ["看代码", "改投影", "跑测试"],
          stepStatus: ["completed", "in_progress", "not_started"],
        },
      }) as never
    );
    expect(plan.stages).toEqual(["调研", "实现", "验证"]);
    expect(plan.stepStatus).toEqual([
      "completed",
      "in_progress",
      "not_started",
    ]);
  });
});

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
            status: "success",
            input: { file_path: "src/app.ts" },
            inputText: '{"file_path":"src/app.ts"}',
            output: {
              text: "",
              display: {
                kind: "read",
                path: "src/app.ts",
                snippet: "const a = 1;",
              },
            },
          },
        })}
        sessionId="session-1"
      />
    );

    expect(html).toContain("app.ts");
    expect(html).toContain("cute-tool-row");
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
            status: "success",
            input: {
              file_path: "src/app.ts",
              old_string: "const a = 1;",
              new_string: "const a = 2;",
            },
            inputText: JSON.stringify({
              file_path: "src/app.ts",
              old_string: "const a = 1;",
              new_string: "const a = 2;",
            }),
            output: {
              text: "",
              display: {
                kind: "file_diff",
                path: "src/app.ts",
                additions: 1,
                deletions: 1,
                patch:
                  "--- a/src/app.ts\n+++ b/src/app.ts\n@@ -1 +1 @@\n-const a = 1;\n+const a = 2;",
              },
            },
          },
        })}
        sessionId="session-1"
      />
    );

    expect(html).toContain("app.ts");
    expect(html).toContain("cute-tool-row");
  });

  it("renders a canonical MCP tool row with the MCP label", () => {
    const html = renderToStaticMarkup(
      <ConversationRowView
        row={row({
          kind: "toolCall",
          status: "COMPLETED",
          payload: {
            toolName: "mcp__filesystem__read_file",
            status: "success",
            input: { path: "a.ts" },
            inputText: '{"path":"a.ts"}',
            output: {
              text: "ok",
              display: {
                kind: "mcp",
                serverName: "filesystem",
                toolName: "read_file",
                result: "ok",
              },
            },
          },
        })}
        sessionId="session-1"
      />
    );

    expect(html).toContain("MCP");
    expect(html).toContain("Filesystem");
  });

  it("renders plan_approval HITL rows as a read-only plan card without approval buttons", () => {
    const html = renderToStaticMarkup(
      <ConversationRowView
        row={row({
          kind: "hitl",
          rowId: "hitl:pa-1",
          status: "WAITING_INPUT",
          payload: {
            interactionType: "plan_approval",
            approvalId: "pa-1",
            planContent: "## 计划正文\n\n- 第一步",
            planFilePath: ".cute/plan.md",
            hitlStatus: "pending",
            resolved: false,
          },
        })}
        sessionId="session-1"
        onOpenToolCard={() => undefined}
      />
    );

    expect(html).toContain("计划");
    expect(html).toContain("plan.md");
    expect(html).toContain("## 计划正文");
    expect(html).toContain("查看完整计划");
    expect(html).not.toContain("需要权限");
    expect(html).not.toContain("执行计划");
    expect(html).not.toContain("拒绝并退出");
  });

  it("keeps the plan card after approval and prefers edited plan content", () => {
    const html = renderToStaticMarkup(
      <ConversationRowView
        row={row({
          kind: "hitl",
          rowId: "hitl:pa-2",
          status: "COMPLETED",
          payload: {
            interactionType: "plan_approval",
            approvalId: "pa-2",
            planContent: "## 原计划",
            editedPlanContent: "## 修订后的计划",
            planFilePath: ".cute/plan.md",
            hitlStatus: "decided",
            approved: true,
            resolved: true,
          },
        })}
        sessionId="session-1"
      />
    );

    expect(html).toContain("## 修订后的计划");
    expect(html).not.toContain("## 原计划");
    expect(html).not.toContain("需要权限");
  });

  it("renders desktop_control HITL rows as a read-only tool row, not an interactive card", () => {
    const html = renderToStaticMarkup(
      <ConversationRowView
        row={row({
          kind: "hitl",
          rowId: "hitl:dc-1",
          status: "WAITING_INPUT",
          payload: {
            interactionType: "desktop_control",
            controlId: "dc-1",
            reason: "请登录桌面后继续",
            streamUrl: "https://desktop.test/vnc.html",
            hitlStatus: "pending",
            resolved: false,
          },
        })}
        sessionId="session-1"
      />
    );

    expect(html).toContain('data-testid="desktop-control-tool-row"');
    expect(html).toContain("正在等待桌面操作");
    expect(html).toContain("请登录桌面后继续");
    expect(html).not.toContain("在工作区查看");
    expect(html).not.toContain("我已完成");
    expect(html).not.toContain('data-testid="desktop-control-card"');
  });

  it("renders a canonical deep search row from its typed presentation", () => {
    const html = renderToStaticMarkup(
      <ConversationRowView
        row={row({
          kind: "toolCall",
          status: "RUNNING",
          payload: {
            toolName: "deep_search",
            status: "running",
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
                  },
                ],
              },
            },
          },
        })}
        sessionId="session-1"
      />
    );

    expect(html).toContain("AI agent");
    expect(html).toContain("正在检索");
  });

  it("renders the TodoWrite tool card and keeps the session_tasks row", () => {
    const todoToolHtml = renderToStaticMarkup(
      <ConversationRowView
        row={row({
          kind: "toolCall",
          status: "COMPLETED",
          payload: {
            toolName: "todo_write",
            status: "success",
            input: {
              todos: [{ id: "1", content: "检索必要的信息或数据" }],
            },
            inputText:
              '{"todos":[{"id":"1","content":"检索必要的信息或数据"}]}',
            output: {
              text: "ok",
              display: {
                kind: "todo",
                steps: [
                  {
                    id: "1",
                    title: "检索必要的信息或数据",
                    status: "in_progress",
                  },
                ],
              },
            },
          },
        })}
        sessionId="session-1"
      />
    );
    expect(todoToolHtml).toContain("待办");
    expect(todoToolHtml).toContain("检索必要的信息或数据");
    expect(todoToolHtml).toContain("0/1");

    const sessionTasksHtml = renderToStaticMarkup(
      <ConversationRowView
        row={row({
          kind: "systemNotice",
          status: "COMPLETED",
          payload: {
            messageType: "session_tasks",
            stage: {
              tasks: [
                {
                  id: "1",
                  subject: "检索必要的信息或数据",
                  status: "in_progress",
                },
              ],
            },
          },
        })}
        sessionId="session-1"
      />
    );
    expect(sessionTasksHtml).toContain('data-testid="session-task-transitions"');
    expect(sessionTasksHtml).toContain("检索必要的信息或数据");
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
        sessionId="session-1"
      />
    );

    expect(html).toBe("");
  });

  it("drops a deep_search artifact row that duplicates the tool card", () => {
    const html = renderToStaticMarkup(
      <ConversationRowView
        row={row({
          kind: "artifact",
          status: "COMPLETED",
          payload: {
            path: "diag-ds-final.md",
            title: "diag-ds-final.md",
            toolName: "deep_search",
            previewUrl:
              "https://files.example.com/session/diag-ds-final.md",
            downloadUrl:
              "https://oss.example.com/session/diag-ds-final.md",
          },
        })}
        sessionId="session-1"
      />
    );

    expect(html).toBe("");
  });
});
