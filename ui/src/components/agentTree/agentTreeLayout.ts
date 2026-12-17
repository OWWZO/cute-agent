import type { SessionTreeNode } from "@/utils/sessionTree";

export const AGENT_TREE_NODE_WIDTH = 184;
export const AGENT_TREE_NODE_HEIGHT = 64;

const SIBLING_GAP = 18;
const LEVEL_GAP = 56;

export type AgentTreeLayoutNode = {
  node: SessionTreeNode;
  id: string;
  x: number;
  y: number;
  parentId?: string;
};

export type AgentTreeLayoutEdge = {
  id: string;
  from: string;
  to: string;
  x1: number;
  y1: number;
  x2: number;
  y2: number;
};

export type AgentTreeLayout = {
  nodes: AgentTreeLayoutNode[];
  edges: AgentTreeLayoutEdge[];
  width: number;
  height: number;
  depth: number;
};

/**
 * 把会话树排成根在上、子节点向下的多叉树。
 *
 * 叶子节点按顺序占用横向槽位，父节点居中在首尾子节点的中间，
 * 因此兄弟子树不会重叠，任意宽度的分支都能稳定展开。
 */
export function layoutAgentTree(root: SessionTreeNode): AgentTreeLayout {
  const nodes: AgentTreeLayoutNode[] = [];
  const rawEdges: { from: string; to: string }[] = [];
  let nextLeafX = 0;
  let maxDepth = 0;

  const walk = (
    current: SessionTreeNode,
    depth: number,
    parentId?: string
  ): number => {
    const id = current.session.sessionId;
    maxDepth = Math.max(maxDepth, depth);

    let x: number;
    if (current.children.length === 0) {
      x = nextLeafX;
      nextLeafX += AGENT_TREE_NODE_WIDTH + SIBLING_GAP;
    } else {
      const childXs = current.children.map((child) =>
        walk(child, depth + 1, id)
      );
      x = (childXs[0] + childXs[childXs.length - 1]) / 2;
      current.children.forEach((child) => {
        rawEdges.push({ from: id, to: child.session.sessionId });
      });
    }

    nodes.push({
      node: current,
      id,
      x,
      y: depth * (AGENT_TREE_NODE_HEIGHT + LEVEL_GAP),
      parentId,
    });
    return x;
  };

  walk(root, 0);

  const byId = new Map(nodes.map((item) => [item.id, item]));
  const edges = rawEdges.flatMap<AgentTreeLayoutEdge>((edge) => {
    const from = byId.get(edge.from);
    const to = byId.get(edge.to);
    if (!from || !to) return [];
    return [
      {
        id: `${edge.from}->${edge.to}`,
        ...edge,
        x1: from.x + AGENT_TREE_NODE_WIDTH / 2,
        y1: from.y + AGENT_TREE_NODE_HEIGHT,
        x2: to.x + AGENT_TREE_NODE_WIDTH / 2,
        y2: to.y,
      },
    ];
  });

  return {
    // 布局计算必须后序（父节点要等子节点定完横向中心），但对外按「根在上、
    // 子在下」的阅读顺序返回，避免树视图 / 无障碍读屏先读到子会话。
    nodes: [...nodes].sort((left, right) => left.y - right.y),
    edges,
    width: Math.max(AGENT_TREE_NODE_WIDTH, nextLeafX - SIBLING_GAP),
    height: (maxDepth + 1) * AGENT_TREE_NODE_HEIGHT + maxDepth * LEVEL_GAP,
    depth: maxDepth + 1,
  };
}
