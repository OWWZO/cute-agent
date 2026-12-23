import { isActiveSessionStatus } from "@/utils/sessionStatus";

import type {
  AgentTreeLayout,
  AgentTreeLayoutEdge,
} from "./agentTreeLayout";

/**
 * 集群树动效的纯模型层：只从真实布局快照 diff 与真实事件派生动画，
 * 不造假进度、不假装消息已送达。
 *
 * - 节点分裂：新节点相对上一帧布局「新出现」才算创建，首帧整棵树不播
 *   （打开面板时既有节点不是刚分裂出来的）。
 * - 结果回传：节点状态由运行中真实迁移到成功终态才触发；首帧已是
 *   成功、或失败/停止，都不冒充「结果回传」。
 * - 消息光点：只表现「已发送」这一可确认事实（send_message 工具行在
 *   流式中真实出现），光点到达目标节点不等于对方已读/已处理。
 */

/** 语义缩放档位：100% 全信息、60–100% 紧凑、<60% 圆点拓扑。 */
export type AgentTreeSemanticLevel = "full" | "compact" | "dot";

export function agentTreeSemanticLevel(zoom: number): AgentTreeSemanticLevel {
  if (zoom >= 1) return "full";
  if (zoom >= 0.6) return "compact";
  return "dot";
}

export function isCompletedSessionStatus(status?: string | null): boolean {
  const value = (status || "").toUpperCase();
  return value === "SUCCESS" || value === "COMPLETED";
}

export type AgentTreeEnteredNode = {
  id: string;
  parentId?: string;
  /** 同批新节点的错峰序号（按深度、再按横向位置），封顶避免长队。 */
  staggerIndex: number;
};

export type AgentTreeCompletion = {
  id: string;
  parentId: string;
};

export type AgentTreeLayoutDiff = {
  entered: AgentTreeEnteredNode[];
  completed: AgentTreeCompletion[];
  /** 既有节点的新旧坐标差，画布用它做 FLIP 滑行而不是跳位。 */
  moved: Map<string, { dx: number; dy: number }>;
};

const MAX_STAGGER_INDEX = 8;

export function diffAgentTreeLayout(
  previous: AgentTreeLayout | null,
  next: AgentTreeLayout
): AgentTreeLayoutDiff {
  if (!previous) {
    return { entered: [], completed: [], moved: new Map() };
  }
  const previousById = new Map(previous.nodes.map((item) => [item.id, item]));
  const enteredRaw = next.nodes.filter((item) => !previousById.has(item.id));
  const entered = [...enteredRaw]
    .sort(
      (left, right) =>
        left.node.depth - right.node.depth || left.x - right.x
    )
    .map((item, index) => ({
      id: item.id,
      parentId: item.parentId,
      staggerIndex: Math.min(index, MAX_STAGGER_INDEX),
    }));

  const completed: AgentTreeCompletion[] = [];
  const moved = new Map<string, { dx: number; dy: number }>();
  for (const item of next.nodes) {
    const before = previousById.get(item.id);
    if (!before) continue;
    if (before.x !== item.x || before.y !== item.y) {
      moved.set(item.id, { dx: item.x - before.x, dy: item.y - before.y });
    }
    if (
      item.parentId &&
      isActiveSessionStatus(before.node.session.status) &&
      isCompletedSessionStatus(item.node.session.status)
    ) {
      completed.push({ id: item.id, parentId: item.parentId });
    }
  }
  return { entered, completed, moved };
}

/**
 * send_message 的 `to` 是 agentId，子会话 ID 由它确定性派生为
 * `sub_{agentId}`（后端 SubAgentContextFactory）。只在目标确实存在于
 * 当前树时才解析成功；解析不到就不画光点，宁缺勿错指。
 */
export function resolveMessageTargetId(
  to: string | undefined | null,
  nodeIds: ReadonlySet<string>
): string | null {
  const target = (to || "").trim();
  if (!target) return null;
  if (nodeIds.has(target)) return target;
  const childSessionId = `sub_${target}`;
  return nodeIds.has(childSessionId) ? childSessionId : null;
}

/** 父子连线的三次贝塞尔路径；reverse 时沿子→父方向回传。 */
export function agentTreeEdgePath(
  edge: AgentTreeLayoutEdge,
  reverse = false
): string {
  const bendY = (edge.y1 + edge.y2) / 2;
  return reverse
    ? `M ${edge.x2} ${edge.y2} C ${edge.x2} ${bendY}, ${edge.x1} ${bendY}, ${edge.x1} ${edge.y1}`
    : `M ${edge.x1} ${edge.y1} C ${edge.x1} ${bendY}, ${edge.x2} ${bendY}, ${edge.x2} ${edge.y2}`;
}

/** 每个父节点已完成（成功终态）的直接子节点数，来自真实状态。 */
export function completedChildCounts(
  layout: AgentTreeLayout
): Map<string, number> {
  const counts = new Map<string, number>();
  for (const item of layout.nodes) {
    if (
      item.parentId &&
      isCompletedSessionStatus(item.node.session.status)
    ) {
      counts.set(item.parentId, (counts.get(item.parentId) ?? 0) + 1);
    }
  }
  return counts;
}
