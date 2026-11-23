import type { ConversationSessionItem } from "@/services/agentConversation";
import type { SessionTreeNode } from "@/utils/sessionTree";

export type AgentTreeSummary = {
  sessionCount: number;
  depth: number;
};

/** 当前会话不在树接口结果里时，用它作为根节点。 */
export function sessionAsRoot(session: ConversationSessionItem): SessionTreeNode {
  return { session, children: [], depth: 0 };
}

/** 标题栏用的轻量统计：会话总数与最大层级（根为第 1 层）。 */
export function summarizeAgentTree(root: SessionTreeNode): AgentTreeSummary {
  let sessionCount = 0;
  let depth = 0;

  const walk = (node: SessionTreeNode) => {
    sessionCount += 1;
    depth = Math.max(depth, node.depth + 1);
    node.children.forEach(walk);
  };

  walk(root);
  return { sessionCount, depth };
}
