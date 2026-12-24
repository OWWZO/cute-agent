import { FC, memo, useEffect, useId, useRef, useState } from "react";
import { Spinner } from "@/components/ui/spinner";
import { Expandable } from "@/components/ui/expandable";
import { ChevronDownIcon, PencilIcon, PlayIcon, RotateCcwIcon, Rows3Icon, XIcon } from "lucide-react";
import { toast } from "sonner";
import { toastErrorWithRetry } from "@/lib/toastActions";
import { AnimatePresence, motion } from "motion/react";
import { DURATION, EASE_OUT, prefersReducedMotion } from "@/lib/motion";

import type { ConversationSessionState } from "@/conversation/protocol/rows";
import { sessionInboxApi } from "@/services/sessionInbox";

type SessionQueueBarProps = {
  sessionId: string;
  queue: ConversationSessionState["queue"] | null | undefined;
  onEdit?: (text: string) => void;
};

export function formatQueueWaited(createdAt: string, nowMs: number): string {
  const startMs = Date.parse(createdAt);
  if (!Number.isFinite(startMs) || nowMs <= startMs) {
    return "";
  }
  const minutes = Math.floor((nowMs - startMs) / 60_000);
  if (minutes < 1) return "已等不到 1 分钟";
  if (minutes < 60) return `已等 ${minutes} 分钟`;
  return `已等 ${Math.floor(minutes / 60)} 小时 ${minutes % 60} 分钟`;
}

const PAUSE_REASON_LABEL: Record<string, string> = {
  stopped: "任务已停止，等待你继续",
  user_stopped: "任务已停止，等待你继续",
  held: "已暂停，等待你继续",
  paused: "自动投递已暂停",
};

export function resolveQueuePauseReason(queue: {
  pauseReason: string | null;
  autoDrain: boolean;
  heldCount: number;
}): string {
  if (queue.pauseReason) {
    return PAUSE_REASON_LABEL[queue.pauseReason] || queue.pauseReason;
  }
  if (queue.heldCount > 0) {
    return "已暂停，等待你继续";
  }
  if (!queue.autoDrain) {
    return "自动投递已暂停";
  }
  return "";
}

const STATE_LABEL: Record<string, string> = {
  PENDING: "排队中",
  CLAIMED: "正在接入 Agent",
  HELD: "已暂停",
  FAILED: "投递失败",
};

