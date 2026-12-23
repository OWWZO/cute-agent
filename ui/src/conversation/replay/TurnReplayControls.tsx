import {
  AlertTriangle,
  CheckCircle2,
  Pause,
  Play,
  RotateCcw,
  SkipForward,
  X,
} from "lucide-react";

import { cn } from "@/lib/utils";
import { Spinner } from "@/components/ui/spinner";
import type { TurnReplayStatus } from "./TurnReplayContext";
import type { ReplayMarker } from "./replayScript";

export const REPLAY_SPEEDS = [0.5, 1, 2, 4] as const;

type TurnReplayControlsProps = {
  status: TurnReplayStatus;
  elapsedMs: number;
  durationMs: number;
  error?: string | null;
  /** 演示倍速与时间轨（P2）；旧调用方不传则只显示基础控件。 */
  speed?: number;
  markers?: readonly ReplayMarker[];
  /** 真实耗时；null = 数据未记录，界面明说不估算。 */
  realDurationMs?: number | null;
  hasNextAnomaly?: boolean;
  onPause: () => void;
  onResume: () => void;
  onRestart: () => void;
  onSkip: () => void;
  onClose: () => void;
  onSeek?: (targetMs: number) => void;
  onSpeedChange?: (speed: number) => void;
  onJumpToNextAnomaly?: () => void;
};

function formatSeconds(ms: number): string {
  return `${Math.max(0, ms / 1000).toFixed(1)}s`;
}

function formatRealDuration(ms: number): string {
  if (ms < 60_000) return formatSeconds(ms);
  const minutes = Math.floor(ms / 60_000);
  const seconds = Math.round((ms % 60_000) / 1000);
  return seconds > 0 ? `${minutes}分${seconds}秒` : `${minutes}分钟`;
}

const MARKER_TONE: Record<ReplayMarker["kind"], string> = {
  anomaly: "bg-danger",
  waiting: "bg-warning",
  subagent: "bg-chat-accent",
  tool: "bg-foreground-subtlest",
};

export function TurnReplayControls({
  status,
  elapsedMs,
  durationMs,
  error,
  speed = 1,
  markers = [],
  realDurationMs = null,
  hasNextAnomaly = false,
  onPause,
  onResume,
  onRestart,
  onSkip,
  onClose,
  onSeek,
  onSpeedChange,
  onJumpToNextAnomaly,
}: TurnReplayControlsProps) {
  const completed = status === "completed";
  const seekable =
    Boolean(onSeek) &&
    durationMs > 0 &&
    (status === "playing" || status === "paused" || completed);
  return (
    <div
      className="flex flex-col gap-2 rounded-xl border border-line bg-surface px-3 py-2 text-ui-sm text-text-muted"
      data-testid="turn-replay-controls"
      data-replay-status={status}
    >
      <div className="flex flex-wrap items-center gap-2">
        {status === "loading" ? (
          <Spinner className="size-4" aria-hidden="true" />
        ) : completed ? (
          <CheckCircle2 className="size-4 text-success-text" aria-hidden="true" />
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
            aria-label="继续回放"
          >
            <Play className="size-3.5" />
            <span>继续</span>
          </button>
        ) : null}
        {status !== "loading" && status !== "error" ? (
          <>
            {onJumpToNextAnomaly ? (
              <button
                type="button"
                className="inline-flex items-center gap-1 rounded-full px-2 py-1 transition-colors hover:bg-hover hover:text-foreground disabled:opacity-40"
                onClick={onJumpToNextAnomaly}
                disabled={!hasNextAnomaly}
                aria-label="跳至下一个异常"
              >
                <AlertTriangle className="size-3.5" />
                <span>跳至异常</span>
              </button>
            ) : null}
            <button
              type="button"
              className="inline-flex items-center gap-1 rounded-full px-2 py-1 transition-colors hover:bg-hover hover:text-foreground"
              onClick={onRestart}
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
          aria-label="退出回放"
        >
          <X className="size-3.5" />
          <span>退出</span>
        </button>
      </div>

      {seekable ? (
        <div className="flex items-center gap-2">
          <div className="relative min-w-0 flex-1">
            <input
              type="range"
              min={0}
              max={durationMs}
              step={50}
              value={Math.min(elapsedMs, durationMs)}
              onChange={(event) => onSeek?.(Number(event.target.value))}
              aria-label="回放进度"
              aria-valuetext={`${formatSeconds(elapsedMs)} / ${formatSeconds(durationMs)}`}
              className="w-full accent-chat-accent"
              data-testid="turn-replay-seek"
            />
            {/* 标记点只做位置提示，点击定位走进度条本身与「跳至异常」。 */}
            <div className="pointer-events-none absolute inset-x-0 top-1/2 h-0" aria-hidden>
              {markers.map((marker) => (
                <span
                  key={`${marker.kind}:${marker.sessionId}:${marker.rowId}`}
                  className={cn(
                    "absolute size-1.5 -translate-x-1/2 -translate-y-1/2 rounded-full",
                    MARKER_TONE[marker.kind]
                  )}
                  style={{
                    left: `${Math.min(100, (marker.atMs / durationMs) * 100)}%`,
                  }}
                />
              ))}
            </div>
          </div>
          {onSpeedChange ? (
            <div role="group" aria-label="回放倍速" className="flex shrink-0 items-center gap-1">
              {REPLAY_SPEEDS.map((option) => (
                <button
                  key={option}
                  type="button"
                  aria-pressed={speed === option}
                  onClick={() => onSpeedChange(option)}
                  className={cn(
                    "rounded-full px-2 py-1 tabular-nums transition-colors",
                    speed === option
                      ? "bg-selected text-foreground"
                      : "hover:bg-hover hover:text-foreground"
                  )}
                >
                  {option}×
                </button>
              ))}
            </div>
          ) : null}
        </div>
      ) : null}

      {status !== "loading" && status !== "error" ? (
        <p className="text-ui-sm text-text-muted">
          演示节奏 {formatSeconds(durationMs)}
          {speed !== 1 ? ` · ${speed}×` : ""}，真实耗时{" "}
          {realDurationMs !== null
            ? formatRealDuration(realDurationMs)
            : "未记录"}
        </p>
      ) : null}
    </div>
  );
}
