import { describe, expect, it } from "vitest";

import { layoutAgentTree } from "./agentTreeLayout";
import {
  agentTreeEdgePath,
  agentTreeSemanticLevel,
  completedChildCounts,
  diffAgentTreeLayout,
  resolveMessageTargetId,
} from "./agentTreeMotion";
import type { SessionTreeNode } from "@/utils/sessionTree";

function node(
  sessionId: string,
  status = "RUNNING",
  children: SessionTreeNode[] = [],
  depth = 0
): SessionTreeNode {
  return {
    session: {
      sessionId,
      title: sessionId,
      status,
      latestQueryText: "",
      runCount: 0,
      finishedRunCount: 0,
      failedRunCount: 0,
      startedAt: "2026-01-01T00:00:00",
      lastActiveAt: "2026-01-01T00:00:00",
    },
    children,
    depth,
  };
}

describe("agentTreeSemanticLevel", () => {
  it("100% 全信息、60-100% 紧凑、<60% 圆点", () => {
    expect(agentTreeSemanticLevel(1.6)).toBe("full");
    expect(agentTreeSemanticLevel(1)).toBe("full");
    expect(agentTreeSemanticLevel(0.99)).toBe("compact");
    expect(agentTreeSemanticLevel(0.6)).toBe("compact");
    expect(agentTreeSemanticLevel(0.59)).toBe("dot");
    expect(agentTreeSemanticLevel(0.3)).toBe("dot");
  });
});

describe("diffAgentTreeLayout", () => {
  it("首帧不播分裂也不播回传", () => {
    const layout = layoutAgentTree(
      node("root", "RUNNING", [node("sub_a", "SUCCESS", [], 1)])
    );
    expect(diffAgentTreeLayout(null, layout)).toEqual({
      entered: [],
      completed: [],
      moved: new Map(),
    });
  });

  it("新节点记为分裂进入并按深度错峰", () => {
    const before = layoutAgentTree(node("root"));
    const after = layoutAgentTree(
      node("root", "RUNNING", [
        node("sub_a", "RUNNING", [node("sub_b", "RUNNING", [], 2)], 1),
        node("sub_c", "RUNNING", [], 1),
      ])
    );
    const diff = diffAgentTreeLayout(before, after);
    expect(diff.entered.map((item) => item.id)).toEqual([
      "sub_a",
      "sub_c",
      "sub_b",
    ]);
    expect(diff.entered[0]).toMatchObject({ parentId: "root", staggerIndex: 0 });
    expect(diff.entered[2]).toMatchObject({ parentId: "sub_a", staggerIndex: 2 });
  });

  it("只有运行中→成功才算结果回传，失败不冒充", () => {
    const before = layoutAgentTree(
      node("root", "RUNNING", [
        node("sub_a", "RUNNING", [], 1),
        node("sub_b", "RUNNING", [], 1),
        node("sub_c", "SUCCESS", [], 1),
      ])
    );
    const after = layoutAgentTree(
      node("root", "RUNNING", [
        node("sub_a", "SUCCESS", [], 1),
        node("sub_b", "FAILED", [], 1),
        node("sub_c", "SUCCESS", [], 1),
      ])
    );
    expect(diffAgentTreeLayout(before, after).completed).toEqual([
      { id: "sub_a", parentId: "root" },
    ]);
  });

  it("既有节点坐标变化给出 FLIP 位移差", () => {
    const before = layoutAgentTree(
      node("root", "RUNNING", [node("sub_a", "RUNNING", [], 1)])
    );
    const after = layoutAgentTree(
      node("root", "RUNNING", [
        node("sub_a", "RUNNING", [], 1),
        node("sub_b", "RUNNING", [], 1),
      ])
    );
    const diff = diffAgentTreeLayout(before, after);
    expect(diff.moved.get("sub_a")?.dx).not.toBe(0);
    expect(diff.moved.has("sub_b")).toBe(false);
  });
});

describe("resolveMessageTargetId", () => {
  const ids = new Set(["root", "sub_agent-1"]);
  it("agentId 解析为确定性子会话 ID", () => {
    expect(resolveMessageTargetId("agent-1", ids)).toBe("sub_agent-1");
    expect(resolveMessageTargetId("sub_agent-1", ids)).toBe("sub_agent-1");
  });
  it("目标不在树里或为空时不画光点", () => {
    expect(resolveMessageTargetId("agent-9", ids)).toBeNull();
    expect(resolveMessageTargetId("", ids)).toBeNull();
    expect(resolveMessageTargetId(undefined, ids)).toBeNull();
  });
});

describe("agentTreeEdgePath / completedChildCounts", () => {
  it("正反向贝塞尔互为逆路径", () => {
    const layout = layoutAgentTree(
      node("root", "RUNNING", [node("sub_a", "SUCCESS", [], 1)])
    );
    const edge = layout.edges[0];
    expect(agentTreeEdgePath(edge)).toContain(`M ${edge.x1} ${edge.y1}`);
    expect(agentTreeEdgePath(edge, true)).toContain(`M ${edge.x2} ${edge.y2}`);
    expect(completedChildCounts(layout).get("root")).toBe(1);
  });
});
