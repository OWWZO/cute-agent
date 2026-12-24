import { memo, useEffect, useMemo, useRef, useState } from "react";
import { RefreshCw } from "lucide-react";
import { SpinningIcon } from "@/components/ui/spinner";

import { AgentTreeCanvas } from "@/components/agentTree/AgentTreeCanvas";
import { layoutAgentTree } from "@/components/agentTree/agentTreeLayout";
import { cn } from "@/lib/utils";
import { SimpleTooltip } from "@/components/ui/tooltip";
import {
  subscribeAgentMessageSent,
  subscribeSessionRunSubmitted,
  subscribeSessionRunWake,
} from "@/events/sessionEvents";
import { isActiveSessionStatus } from "@/utils/sessionStatus";
import { conversationHistoryApi } from "@/services/agentConversation";
import type {
  ConversationSessionItem,
  SubagentDirectoryEntry,
} from "@/services/agentConversation";
import { buildSessionTree, type SessionTreeNode } from "@/utils/sessionTree";
import { useSessionSubagents } from "@/conversation/data/useSessionSubagents";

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

function entrySession(entry: SubagentDirectoryEntry): ConversationSessionItem {
  const status =
    entry.status === "success"
      ? "SUCCESS"
      : entry.status === "failed" || entry.status === "lost"
        ? "FAILED"
        : entry.status === "cancelled"
          ? "STOPPED"
          : entry.status === "waiting" || entry.status === "blocked"
            ? "WAITING_INPUT"
            : "RUNNING";
  return {
    sessionId: entry.childSessionId || "",
    title: entry.title || entry.agentId || "子 Agent",
    status,
    sessionKind: "subagent",
    parentSessionId: null,
    subAgentType: entry.subagentType,
    latestQueryText: "",
    runCount: 0,
    finishedRunCount: 0,
    failedRunCount: 0,
    startedAt: entry.startedAt || "",
    lastActiveAt: entry.endedAt || entry.startedAt || "",
  };
}

