import { describe, expect, it } from "vitest";

import {
  AGENT_TREE_NODE_HEIGHT,
  AGENT_TREE_NODE_WIDTH,
  agentTreeDialogSize,
  layoutAgentTree,
} from "./agentTreeLayout";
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

describe("layoutAgentTree", () => {
  it("places the root on top and children below it", () => {
    const layout = layoutAgentTree(
      node("root", [node("child-1", [], 1), node("child-2", [], 1)])
    );
    const byId = new Map(layout.nodes.map((item) => [item.id, item]));

    expect(byId.get("root")!.y).toBe(0);
    expect(byId.get("child-1")!.y).toBe(AGENT_TREE_NODE_HEIGHT + 56);
    expect(byId.get("child-2")!.y).toBe(AGENT_TREE_NODE_HEIGHT + 56);
  });

  it("spreads siblings horizontally and centers the parent above them", () => {
    const layout = layoutAgentTree(
      node("root", [node("child-1", [], 1), node("child-2", [], 1)])
    );
    const byId = new Map(layout.nodes.map((item) => [item.id, item]));
    const child1 = byId.get("child-1")!;
    const child2 = byId.get("child-2")!;
    const root = byId.get("root")!;

    expect(child1.x).not.toBe(child2.x);
    expect(root.x).toBe((child1.x + child2.x) / 2);
    expect(layout.width).toBeGreaterThanOrEqual(AGENT_TREE_NODE_WIDTH * 2);
  });

  it("keeps parent-child edges with bottom-to-top anchor points", () => {
    const layout = layoutAgentTree(
      node("root", [
        node("child-1", [node("grandchild-1", [], 2)], 1),
        node("child-2", [], 1),
      ])
    );

    expect(layout.edges.map((edge) => edge.id).sort()).toEqual([
      "child-1->grandchild-1",
      "root->child-1",
      "root->child-2",
    ]);
    const rootEdge = layout.edges.find((edge) => edge.id === "root->child-1")!;
    expect(rootEdge.y1).toBe(AGENT_TREE_NODE_HEIGHT);
    expect(rootEdge.y2).toBe(AGENT_TREE_NODE_HEIGHT + 56);
  });

  it("reports the number of levels in the tree", () => {
    const layout = layoutAgentTree(
      node("root", [node("child-1", [node("grandchild-1", [], 2)], 1)])
    );

    expect(layout.depth).toBe(3);
  });

  it("returns nodes in root-to-leaf reading order", () => {
    const layout = layoutAgentTree(
      node("root", [node("child-1", [], 1), node("child-2", [], 1)])
    );

    expect(layout.nodes.map((item) => item.id)).toEqual([
      "root",
      "child-1",
      "child-2",
    ]);
  });
});

describe("agentTreeDialogSize", () => {
  it("shrinks the dialog for a shallow tree instead of 88vh", () => {
    const layout = layoutAgentTree(
      node("root", [node("a", [], 1), node("b", [], 1), node("c", [], 1)])
    );
    const size = agentTreeDialogSize(layout);
    expect(size.height).toBe(360);
    expect(size.width).toBeLessThan(900);
  });

  it("caps deep or wide trees at the previous maximum", () => {
    expect(agentTreeDialogSize({ width: 4000, height: 3000 })).toEqual({
      width: 1500,
      height: 860,
    });
    expect(agentTreeDialogSize(null)).toEqual({ width: 1100, height: 560 });
  });
});
