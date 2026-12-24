import { useEffect, useMemo, useRef, useState } from "react";
import { GitBranch, RefreshCw } from "lucide-react";

import { AgentTreeCanvas } from "@/components/agentTree/AgentTreeCanvas";
import {
  agentTreeDialogSize,
  layoutAgentTree,
} from "@/components/agentTree/agentTreeLayout";
import {
  sessionAsRoot,
  summarizeAgentTree,
} from "@/components/agentTree/agentTreeOutline";
import { Button } from "@/components/ui/button";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import {
  subscribeAgentMessageSent,
  subscribeSessionRunWake,
} from "@/events/sessionEvents";
import { cn } from "@/lib/utils";
import { isActiveSessionStatus } from "@/utils/sessionStatus";
import { conversationHistoryApi } from "@/services/agentConversation";
import type { ConversationSessionItem } from "@/services/agentConversation";
import { buildSessionTree, type SessionTreeNode } from "@/utils/sessionTree";

type AgentTreeDialogProps = {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  session: ConversationSessionItem | null;
  onSelectSession: (session: ConversationSessionItem) => void;
};

type AgentTreeState = {
  loading: boolean;
  error: string | null;
  rows: ConversationSessionItem[];
};

function rootFromRows(
  rows: ConversationSessionItem[],
  session: ConversationSessionItem
): SessionTreeNode {
  const { roots } = buildSessionTree(rows);
  const matching = roots.find(
    (root) => root.session.sessionId === session.sessionId
  );
  return matching || sessionAsRoot(session);
}