const SessionQueueBar: FC<SessionQueueBarProps> = memo(({ sessionId, queue, onEdit }) => {
  const [open, setOpen] = useState(false);
  const [busyItemId, setBusyItemId] = useState<string | null>(null);
  const [resuming, setResuming] = useState(false);
  const [pendingCancelIds, setPendingCancelIds] = useState<ReadonlySet<string>>(
    () => new Set()
  );
  const cancelTimersRef = useRef<Map<string, number>>(new Map());
  const [nowMs, setNowMs] = useState(() => Date.now());
  const listId = useId();
  const reduce = prefersReducedMotion();
  const items = queue?.items ?? [];
  // 退场时冻结最后一帧内容，避免队列清空后条先变空白再消失。
  const lastItemsRef = useRef(items);
  if (items.length) {
    lastItemsRef.current = items;
  }
  const displayItems = items.length ? items : lastItemsRef.current;

  const pending = displayItems.filter((item) => item.state === "PENDING").length;
  const claimed = displayItems.filter((item) => item.state === "CLAIMED").length;
  const held = displayItems.filter((item) => item.state === "HELD").length;
  const failed = displayItems.filter((item) => item.state === "FAILED").length;
  const summary = [
    pending > 0 ? `${pending} 条排队` : "",
    claimed > 0 ? `${claimed} 条接入中` : "",
    held > 0 ? `${held} 条已暂停` : "",
    failed > 0 ? `${failed} 条失败` : "",
  ]
    .filter(Boolean)
    .join(" · ");
  const pauseReason = resolveQueuePauseReason({
    pauseReason: queue?.pauseReason ?? null,
    autoDrain: queue?.autoDrain ?? true,
    heldCount: held,
  });
  const headResumeItemId =
    displayItems.find((item) => item.canResume)?.itemId ?? null;
  useEffect(() => {
    if (!items.length) {
      return;
    }
    setNowMs(Date.now());
    const timer = window.setInterval(() => setNowMs(Date.now()), 30_000);
    return () => window.clearInterval(timer);
  }, [items.length]);
  const previewText = displayItems
    .map((item) => item.preview?.trim())
    .filter(Boolean)
    .join("；");

  const executeCancel = async (itemId: string) => {
    setBusyItemId(itemId);
    try {
      const data = await sessionInboxApi.cancel(sessionId, itemId);
      if (data?.accepted === true) {
        toast.success("已取消排队消息");
      } else {
        toast.warning(String(data?.message || "无法取消该消息"));
      }
    } catch (error) {
      toastErrorWithRetry(error instanceof Error ? error.message : "取消失败", () => void executeCancel(itemId));
    } finally {
      setBusyItemId(null);
      setPendingCancelIds((previous) => {
        const next = new Set(previous);
        next.delete(itemId);
        return next;
      });
    }
  };

  /**
   * 取消先延迟 5 秒再真正发请求，窗口内可撤销（服务端没有 un-cancel 接口，
   * 不能先取消再假装能恢复）。
   */
  const cancel = (itemId: string) => {
    if (busyItemId || pendingCancelIds.has(itemId)) {
      return;
    }
    setPendingCancelIds((previous) => new Set(previous).add(itemId));
    const timer = window.setTimeout(() => {
      cancelTimersRef.current.delete(itemId);
      void executeCancel(itemId);
    }, 5_000);
    cancelTimersRef.current.set(itemId, timer);
    toast("将在 5 秒后取消这条排队消息", {
      duration: 5_000,
      action: {
        label: "撤销",
        onClick: () => undoCancel(itemId),
      },
    });
  };

  const undoCancel = (itemId: string) => {
    const timer = cancelTimersRef.current.get(itemId);
    if (timer !== undefined) {
      window.clearTimeout(timer);
      cancelTimersRef.current.delete(itemId);
    }
    setPendingCancelIds((previous) => {
      const next = new Set(previous);
      next.delete(itemId);
      return next;
    });
  };

  const resume = async () => {
    if (resuming) {
      return;
    }
    setResuming(true);
    try {
      const data = await sessionInboxApi.resume(sessionId);
      if (data?.accepted === true) {
        toast.success(String(data?.message || "已继续排队消息"));
      } else {
        toast.warning(String(data?.message || "继续失败"));
      }
    } catch (error) {
      toastErrorWithRetry(error instanceof Error ? error.message : "继续失败", () => void resume());
    } finally {
      setResuming(false);
    }
  };

  const edit = async (itemId: string) => {
    if (busyItemId) {
      return;
    }
    setBusyItemId(itemId);
    try {
      const data = await sessionInboxApi.edit(sessionId, itemId);
      if (data?.accepted === true && typeof data.text === "string") {
        onEdit?.(data.text);
        toast.success("已载入输入框");
      } else {
        toast.warning(String(data?.message || "无法编辑该消息"));
      }
    } catch (error) {
      toastErrorWithRetry(error instanceof Error ? error.message : "编辑失败", () => void edit(itemId));
    } finally {
      setBusyItemId(null);
    }
  };

  const retry = async (itemId: string) => {
    if (busyItemId) {
      return;
    }
    setBusyItemId(itemId);
    try {
      const data = await sessionInboxApi.retry(sessionId, itemId);
      if (data?.accepted === true) {
        toast.success(String(data?.message || "已重新排队"));
      } else {
        toast.warning(String(data?.message || "重试失败"));
      }
    } catch (error) {
      toastErrorWithRetry(error instanceof Error ? error.message : "重试失败", () => void retry(itemId));
    } finally {
      setBusyItemId(null);
    }
  };

  return (
    <AnimatePresence initial={false}>
      {items.length ? (
        <motion.div
          key="session-queue-bar"
          className="cute-composer-bar-enter mb-2 overflow-hidden rounded-xl bg-chat-surface/95 shadow-sm"
          exit={{ opacity: 0, y: reduce ? 0 : -4 }}
          transition={{ duration: reduce ? 0 : DURATION.layerExit, ease: EASE_OUT }}
        >
      <button
        type="button"
        onClick={() => setOpen((value) => !value)}
        aria-expanded={open}
        aria-controls={listId}
        className="flex w-full items-center gap-2.5 px-3 py-2.5 text-left transition-colors hover:bg-chat-surface-soft/60"
      >
        <div className="flex size-8 shrink-0 items-center justify-center rounded-xl bg-chat-surface-muted text-chat-text-muted">
          <Rows3Icon className="size-4" />
        </div>
        <div className="min-w-0 flex-1">
          <div className="flex items-center gap-2">
            <span className="truncate text-ui-caption font-semibold text-chat-text">
              待处理消息
            </span>
            <span className="shrink-0 rounded-full bg-chat-surface-muted px-2 py-0.5 text-ui-xs font-normal text-chat-text-soft">
              {summary}
            </span>
          </div>
          <div
            className="mt-0.5 line-clamp-2 text-ui-sm text-chat-text-soft"
            title={previewText || undefined}
            data-testid="session-queue-summary-preview"
          >
            {previewText || "消息将在当前步骤结束后接入"}
          </div>
          {pauseReason ? (
            <div className="mt-1 text-ui-sm text-chat-text-soft">
              {pauseReason}
            </div>
          ) : null}
        </div>
        <ChevronDownIcon
          className={`size-4 shrink-0 text-chat-text-soft transition-transform duration-[var(--duration-feedback)] ${
            open ? "rotate-180" : ""
          }`}
        />
      </button>
      <Expandable open={open}>
        <div id={listId} className="border-t border-chat-border/60">
          <AnimatePresence initial={false} mode="popLayout">
          {displayItems.map((item, index) => (
            <motion.div
              key={item.itemId}
              layout
              initial={{ opacity: 0 }}
              animate={{ opacity: 1 }}
              exit={{ opacity: 0 }}
              transition={{ duration: DURATION.quick, ease: EASE_OUT }}
              className="flex items-start gap-2 px-3 py-2 text-ui-sm"
            >
              <span className="mt-0.5 shrink-0 rounded-full bg-chat-surface-muted px-1.5 py-0.5 font-normal text-chat-text-soft">
                {STATE_LABEL[item.state] || item.state}
              </span>
              <span className="min-w-0 flex-1 break-words text-chat-text">
                {item.preview || "（空消息）"}
                <span className="mt-1 block text-chat-text-soft">
                  {[
                    `第 ${index + 1} 位`,
                    formatQueueWaited(item.createdAt, nowMs),
                    item.attemptCount > 0
                      ? `第 ${item.attemptCount} 次尝试`
                      : "",
                    pendingCancelIds.has(item.itemId) ? "取消中，可撤销" : "",
                  ]
                    .filter(Boolean)
                    .join(" · ")}
                </span>
                {item.state === "FAILED" && (item.lastErrorMsg || item.lastErrorCode) ? (
                  <span className="mt-1 block text-chat-text-soft">
                    {[item.lastErrorMsg, item.lastErrorCode]
                      .filter(Boolean)
                      .join(" · ")}
                  </span>
                ) : null}
              </span>
              {item.canRetry ? (
                <button
                  type="button"
                  onClick={() => void retry(item.itemId)}
                  disabled={Boolean(busyItemId)}
                  className="flex shrink-0 items-center gap-1 rounded-full px-2 py-1 text-chat-text-soft transition-colors hover:bg-chat-surface-soft disabled:opacity-50"
                >
                  {busyItemId === item.itemId ? (
                    <Spinner className="size-3" />
                  ) : (
                    <RotateCcwIcon className="size-3" />
                  )}
                  重试
                </button>
              ) : null}
              {item.canResume && item.itemId === headResumeItemId ? (
                <button
                  type="button"
                  onClick={() => void resume()}
                  disabled={resuming || Boolean(busyItemId)}
                  className="flex shrink-0 items-center gap-1 rounded-full px-2 py-1 text-chat-text-soft transition-colors hover:bg-chat-surface-soft disabled:opacity-50"
                >
                  {resuming ? (
                    <Spinner className="size-3" />
                  ) : (
                    <PlayIcon className="size-3" />
                  )}
                  继续
                </button>
              ) : null}
              {item.canCancel ? (
                <button
                  type="button"
                  onClick={() => void edit(item.itemId)}
                  disabled={Boolean(busyItemId)}
                  className="flex shrink-0 items-center gap-1 rounded-full px-2 py-1 text-chat-text-soft transition-colors hover:bg-chat-surface-soft disabled:opacity-50"
                >
                  {busyItemId === item.itemId ? (
                    <Spinner className="size-3" />
                  ) : (
                    <PencilIcon className="size-3" />
                  )}
                  编辑
                </button>
              ) : null}
              {item.canCancel ? (
                <button
                  type="button"
                  onClick={() =>
                    pendingCancelIds.has(item.itemId)
                      ? undoCancel(item.itemId)
                      : cancel(item.itemId)
                  }
                  disabled={Boolean(busyItemId)}
                  className="flex shrink-0 items-center gap-1 rounded-full px-2 py-1 text-chat-text-soft transition-colors hover:bg-chat-surface-soft disabled:opacity-50"
                >
                  {busyItemId === item.itemId ? (
                    <Spinner className="size-3" />
                  ) : (
                    <XIcon className="size-3" />
                  )}
                  {pendingCancelIds.has(item.itemId) ? "撤销取消" : "取消"}
                </button>
              ) : null}
            </motion.div>
          ))}
          </AnimatePresence>
        </div>
      </Expandable>
        </motion.div>
      ) : null}
    </AnimatePresence>
  );
});

SessionQueueBar.displayName = "SessionQueueBar";

export default SessionQueueBar;