function DirectoryEntryRow({
  entry,
  onOpenSession,
}: {
  entry: SubagentDirectoryEntry;
  onOpenSession?: (session: ConversationSessionItem) => void;
}) {
  const openable = Boolean(entry.childSessionId && onOpenSession);
  const statusColor =
    entry.status === "success"
      ? "bg-status-success-text"
      : entry.status === "failed" || entry.status === "lost"
        ? "bg-status-failed-text"
        : entry.status === "cancelled"
          ? "bg-status-neutral-text"
          : entry.status === "waiting" || entry.status === "blocked"
            ? "bg-status-pending-text"
            : "bg-status-running-text";
  const row = (
    <button
      type="button"
      disabled={!openable}
      onClick={() => {
        if (openable) {
          onOpenSession?.(entrySession(entry));
        }
      }}
      className={cn(
        "flex w-full items-start gap-2 rounded-lg px-3 py-2 text-left transition-colors",
        openable ? "hover:bg-hover" : "cursor-default"
      )}
      data-testid="subagent-directory-row"
    >
      <span
        className={cn(
          "mt-1.5 size-1.5 shrink-0 rounded-full",
          statusColor
        )}
        aria-hidden="true"
      />
      <span className="flex min-w-0 flex-1 flex-col gap-0.5">
        <span className="truncate text-ui-sm text-foreground">
          {entry.title || entry.agentId || entry.childSessionId || "子 Agent"}
        </span>
        <span className="truncate text-ui-sm text-foreground-subtle">
          {[
            entry.status === "waiting" || entry.status === "blocked"
              ? "待处理"
              : entry.status === "failed" || entry.status === "lost"
                ? "失败"
                : entry.status === "success"
                  ? "已完成"
                  : entry.status === "cancelled"
                    ? "已停止"
                    : "运行中",
            entry.summary?.split(/\r?\n/).find((line) => line.trim())?.trim(),
            entry.subagentType,
          ]
            .filter(Boolean)
            .join(" · ")}
        </span>
      </span>
    </button>
  );
  // 原始 childSessionId 不进主界面，只在 tooltip 里供排障核对。
  return entry.childSessionId ? (
    <SimpleTooltip label={entry.childSessionId} side="left">
      {row}
    </SimpleTooltip>
  ) : (
    row
  );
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
    return <div className="cute-detail-panel-empty">暂无会话</div>;
  }

  return (
    <div className="flex h-full min-h-0 flex-col">
      <div className="px-3 pb-1 text-ui-sm text-foreground-subtle">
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
  const [view, setView] = useState<"tree" | "directory">("tree");
  const [state, setState] = useState<DirectoryState>({
    loading: false,
    error: null,
    rows: [],
  });
  const [reloadToken, setReloadToken] = useState(0);
  const directory = useSessionSubagents(sessionId, view === "directory");

  useEffect(() => subscribeSessionRunSubmitted(() => {
    setReloadToken((token) => token + 1);
  }), []);

  // 子 Agent 完成/唤醒与 send_message 都会改变树形与状态：真实事件触发
  // 增量刷新，分裂/回传/光点动画才有新旧两帧可 diff。
  useEffect(() => {
    if (!sessionId) return;
    const reload = () => setReloadToken((token) => token + 1);
    const offWake = subscribeSessionRunWake((detail) => {
      if (detail.sessionId === sessionId) reload();
    });
    const offMessage = subscribeAgentMessageSent((detail) => {
      if (detail.fromSessionId === sessionId) reload();
    });
    return () => {
      offWake();
      offMessage();
    };
  }, [sessionId]);

  // 有节点运行中时低频轮询真实状态（完成回传靠状态迁移触发）；
  // 全部终态即停，不做无谓请求。
  const hasActiveNode = state.rows.some((row) =>
    isActiveSessionStatus(row.status)
  );
  useEffect(() => {
    if (!sessionId || view !== "tree" || !hasActiveNode) return;
    const timer = window.setInterval(() => {
      setReloadToken((token) => token + 1);
    }, 4000);
    return () => window.clearInterval(timer);
  }, [hasActiveNode, sessionId, view]);

  const previousSessionIdRef = useRef<string | undefined>(undefined);
  useEffect(() => {
    if (previousSessionIdRef.current !== sessionId) {
      previousSessionIdRef.current = sessionId;
      setState({ loading: Boolean(sessionId), error: null, rows: [] });
    }
    if (!sessionId) {
      setState({ loading: false, error: null, rows: [] });
      return;
    }
    let alive = true;
    // 增量刷新保留旧行：整树闪空会卸载画布，分裂/回传动画无从 diff。
    setState((previous) => ({
      loading: previous.rows.length === 0,
      error: null,
      rows: previous.rows,
    }));
    conversationHistoryApi
      .getSessionTree(sessionId, 200)
      .then((rows) => {
        if (alive) {
          setState({ loading: false, error: null, rows });
        }
      })
      .catch((error) => {
        if (alive) {
          setState((previous) => ({
            loading: false,
            error: error instanceof Error ? error.message : "加载会话树失败",
            rows: previous.rows,
          }));
        }
      });
    return () => {
      alive = false;
    };
  }, [reloadToken, sessionId]);

  return (
    <div className="flex h-full min-h-0 flex-col overflow-hidden">
      <div className="flex h-10 shrink-0 items-center justify-between gap-2 px-3">
        <div className="flex items-center gap-2">
          <div className="text-ui-base font-normal text-foreground">
            会话树
          </div>
          <div className="flex items-center gap-0.5 rounded-full bg-hover p-0.5">
            <button
              type="button"
              onClick={() => setView("tree")}
              className={cn(
                "rounded-full px-2 py-0.5 text-ui-xs transition-colors",
                view === "tree"
                  ? "bg-background text-foreground"
                  : "text-foreground-subtle hover:text-foreground"
              )}
              data-testid="subagent-view-tree"
            >
              树
            </button>
            <button
              type="button"
              onClick={() => setView("directory")}
              className={cn(
                "rounded-full px-2 py-0.5 text-ui-xs transition-colors",
                view === "directory"
                  ? "bg-background text-foreground"
                  : "text-foreground-subtle hover:text-foreground"
              )}
              data-testid="subagent-view-directory"
            >
              目录
            </button>
          </div>
        </div>
        <SimpleTooltip label="刷新会话树">
        <button
          type="button"
          aria-label="刷新会话树"
          onClick={() => {
            setReloadToken((token) => token + 1);
            directory.refresh();
          }}
          className="flex size-6 items-center justify-center rounded-full text-foreground-subtle transition-colors hover:bg-hover hover:text-foreground"
        >
          <SpinningIcon
            spinning={view === "tree" ? state.loading : directory.loading}
          >
            <RefreshCw className="size-3.5" />
          </SpinningIcon>
        </button>
        </SimpleTooltip>
      </div>

      <div className="min-h-0 flex-1 overflow-hidden">
        {view === "tree" ? (
          <>
            {state.error && state.rows.length === 0 ? (
              <div className="px-3 py-4 text-ui-sm text-foreground-subtle">
                <div>{state.error}</div>
                <button
                  type="button"
                  onClick={() => setReloadToken((token) => token + 1)}
                  className="mt-2 text-action"
                >
                  重新加载
                </button>
              </div>
            ) : null}

            {state.loading && state.rows.length === 0 ? (
              <div className="cute-detail-panel-empty">正在加载会话树...</div>
            ) : null}

            {state.rows.length > 0 || (!state.error && !state.loading) ? (
              <AgentSessionTree
                rows={state.rows}
                currentSessionId={sessionId}
                onOpenSession={onOpenSession}
              />
            ) : null}
          </>
        ) : (
          <div
            className="flex h-full min-h-0 flex-col overflow-y-auto"
            data-testid="subagent-directory"
          >
            {directory.error ? (
              <div className="mx-3 mt-2 flex items-center justify-between gap-2 rounded-lg bg-status-failed-bg px-2.5 py-2 text-ui-sm text-status-failed-text">
                <span>{directory.error}</span>
                <button
                  type="button"
                  className="shrink-0 underline"
                  onClick={directory.refresh}
                >
                  重试
                </button>
              </div>
            ) : null}
            {directory.data?.degraded ? (
              <div className="mx-3 mt-2 rounded-lg bg-status-pending-bg px-2.5 py-2 text-ui-sm text-status-pending-text">
                名册刷新失败，当前显示上次结果
              </div>
            ) : null}
            {directory.loading && !directory.data ? (
              <div className="cute-detail-panel-empty">
                正在加载子 Agent 目录...
              </div>
            ) : null}
            {!directory.loading && directory.data ? (
              <>
                <div className="px-3 pb-1 pt-2 text-ui-sm font-normal text-foreground-subtle">
                  运行中 · {directory.data.running.length}
                </div>
                {directory.data.running.length === 0 ? (
                  <div className="px-3 py-2 text-ui-sm text-foreground-subtle">
                    暂无运行中的子 Agent
                  </div>
                ) : (
                  directory.data.running.map((entry) => (
                    <DirectoryEntryRow
                      key={
                        entry.childSessionId ||
                        entry.toolCallId ||
                        entry.agentId
                      }
                      entry={entry}
                      onOpenSession={onOpenSession}
                    />
                  ))
                )}
                <div className="px-3 pb-1 pt-3 text-ui-sm font-normal text-foreground-subtle">
                  已结束 · {directory.data.ended.total}
                </div>
                {directory.data.ended.items.length === 0 ? (
                  <div className="px-3 py-2 text-ui-sm text-foreground-subtle">
                    暂无已结束的子 Agent
                  </div>
                ) : (
                  directory.data.ended.items.map((entry) => (
                    <DirectoryEntryRow
                      key={
                        entry.childSessionId ||
                        entry.toolCallId ||
                        entry.agentId
                      }
                      entry={entry}
                      onOpenSession={onOpenSession}
                    />
                  ))
                )}
                {directory.data.ended.hasMore ? (
                  <button
                    type="button"
                    onClick={directory.loadMore}
                    disabled={directory.loadingMore}
                    className="mx-3 my-2 rounded-lg py-2 text-ui-sm text-action transition-colors hover:bg-hover disabled:opacity-50"
                    data-testid="subagent-directory-load-more"
                  >
                    {directory.loadingMore ? "加载中..." : "加载更多"}
                  </button>
                ) : null}
              </>
            ) : null}
          </div>
        )}
      </div>
    </div>
  );
});