export default function AgentTreeDialog({
  open,
  onOpenChange,
  session,
  onSelectSession,
}: AgentTreeDialogProps) {
  const sessionId = session?.sessionId;
  const [treeState, setTreeState] = useState<AgentTreeState>({
    loading: false,
    error: null,
    rows: [],
  });
  const treeStateRef = useRef<AgentTreeState>(treeState);
  const retryRef = useRef<() => void>(() => undefined);

  useEffect(() => {
    if (!open || !sessionId) {
      return;
    }
    let alive = true;
    // 增量刷新保留旧行，避免画布卸载后分裂/回传动画无从 diff。
    treeStateRef.current = {
      loading: treeStateRef.current.rows.length === 0,
      error: null,
      rows: treeStateRef.current.rows,
    };
    setTreeState(treeStateRef.current);
    conversationHistoryApi
      .getSessionTree(sessionId)
      .then((rows) => {
        if (!alive) return;
        treeStateRef.current = {
          loading: false,
          error: null,
          rows,
        };
        setTreeState(treeStateRef.current);
      })
      .catch((error) => {
        if (!alive) return;
        treeStateRef.current = {
          loading: false,
          error: error instanceof Error ? error.message : "加载 Agent 树失败",
          rows: treeStateRef.current.rows,
        };
        setTreeState(treeStateRef.current);
      });
    return () => {
      alive = false;
    };
  }, [open, sessionId]);

  // 打开期间有节点运行中时低频轮询真实状态；wake/消息事件即时刷新。
  const [liveToken, setLiveToken] = useState(0);
  const hasActiveNode = treeState.rows.some((row) =>
    isActiveSessionStatus(row.status)
  );
  useEffect(() => {
    if (!open || !sessionId || !hasActiveNode) return;
    const timer = window.setInterval(
      () => setLiveToken((token) => token + 1),
      4000
    );
    return () => window.clearInterval(timer);
  }, [hasActiveNode, open, sessionId]);
  useEffect(() => {
    if (!open || !sessionId) return;
    const reload = () => setLiveToken((token) => token + 1);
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
  }, [open, sessionId]);
  useEffect(() => {
    if (liveToken > 0) retryRef.current();
  }, [liveToken]);

  const root = useMemo(() => {
    if (!session) {
      return null;
    }
    return rootFromRows(treeState.rows, session);
  }, [session, treeState.rows]);

  const layout = useMemo(
    () => (root ? layoutAgentTree(root) : null),
    [root]
  );

  const dialogSize = agentTreeDialogSize(layout);

  const summary = useMemo(
    () => (root ? summarizeAgentTree(root) : null),
    [root]
  );

  const summaryText = summary
    ? summary.sessionCount <= 1
      ? "1 个会话"
      : `共 ${summary.sessionCount} 个会话 · ${summary.depth} 层`
    : null;

  const retry = () => {
    if (!sessionId) return;
    treeStateRef.current = {
      loading: treeStateRef.current.rows.length === 0,
      error: null,
      rows: treeStateRef.current.rows,
    };
    setTreeState(treeStateRef.current);
    conversationHistoryApi
      .getSessionTree(sessionId)
      .then((rows) => {
        treeStateRef.current = { loading: false, error: null, rows };
        setTreeState(treeStateRef.current);
      })
      .catch((error) => {
        treeStateRef.current = {
          loading: false,
          error: error instanceof Error ? error.message : "加载 Agent 树失败",
          rows: treeStateRef.current.rows,
        };
        setTreeState(treeStateRef.current);
      });
  };
  retryRef.current = retry;

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent
        className="flex max-w-[min(96vw,1500px)] flex-col gap-0 overflow-hidden rounded-3xl p-0 shadow-xl transition-[width,height] duration-[var(--duration-panel)] motion-reduce:transition-none sm:max-w-[min(96vw,1500px)]"
        style={{
          width: `min(calc(100vw - 2rem), ${dialogSize.width}px)`,
          height: `min(88vh, ${dialogSize.height}px)`,
        }}
      >
        <DialogHeader className="shrink-0 border-b border-black/[0.06] bg-white/70 px-5 py-3.5 backdrop-blur-xl backdrop-saturate-150 backdrop-saturate-150 dark:border-white/10 dark:bg-white/[0.05]">
          <div className="flex items-center justify-between gap-4 pr-9">
            <div className="flex min-w-0 items-center gap-3">
              <span className="flex size-8 shrink-0 items-center justify-center rounded-xl bg-chat-accent-soft text-chat-accent">
                <GitBranch className="size-4" />
              </span>
              <div className="min-w-0">
                <DialogTitle className="text-ui-base font-semibold tracking-[-0.01em]">
                  Agent 树
                </DialogTitle>
                <DialogDescription className="mt-0.5 truncate text-ui-sm text-chat-text-soft">
                  {session?.title || session?.sessionId || "未选择会话"}
                  {summaryText ? ` · ${summaryText}` : ""}
                </DialogDescription>
              </div>
            </div>
            <Button
              variant="ghost"
              size="sm"
              className="shrink-0 rounded-full text-chat-text-soft hover:bg-black/[0.05] dark:hover:bg-white/[0.08]"
              onClick={retry}
              disabled={!sessionId}
            >
              <RefreshCw className={cn("size-3.5", treeState.loading && "animate-spin")} />
              刷新
            </Button>
          </div>
        </DialogHeader>

        <div className="relative min-h-0 flex-1">
          {treeState.error && treeState.rows.length === 0 ? (
            <div className="flex h-full flex-col items-center justify-center gap-3 text-ui-sm text-chat-text-soft">
              <span>{treeState.error}</span>
              <Button variant="outline" size="sm" onClick={retry}>
                重新加载
              </Button>
            </div>
          ) : null}

          {treeState.loading && treeState.rows.length === 0 ? (
            <div className="flex h-full items-center justify-center gap-2 text-ui-sm text-chat-text-soft">
              <RefreshCw className="size-3.5 animate-spin" />
              正在加载 Agent 树...
            </div>
          ) : null}

          {layout && (treeState.rows.length > 0 || (!treeState.error && !treeState.loading)) ? (
            <>
              <div className="pointer-events-none absolute inset-x-0 top-0 z-10 flex items-center gap-2 px-4 py-2 text-ui-sm text-chat-text-soft">
                <GitBranch className="size-3" />
                根会话在上，子 Agent 向下展开
              </div>
              <AgentTreeCanvas
                layout={layout}
                selectedId={sessionId}
                onSelectSession={onSelectSession}
                minFitZoom={0.8}
              />
            </>
          ) : null}
        </div>
      </DialogContent>
    </Dialog>
  );
}
