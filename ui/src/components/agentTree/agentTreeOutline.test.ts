import { describe, expect, it } from "vitest";

import { sessionAsRoot, summarizeAgentTree } from "./agentTreeOutline";
import type { SessionTreeNode } from "@/utils/sessionTree";

const session = (sessionId: string, title = sessionId) => ({
  sessionId,
  title,
  status: "SUCCESS",
  latestQueryText: "",
  runCount: 0,
  finishedRunCount: 0,
  failedRunCount: 0,
  startedAt: "2026-01-01T00:00:00",
  lastActiveAt: "2026-01-01T00:00:00",
});

function node(
  sessionId: string,
  children: SessionTreeNode[] = [],
  depth = 0
): SessionTreeNode {
  return { session: session(sessionId), children, depth };
}

describe("summarizeAgentTree", () => {
  it("counts every session and reports the deepest level", () => {
    const root = node("root", [
      node("child-1", [node("grandchild-1", [], 2)], 1),
      node("child-2", [], 1),
    ]);

    expect(summarizeAgentTree(root)).toEqual({ sessionCount: 4, depth: 3 });
  });

  it("reports a single-node tree as one level", () => {
    expect(summarizeAgentTree(node("root"))).toEqual({
      sessionCount: 1,
      depth: 1,
    });
  });
});

describe("sessionAsRoot", () => {
  it("wraps a session row without children", () => {
    const root = sessionAsRoot(session("local-root"));

    expect(root.session.sessionId).toBe("local-root");
    expect(root.children).toEqual([]);
    expect(root.depth).toBe(0);
  });
});
