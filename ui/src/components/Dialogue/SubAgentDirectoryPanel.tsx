import { memo, useEffect, useMemo, useState } from "react";
import { RefreshCw } from "lucide-react";

import { AgentTreeCanvas } from "@/components/agentTree/AgentTreeCanvas";
import { layoutAgentTree } from "@/components/agentTree/agentTreeLayout";
import { cn } from "@/lib/utils";
import { subscribeSessionRunSubmitted } from "@/events/sessionEvents";
import { conversationHistoryApi } from "@/services/agentConversation";
import type { ConversationSessionItem } from "@/services/agentConversation";
import { buildSessionTree, type SessionTreeNode } from "@/utils/sessionTree";

/**
 * 右侧工作区「会话树」tab。
 *
 * 数据源与左侧 Agent 树相同：`GET /sessions/{sessionId}/tree` 返回
 * 「根 + 全部后代」的会话树。这里直接复用同一套自上而下的多叉树画布；
 * 当前会话及其子树保持正常亮度，其余分支变淡。
 */

type Props = {
  sessionId?: string;
  onOpenSession?: (session: ConversationSessionItem) => void;
};

type AgentSessionTreeProps = {
  rows: ConversationSessionItem[];
  currentSessionId?: string;
  onOpenSession?: (session: ConversationSessionItem) => void;
};

type DirectoryState = {
  loading: boolean;
  error: string | null;
  rows: ConversationSessionItem[];
};

const noop = () => undefined;

function findSessionNode(
  node: SessionTreeNode,
  sessionId?: string
): SessionTreeNode | null {
  if (!sessionId) return null;
  if (node.session.sessionId === sessionId) return node;
  for (const child of node.children) {
    const hit = findSessionNode(child, sessionId);
    if (hit) return hit;
  }
  return null;
}

function collectSubtreeIds(node: SessionTreeNode, target: Set<string>) {
  target.add(node.session.sessionId);
  node.children.forEach((child) => collectSubtreeIds(child, target));
}

function countNodes(node: SessionTreeNode): number {
  return 1 + node.children.reduce((sum, child) => sum + countNodes(child), 0);
}

export const AgentSessionTree = memo(function AgentSessionTree({
  rows,
  currentSessionId,
  onOpenSession,
}: AgentSessionTreeProps) {
  const tree = useMemo(() => {
    if (rows.length === 0) return null;
    const { roots, orphans } = buildSessionTree(rows);
    const candidates = [...roots, ...orphans];
    const root =
      candidates.find((item) => findSessionNode(item, currentSessionId)) ??
      candidates[0] ??
      null;
    if (!root) return null;

    const current = findSessionNode(root, currentSessionId);
    const focusIds = new Set<string>();
    if (current) {
      collectSubtreeIds(current, focusIds);
    } else {
      // 当前会话不在返回结果里时不做变暗，避免整棵树都灰掉。
      collectSubtreeIds(root, focusIds);
    }
    return { root, focusIds, total: countNodes(root) };
  }, [currentSessionId, rows]);

  const layout = useMemo(
    () => (tree ? layoutAgentTree(tree.root) : null),
    [tree]
  );

  if (!tree || !layout) {
    return <div className="kimi-detail-panel-empty">暂无会话</div>;
  }

  return (
    <div className="flex h-full min-h-0 flex-col">
      <div className="px-3 pb-1 text-ui-sm text-foreground-subtlest">
        共 {tree.total} 个会话 · 当前子树 {tree.focusIds.size} 个
      </div>
      <div className="min-h-0 flex-1">
        <AgentTreeCanvas
          layout={layout}
          currentSessionId={currentSessionId}
          selectedId={currentSessionId}
          focusIds={tree.focusIds}
          dimUnfocused
          minFitZoom={0.5}
          onSelectSession={onOpenSession ?? noop}
        />
      </div>
    </div>
  );
});

export const SubAgentDirectoryPanel = memo(function SubAgentDirectoryPanel({
  sessionId,
  onOpenSession,
}: Props) {
  const [state, setState] = useState<DirectoryState>({
    loading: false,
    error: null,
    rows: [],
  });
  const [reloadToken, setReloadToken] = useState(0);

  useEffect(() => subscribeSessionRunSubmitted(() => {
    setReloadToken((token) => token + 1);
  }), []);

  useEffect(() => {
    if (!sessionId) {
      setState({ loading: false, error: null, rows: [] });
      return;
    }
    let alive = true;
    setState({ loading: true, error: null, rows: [] });
    conversationHistoryApi
      .getSessionTree(sessionId, 200)
      .then((rows) => {
        if (alive) {
          setState({ loading: false, error: null, rows });
        }
      })
      .catch((error) => {
        if (alive) {
          setState({
            loading: false,
            error: error instanceof Error ? error.message : "加载会话树失败",
            rows: [],
          });
        }
      });
    return () => {
      alive = false;
    };
  }, [reloadToken, sessionId]);

  return (
    <div className="flex h-full min-h-0 flex-col overflow-hidden">
      <div className="flex h-10 shrink-0 items-center justify-between gap-2 px-3">
        <div className="text-ui-base font-medium text-foreground">
          会话树
        </div>
        <button
          type="button"
          aria-label="刷新会话树"
          title="刷新会话树"
          onClick={() => setReloadToken((token) => token + 1)}
          className="flex size-6 items-center justify-center rounded-full text-foreground-subtle transition-colors hover:bg-hover hover:text-foreground"
        >
          <RefreshCw className={cn("size-3.5", state.loading && "animate-spin")} />
        </button>
      </div>

      <div className="min-h-0 flex-1 overflow-hidden">
        {state.error ? (
          <div className="px-3 py-4 text-ui-sm text-foreground-subtle">
            <div>{state.error}</div>
            <button
              type="button"
              onClick={() => setReloadToken((token) => token + 1)}
              className="mt-2 text-[var(--color-action)]"
            >
              重新加载
            </button>
          </div>
        ) : null}

        {!state.error && state.loading ? (
          <div className="kimi-detail-panel-empty">正在加载会话树...</div>
        ) : null}

        {!state.error && !state.loading ? (
          <AgentSessionTree
            rows={state.rows}
            currentSessionId={sessionId}
            onOpenSession={onOpenSession}
          />
        ) : null}
      </div>
    </div>
  );
});
