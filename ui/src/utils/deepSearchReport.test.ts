import { describe, expect, it } from "vitest";
import type { ConversationRow } from "@/conversation/protocol/rows";
import { resolveDeepSearchReport } from "./deepSearchReport";

function toolRow(payload: Record<string, unknown>): ConversationRow {
  return {
    rowId: "tool:call-1",
    kind: "toolCall",
    payload,
  } as unknown as ConversationRow;
}

function artifactRow(
  payload: Record<string, unknown>,
  parentRowId = "tool:call-1"
): ConversationRow {
  return {
    rowId: "artifact:1",
    kind: "artifact",
    parentRowId,
    payload,
  } as unknown as ConversationRow;
}

function workspaceFile(name: string, url = "http://127.0.0.1:1601/preview/1"): CHAT.TFile {
  return {
    name,
    url,
    previewUrl: url,
    downloadUrl: url,
    relativePath: name,
    type: "md",
    size: 1024,
    missing: false,
  };
}

describe("resolveDeepSearchReport", () => {
  it("prefers the tool row artifact preview url", () => {
    const match = resolveDeepSearchReport({
      rows: [
        toolRow({
          toolName: "deep_search",
          input: { reportFileName: "e2e-ds-live.md" },
          output: { display: { kind: "deep_search", stage: "report" } },
          artifacts: [
            {
              name: "e2e-ds-live.md",
              relativePath: "e2e-ds-live.md",
              previewUrl: "http://127.0.0.1:1601/preview/live",
              size: 10444,
            },
          ],
        }),
      ],
      workspaceFiles: [],
      sessionId: "session-1",
    });

    expect(match?.fileName).toBe("e2e-ds-live.md");
    expect(match?.file?.url).toBe("http://127.0.0.1:1601/preview/live");
  });

  it("falls back to session workspace files after summary hides the tool row", () => {
    const match = resolveDeepSearchReport({
      rows: [],
      workspaceFiles: [workspaceFile("e2e-ds-live.md")],
      sessionId: "session-1",
      rememberedName: "e2e-ds-live.md",
    });

    expect(match).toEqual({
      rowId: "workspace:e2e-ds-live.md",
      fileName: "e2e-ds-live.md",
      file: expect.objectContaining({ name: "e2e-ds-live.md" }),
    });
  });

  it("resolves the report from a summary artifact row carrying source tool name", () => {
    const match = resolveDeepSearchReport({
      rows: [
        artifactRow({
          path: "e2e-ds-final.md",
          title: "e2e-ds-final.md",
          previewUrl: "http://127.0.0.1:1601/preview/final",
          downloadUrl: "http://127.0.0.1:1601/download/final",
          size: 5245,
          toolName: "deep_search",
        }),
      ],
      workspaceFiles: [],
      sessionId: "session-1",
    });

    expect(match?.rowId).toBe("tool:call-1");
    expect(match?.fileName).toBe("e2e-ds-final.md");
    expect(match?.file?.url).toBe("http://127.0.0.1:1601/preview/final");
  });

  it("reads reportFileName from streaming inputText when input is not materialized yet", () => {
    const match = resolveDeepSearchReport({
      rows: [
        toolRow({
          toolName: "deep_search",
          inputText: JSON.stringify({ reportFileName: "e2e-ds-live.md" }),
          output: { display: { kind: "deep_search", stage: "extend" } },
        }),
      ],
      workspaceFiles: [workspaceFile("e2e-ds-live.md")],
      sessionId: "session-1",
    });

    expect(match?.fileName).toBe("e2e-ds-live.md");
  });

  it("returns undefined when no report was observed and no workspace match exists", () => {
    expect(
      resolveDeepSearchReport({
        rows: [],
        workspaceFiles: [],
        sessionId: "session-1",
      })
    ).toBeUndefined();
  });
});
