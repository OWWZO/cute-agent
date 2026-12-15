import { FC, memo, useId, useState } from "react";
import {
  ChevronDownIcon,
  Loader2Icon,
  PencilIcon,
  PlayIcon,
  RotateCcwIcon,
  Rows3Icon,
  XIcon,
} from "lucide-react";
import { toast } from "sonner";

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
  const items = queue?.items ?? [];

  if (!items.length) {
    return null;
  }

  const pending = items.filter((item) => item.state === "PENDING").length;
  const claimed = items.filter((item) => item.state === "CLAIMED").length;
  const held = items.filter((item) => item.state === "HELD").length;
  const failed = items.filter((item) => item.state === "FAILED").length;
  const summary = [
    pending > 0 ? `${pending} 条排队` : "",
    claimed > 0 ? `${claimed} 条接入中` : "",
    held > 0 ? `${held} 条已暂停` : "",
    failed > 0 ? `${failed} 条失败` : "",
  ]
    .filter(Boolean)
    .join(" · ");
  const previewText = items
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
      toast.error(error instanceof Error ? error.message : "取消失败");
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
      toast.error(error instanceof Error ? error.message : "继续失败");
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
      toast.error(error instanceof Error ? error.message : "编辑失败");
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
      toast.error(error instanceof Error ? error.message : "重试失败");
    } finally {
      setBusyItemId(null);
    }
  };

  return (
    <div className="mb-2 overflow-hidden rounded-2xl bg-[var(--chat-surface)]/95 shadow-[var(--shadow-sm)]">
      <button
        type="button"
        onClick={() => setOpen((value) => !value)}
        aria-expanded={open}
        aria-controls={listId}
        className="flex w-full items-center gap-2.5 px-3 py-2.5 text-left transition-colors hover:bg-[var(--chat-surface-soft)]/60"
      >
        <div className="flex size-8 shrink-0 items-center justify-center rounded-xl bg-[var(--chat-surface-muted)] text-[var(--chat-text-muted)]">
          <Rows3Icon className="size-4" />
        </div>
        <div className="min-w-0 flex-1">
          <div className="flex items-center gap-2">
            <span className="truncate text-ui-caption font-semibold text-[var(--chat-text)]">
              待处理消息
            </span>
            <span className="shrink-0 rounded-full bg-[var(--chat-surface-muted)] px-2 py-0.5 text-ui-xs font-medium text-[var(--chat-text-soft)]">
              {summary}
            </span>
          </div>
          <div
            className="mt-0.5 line-clamp-2 text-ui-xs text-[var(--chat-text-soft)]"
            title={previewText || undefined}
            data-testid="session-queue-summary-preview"
          >
            {previewText || "消息将在当前步骤结束后接入"}
          </div>
        </div>
        <ChevronDownIcon
          className={`size-4 shrink-0 text-[var(--chat-text-soft)] transition-transform ${
            open ? "rotate-180" : ""
          }`}
        />
      </button>
      {open ? (
        <div id={listId} className="border-t border-[var(--chat-border)]/60">
          {items.map((item) => (
            <div
              key={item.itemId}
              className="flex items-start gap-2 px-3 py-2 text-ui-xs"
            >
              <span className="mt-0.5 shrink-0 rounded-full bg-[var(--chat-surface-muted)] px-1.5 py-0.5 font-medium text-[var(--chat-text-soft)]">
                {STATE_LABEL[item.state] || item.state}
              </span>
              <span className="min-w-0 flex-1 break-words text-[var(--chat-text)]">
                {item.preview || "（空消息）"}
                {item.state === "FAILED" && item.lastErrorMsg ? (
                  <span className="mt-0.5 block text-[var(--chat-text-soft)]">
                    {item.lastErrorMsg}
                  </span>
                ) : null}
              </span>
              {item.canRetry ? (
                <button
                  type="button"
                  onClick={() => void retry(item.itemId)}
                  disabled={busyItemId === item.itemId}
                  className="flex shrink-0 items-center gap-1 rounded-full px-2 py-0.5 text-[var(--chat-text-soft)] transition-colors hover:bg-[var(--chat-surface-soft)] disabled:opacity-50"
                >
                  {busyItemId === item.itemId ? (
                    <Loader2Icon className="size-3 animate-spin" />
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
                  className="flex shrink-0 items-center gap-1 rounded-full px-2 py-0.5 text-[var(--chat-text-soft)] transition-colors hover:bg-[var(--chat-surface-soft)] disabled:opacity-50"
                >
                  {resuming ? (
                    <Loader2Icon className="size-3 animate-spin" />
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
                  className="flex shrink-0 items-center gap-1 rounded-full px-2 py-0.5 text-[var(--chat-text-soft)] transition-colors hover:bg-[var(--chat-surface-soft)] disabled:opacity-50"
                >
                  {busyItemId === item.itemId ? (
                    <Loader2Icon className="size-3 animate-spin" />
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
                  className="flex shrink-0 items-center gap-1 rounded-full px-2 py-0.5 text-[var(--chat-text-soft)] transition-colors hover:bg-[var(--chat-surface-soft)] disabled:opacity-50"
                >
                  {busyItemId === item.itemId ? (
                    <Loader2Icon className="size-3 animate-spin" />
                  ) : (
                    <XIcon className="size-3" />
                  )}
                  取消
                </button>
              ) : null}
            </div>
          ))}
        </div>
      ) : null}
    </div>
  );
});

SessionQueueBar.displayName = "SessionQueueBar";

export default SessionQueueBar;
