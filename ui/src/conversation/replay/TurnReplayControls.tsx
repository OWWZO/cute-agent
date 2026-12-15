import {
  CheckCircle2,
  LoaderCircle,
  Pause,
  Play,
  RotateCcw,
  SkipForward,
  X,
} from "lucide-react";

import { cn } from "@/lib/utils";
import type { TurnReplayStatus } from "./TurnReplayContext";

type TurnReplayControlsProps = {
  status: TurnReplayStatus;
  elapsedMs: number;
  durationMs: number;
  error?: string | null;
  onPause: () => void;
  onResume: () => void;
  onRestart: () => void;
  onSkip: () => void;
  onClose: () => void;
};

function formatSeconds(ms: number): string {
  return `${Math.max(0, ms / 1000).toFixed(1)}s`;
}

export function TurnReplayControls({
  status,
  elapsedMs,
  durationMs,
  error,
  onPause,
  onResume,
  onRestart,
  onSkip,
  onClose,
}: TurnReplayControlsProps) {
  const completed = status === "completed";
  return (
    <div
      className="flex flex-wrap items-center gap-2 rounded-xl border border-[var(--color-line)] bg-[var(--color-surface)] px-3 py-2 text-ui-sm text-[var(--color-text-muted)]"
      data-testid="turn-replay-controls"
      data-replay-status={status}
    >
      {status === "loading" ? (
        <LoaderCircle className="size-4 animate-spin" aria-hidden="true" />
      ) : completed ? (
        <CheckCircle2 className="size-4 text-[var(--color-success)]" aria-hidden="true" />
      ) : null}
      <span className="min-w-0 flex-1 truncate">
        {status === "loading"
          ? "正在准备回放…"
          : status === "completed"
            ? "回放完成"
            : status === "paused"
              ? `已暂停 ${formatSeconds(elapsedMs)} / ${formatSeconds(durationMs)}`
              : status === "error"
                ? `回放失败：${error || "请稍后重试"}`
                : `正在回放 ${formatSeconds(elapsedMs)} / ${formatSeconds(durationMs)}`}
      </span>
      {status === "playing" ? (
        <button
          type="button"
          className="inline-flex items-center gap-1 rounded-full px-2 py-1 transition-colors hover:bg-hover hover:text-foreground"
          onClick={onPause}
          title="暂停回放"
          aria-label="暂停回放"
        >
          <Pause className="size-3.5" />
          <span>暂停</span>
        </button>
      ) : null}
      {status === "paused" ? (
        <button
          type="button"
          className="inline-flex items-center gap-1 rounded-full px-2 py-1 transition-colors hover:bg-hover hover:text-foreground"
          onClick={onResume}
          title="继续回放"
          aria-label="继续回放"
        >
          <Play className="size-3.5" />
          <span>继续</span>
        </button>
      ) : null}
      {status !== "loading" && status !== "error" ? (
        <>
          <button
            type="button"
            className="inline-flex items-center gap-1 rounded-full px-2 py-1 transition-colors hover:bg-hover hover:text-foreground"
            onClick={onRestart}
            title="重新回放"
            aria-label="重新回放"
          >
            <RotateCcw className="size-3.5" />
            <span>重播</span>
          </button>
          {!completed ? (
            <button
              type="button"
              className="inline-flex items-center gap-1 rounded-full px-2 py-1 transition-colors hover:bg-hover hover:text-foreground"
              onClick={onSkip}
              title="跳到结束"
              aria-label="跳到结束"
            >
              <SkipForward className="size-3.5" />
              <span>跳过</span>
            </button>
          ) : null}
        </>
      ) : null}
      <button
        type="button"
        className={cn(
          "inline-flex items-center gap-1 rounded-full px-2 py-1 transition-colors hover:bg-hover hover:text-foreground"
        )}
        onClick={onClose}
        title="退出回放"
        aria-label="退出回放"
      >
        <X className="size-3.5" />
        <span>退出</span>
      </button>
    </div>
  );
}
