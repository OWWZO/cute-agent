import { useEffect, useMemo, useState } from "react";
import {
  subscribeSessionRunSubmitted,
  subscribeSessionRunWake,
} from "@/events/sessionEvents";
import { groupChatsIntoTurns, mergeTurnChats } from "@/lib/turnGroups";
import { buildSessionTimelineRounds } from "@/utils/chat/sessionTimelineChat";
import { useSessionTimeline } from "./useSessionTimeline";

type PendingRun = {
  requestId: string;
  query: string;
  backgroundWake?: boolean;
};

/**
 * 所有会话入口共用的轨迹视图：
 * sessionId → history/live → rounds → turns。
 */
export function useSessionTimelineView(
  sessionId: string,
  enabled = true,
  requestIdOverride = "",
  options: {
    fallbackQuery?: string;
    includeFallbackRun?: boolean;
  } = {}
) {
  const timeline = useSessionTimeline(sessionId, enabled, requestIdOverride);
  const [pendingRun, setPendingRun] = useState<PendingRun | null>(null);

  useEffect(() => {
    setPendingRun(null);
  }, [sessionId]);

  const reloadTimeline = timeline.reload;
  const observeRun = timeline.observeRun;

  useEffect(() => subscribeSessionRunSubmitted((detail) => {
    if (!enabled || detail.sessionId !== sessionId) {
      return;
    }
    setPendingRun({ requestId: detail.requestId, query: "" });
    reloadTimeline(detail.requestId);
    observeRun(detail.requestId);
  }), [enabled, observeRun, reloadTimeline, sessionId]);

  useEffect(() => subscribeSessionRunWake((detail) => {
    if (!enabled || detail.sessionId !== sessionId) {
      return;
    }
    setPendingRun({
      requestId: detail.requestId,
      query: detail.query || "",
      backgroundWake: true,
    });
    reloadTimeline(detail.requestId);
    observeRun(detail.requestId);
  }), [enabled, observeRun, reloadTimeline, sessionId]);

  const rounds = useMemo(() => buildSessionTimelineRounds({
    sessionId,
    history: timeline.history,
    sources: timeline.runs,
    pendingRun,
    fallbackQuery: options.fallbackQuery,
    includeFallbackRun: options.includeFallbackRun ?? false,
  }), [
    options.fallbackQuery,
    options.includeFallbackRun,
    pendingRun,
    sessionId,
    timeline.history,
    timeline.runs,
  ]);

  const turns = useMemo(
    () => groupChatsIntoTurns(rounds).map((turn) => ({
      key: turn.key,
      chat: mergeTurnChats(turn),
    })),
    [rounds]
  );

  return {
    ...timeline,
    pendingRun,
    setPendingRun,
    rounds,
    turns,
  };
}

export default useSessionTimelineView;
