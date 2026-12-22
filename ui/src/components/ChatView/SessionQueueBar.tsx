import { FC, memo, useId, useRef, useState } from "react";
import { Spinner } from "@/components/ui/spinner";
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
  const previewText = displayItems
    .map((item) => item.preview?.trim())
    .filter(Boolean)
    .join("；");

  const cancel = async (itemId: string) => {
    if (busyItemId) {
      return;
    }
    setBusyItemId(itemId);
    try {
      const data = await sessionInboxApi.cancel(sessionId, itemId);
      if (data?.accepted === true) {
        toast.success("已取消排队消息");
      } else {
        toast.warning(String(data?.message || "无法取消该消息"));
      }
    } catch (error) {
      toastErrorWithRetry(error instanceof Error ? error.message : "取消失败", () => void cancel(itemId));
    } finally {
      setBusyItemId(null);
    }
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
        </div>
        <ChevronDownIcon
          className={`size-4 shrink-0 text-chat-text-soft transition-transform duration-[var(--duration-feedback)] ${
            open ? "rotate-180" : ""
          }`}
        />
      </button>
      {open ? (
        <div className="cute-expand-enter">
        <div id={listId} className="border-t border-chat-border/60">
          <AnimatePresence initial={false} mode="popLayout">
          {displayItems.map((item) => (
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
                {item.state === "FAILED" && item.lastErrorMsg ? (
                  <span className="mt-0.5 block text-chat-text-soft">
                    {item.lastErrorMsg}
                  </span>
                ) : null}
              </span>
              {item.canRetry ? (
                <button
                  type="button"
                  onClick={() => void retry(item.itemId)}
                  disabled={busyItemId === item.itemId}
                  className="flex shrink-0 items-center gap-1 rounded-full px-2 py-0.5 text-chat-text-soft transition-colors hover:bg-chat-surface-soft disabled:opacity-50"
                >
                  {busyItemId === item.itemId ? (
                    <Spinner className="size-3" />
                  ) : (
                    <RotateCcwIcon className="size-3" />
                  )}
                  重试
                </button>
              ) : null}
              {item.canResume ? (
                <button
                  type="button"
                  onClick={() => void resume()}
                  disabled={resuming}
                  className="flex shrink-0 items-center gap-1 rounded-full px-2 py-0.5 text-chat-text-soft transition-colors hover:bg-chat-surface-soft disabled:opacity-50"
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
                  disabled={busyItemId === item.itemId}
                  className="flex shrink-0 items-center gap-1 rounded-full px-2 py-0.5 text-chat-text-soft transition-colors hover:bg-chat-surface-soft disabled:opacity-50"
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
                  onClick={() => void cancel(item.itemId)}
                  disabled={busyItemId === item.itemId}
                  className="flex shrink-0 items-center gap-1 rounded-full px-2 py-0.5 text-chat-text-soft transition-colors hover:bg-chat-surface-soft disabled:opacity-50"
                >
                  {busyItemId === item.itemId ? (
                    <Spinner className="size-3" />
                  ) : (
                    <XIcon className="size-3" />
                  )}
                  取消
                </button>
              ) : null}
            </motion.div>
          ))}
          </AnimatePresence>
        </div>
        </div>
      ) : null}
        </motion.div>
      ) : null}
    </AnimatePresence>
  );
});

SessionQueueBar.displayName = "SessionQueueBar";

export default SessionQueueBar;
