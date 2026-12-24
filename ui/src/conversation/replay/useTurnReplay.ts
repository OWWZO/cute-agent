import { useCallback, useEffect, useMemo, useRef, useState } from "react";

import { conversationReplayApi } from "@/services/conversationReplay";
import { createFrameCoalescer } from "@/lib/motion";

import type { SessionProjectionState } from "../data/conversationProjectionStore";
import type { ConversationProjectionView } from "../data/useConversationProjection";
import {
  REPLAY_CHILD_START_OFFSET_MS,
  type ReplayMarker,
  type ReplayTimeline,
  type ReplayTimelineEvent,
  buildReplayTimeline,
  nextAnomalyMarker,
} from "./replayScript";
import {
  applyReplayEventToState,
  buildReplayProjectionView,
  createReplaySessionState,
} from "./replayProjection";
import type {
  TurnReplayContextValue,
  TurnReplayStatus,
} from "./TurnReplayContext";
import {
  type TurnReplayBundle,
  normalizeTurnReplayBundle,
} from "./types";

type ReplayState = {
  status: TurnReplayStatus;
  rootSessionId: string | null;
  bundle: TurnReplayBundle | null;
  turnId: string | null;
  instanceId: string | null;
  projections: Record<string, SessionProjectionState>;
  elapsedMs: number;
  durationMs: number;
  /** 演示倍速（只影响演示时钟，不冒充真实耗时）。 */
  speed: number;
  markers: ReplayMarker[];
  realDurationMs: number | null;
  error: string | null;
  missingSessionIds: string[];
  childStartAtMs: Record<string, number>;
};

const INITIAL_STATE: ReplayState = {
  status: "idle",
  rootSessionId: null,
  bundle: null,
  turnId: null,
  instanceId: null,
  projections: {},
  elapsedMs: 0,
  durationMs: 0,
  speed: 1,
  markers: [],
  realDurationMs: null,
  error: null,
  missingSessionIds: [],
  childStartAtMs: {},
};

const CLOCK_TICK_MS = 32;
const ELAPSED_PUSH_MS = 80;

function applyEventsToProjections(
  projections: Record<string, SessionProjectionState>,
  startIndex: number,
  events: ReplayTimelineEvent[],
  elapsedMs: number
): {
  projections: Record<string, SessionProjectionState>;
  nextIndex: number;
  changed: boolean;
} {
  let nextMap = projections;
  let changed = false;
  let index = startIndex;
  while (index < events.length && events[index].atMs <= elapsedMs) {
    const event = events[index];
    const current = nextMap[event.sessionId];
    if (current) {
      const next = applyReplayEventToState(current, event);
      if (next !== current) {
        if (!changed) {
          nextMap = { ...nextMap };
          changed = true;
        }
        nextMap[event.sessionId] = next;
      }
    }
    index += 1;
  }
  return { projections: nextMap, nextIndex: index, changed };
}

export function useTurnReplay(sessionId: string) {
  const [state, setState] = useState<ReplayState>(INITIAL_STATE);
  const stateRef = useRef<ReplayState>(INITIAL_STATE);
  const sessionIdRef = useRef(sessionId);
  const generationRef = useRef(0);
  const timerRef = useRef<number | null>(null);
  const timelineRef = useRef<ReplayTimeline | null>(null);
  const bundleRef = useRef<TurnReplayBundle | null>(null);
  const projectionsRef = useRef<Record<string, SessionProjectionState>>({});
  const eventIndexRef = useRef(0);
  const accumulatedMsRef = useRef(0);
  const speedRef = useRef(1);
  const startedAtMsRef = useRef(0);
  const lastElapsedPushRef = useRef(0);
  const viewCacheRef = useRef(
    new WeakMap<SessionProjectionState, ConversationProjectionView>()
  );

  const updateState = useCallback(
    (updater: (previous: ReplayState) => ReplayState) => {
      const next = updater(stateRef.current);
      stateRef.current = next;
      setState(next);
    },
    []
  );

  const stopTimer = useCallback(() => {
    if (timerRef.current !== null) {
      window.clearInterval(timerRef.current);
      timerRef.current = null;
    }
  }, []);

  const currentElapsedMs = useCallback(() => {
    const timeline = timelineRef.current;
    if (!timeline) return accumulatedMsRef.current;
    if (stateRef.current.status !== "playing") {
      return accumulatedMsRef.current;
    }
    return Math.min(
      timeline.durationMs,
      accumulatedMsRef.current +
        Math.max(0, Date.now() - startedAtMsRef.current) * speedRef.current
    );
  }, []);

  const runClockTick = useCallback(() => {
    const timeline = timelineRef.current;
    if (!timeline) {
      return;
    }
    const elapsed = currentElapsedMs();
    const result = applyEventsToProjections(
      projectionsRef.current,
      eventIndexRef.current,
      timeline.events,
      elapsed
    );
    projectionsRef.current = result.projections;
    eventIndexRef.current = result.nextIndex;

    const finished = elapsed >= timeline.durationMs;
    const now = Date.now();
    const pushElapsed =
      finished || now - lastElapsedPushRef.current >= ELAPSED_PUSH_MS;
    if (result.changed || pushElapsed || finished) {
      lastElapsedPushRef.current = now;
      updateState((previous) => ({
        ...previous,
        projections: result.projections,
        elapsedMs: elapsed,
        status:
          finished && previous.status === "playing"
            ? "completed"
            : previous.status,
      }));
    }
    if (finished) {
      accumulatedMsRef.current = timeline.durationMs;
      stopTimer();
    }
  }, [currentElapsedMs, stopTimer, updateState]);

  const startTimer = useCallback(() => {
    stopTimer();
    timerRef.current = window.setInterval(runClockTick, CLOCK_TICK_MS);
  }, [runClockTick, stopTimer]);

  const beginPlayback = useCallback(
    (bundle: TurnReplayBundle, instanceId: string) => {
      const timeline = buildReplayTimeline(bundle);
      const initialProjections: Record<string, SessionProjectionState> = {};
      for (const nodeSessionId of timeline.sessionIds) {
        initialProjections[nodeSessionId] = createReplaySessionState(
          nodeSessionId,
          instanceId
        );
      }
      const applied = applyEventsToProjections(
        initialProjections,
        0,
        timeline.events,
        0
      );
      timelineRef.current = timeline;
      bundleRef.current = bundle;
      projectionsRef.current = applied.projections;
      eventIndexRef.current = applied.nextIndex;
      accumulatedMsRef.current = 0;
      startedAtMsRef.current = Date.now();
      lastElapsedPushRef.current = 0;
      updateState(() => ({
        status: "playing",
        rootSessionId: bundle.sessionId,
        bundle,
        turnId: bundle.turnId,
        instanceId,
        projections: applied.projections,
        elapsedMs: 0,
        durationMs: timeline.durationMs,
        speed: speedRef.current,
        markers: timeline.markers,
        realDurationMs: timeline.realDurationMs,
        error: null,
        missingSessionIds: bundle.meta.missingSubSessionIds,
        childStartAtMs: timeline.childStartAtMs,
      }));
      startTimer();
    },
    [startTimer, updateState]
  );

  const restart = useCallback(() => {
    const bundle = bundleRef.current;
    if (!bundle) {
      return;
    }
    generationRef.current += 1;
    const instanceId = `${Date.now().toString(36)}-${generationRef.current}`;
    beginPlayback(bundle, instanceId);
  }, [beginPlayback]);

  const start = useCallback(
    async (turnId: string) => {
      if (!sessionId || !turnId) {
        return;
      }
      const current = stateRef.current;
      if (current.status === "loading" && current.turnId === turnId) {
        return;
      }
      if (
        (current.status === "playing" ||
          current.status === "paused" ||
          current.status === "completed") &&
        current.turnId === turnId &&
        bundleRef.current
      ) {
        restart();
        return;
      }

      const generation = generationRef.current + 1;
      generationRef.current = generation;
      stopTimer();
      timelineRef.current = null;
      bundleRef.current = null;
      projectionsRef.current = {};
      eventIndexRef.current = 0;
      accumulatedMsRef.current = 0;
      updateState(() => ({
        ...INITIAL_STATE,
        rootSessionId: sessionId,
        status: "loading",
        turnId,
      }));

      try {
        const raw = await conversationReplayApi.getTurnReplay(sessionId, turnId);
        if (generation !== generationRef.current) {
          return;
        }
        const bundle = normalizeTurnReplayBundle(raw);
        if (!bundle) {
          throw new Error("回放数据格式无效");
        }
        beginPlayback(
          bundle,
          `${Date.now().toString(36)}-${generation}`
        );
      } catch (error) {
        if (generation !== generationRef.current) {
          return;
        }
        const message =
          error instanceof Error ? error.message : "回放数据读取失败";
        updateState(() => ({
          ...INITIAL_STATE,
          rootSessionId: sessionId,
          status: "error",
          turnId,
          error: message,
        }));
      }
    },
    [beginPlayback, restart, sessionId, stopTimer, updateState]
  );

  const pause = useCallback(() => {
    const timeline = timelineRef.current;
    if (!timeline || stateRef.current.status !== "playing") {
      return;
    }
    const elapsed = currentElapsedMs();
    accumulatedMsRef.current = elapsed;
    stopTimer();
    const result = applyEventsToProjections(
      projectionsRef.current,
      eventIndexRef.current,
      timeline.events,
      elapsed
    );
    projectionsRef.current = result.projections;
    eventIndexRef.current = result.nextIndex;
    updateState((previous) => ({
      ...previous,
      status: "paused",
      elapsedMs: elapsed,
      projections: result.projections,
    }));
  }, [currentElapsedMs, stopTimer, updateState]);

  const resume = useCallback(() => {
    if (stateRef.current.status !== "paused") {
      return;
    }
    startedAtMsRef.current = Date.now();
    updateState((previous) => ({ ...previous, status: "playing" }));
    startTimer();
  }, [startTimer, updateState]);

  const skip = useCallback(() => {
    const timeline = timelineRef.current;
    if (!timeline) {
      return;
    }
    stopTimer();
    const result = applyEventsToProjections(
      projectionsRef.current,
      eventIndexRef.current,
      timeline.events,
      timeline.durationMs
    );
    projectionsRef.current = result.projections;
    eventIndexRef.current = result.nextIndex;
    accumulatedMsRef.current = timeline.durationMs;
    updateState((previous) => ({
      ...previous,
      status: "completed",
      elapsedMs: timeline.durationMs,
      projections: result.projections,
    }));
  }, [stopTimer, updateState]);

  /**
   * 时间轨 seek（P2）：投影从零重放到目标时刻（事件是增量 upsert，
   * 不能只回退下标）；播放中 seek 继续播，暂停/完成态 seek 落到暂停。
   */
  const seekNow = useCallback(
    (targetMs: number, forcePlay = false) => {
      const timeline = timelineRef.current;
      const bundle = bundleRef.current;
      const instanceId = stateRef.current.instanceId;
      if (!timeline || !bundle || !instanceId) return;
      const target = Math.max(0, Math.min(timeline.durationMs, targetMs));
      const initial: Record<string, SessionProjectionState> = {};
      for (const nodeSessionId of timeline.sessionIds) {
        initial[nodeSessionId] = createReplaySessionState(
          nodeSessionId,
          instanceId
        );
      }
      const applied = applyEventsToProjections(
        initial,
        0,
        timeline.events,
        target
      );
      projectionsRef.current = applied.projections;
      eventIndexRef.current = applied.nextIndex;
      accumulatedMsRef.current = target;
      startedAtMsRef.current = Date.now();
      const wasPlaying =
        forcePlay || stateRef.current.status === "playing";
      const finished = target >= timeline.durationMs;
      if (wasPlaying && !finished) {
        startTimer();
      } else {
        stopTimer();
      }
      updateState((previous) => ({
        ...previous,
        projections: applied.projections,
        elapsedMs: target,
        status: finished ? "completed" : wasPlaying ? "playing" : "paused",
      }));
    },
    [startTimer, stopTimer, updateState]
  );

  const setSpeed = useCallback(
    (nextSpeed: number) => {
      if (!(nextSpeed > 0)) return;
      // 先把已播部分按旧倍速折算进 accumulated，再换倍速，
      // 否则切换瞬间进度会跳。
      accumulatedMsRef.current = currentElapsedMs();
      startedAtMsRef.current = Date.now();
      speedRef.current = nextSpeed;
      updateState((previous) => ({
        ...previous,
        speed: nextSpeed,
        elapsedMs: accumulatedMsRef.current,
      }));
    },
    [currentElapsedMs, updateState]
  );

  // 进度条拖动是急速事件：seek 要从零重放投影，逐个 input 事件
  // 全跑会卡；合并到一帧一次（P2 动效性能），跳异常走立即通道。
  const seekCoalescerRef = useRef<ReturnType<
    typeof createFrameCoalescer<number>
  > | null>(null);
  if (!seekCoalescerRef.current) {
    seekCoalescerRef.current = createFrameCoalescer<number>((targetMs) =>
      seekNow(targetMs)
    );
  }
  const seek = useCallback((targetMs: number) => {
    seekCoalescerRef.current?.schedule(targetMs);
  }, []);

  /**
   * Opening a sub-agent card during replay: if the shared clock already
   * passed the dispatch point, the child has (partly) played in the
   * background and the panel would show its final state. Seek back to the
   * dispatch moment and keep playing so main and child stream together.
   * Before the dispatch point there is nothing to rewind.
   */
  const seekToChildStart = useCallback(
    (childSessionId: string) => {
      const timeline = timelineRef.current;
      if (!timeline || !childSessionId) {
        return;
      }
      const status = stateRef.current.status;
      if (status !== "playing" && status !== "paused" && status !== "completed") {
        return;
      }
      const childStart = timeline.childStartAtMs[childSessionId];
      if (childStart === undefined || currentElapsedMs() <= childStart) {
        return;
      }
      seekNow(
        Math.max(0, childStart - REPLAY_CHILD_START_OFFSET_MS),
        true
      );
    },
    [currentElapsedMs, seekNow]
  );

  const jumpToNextAnomaly = useCallback(() => {
    const timeline = timelineRef.current;
    if (!timeline) return;
    const marker = nextAnomalyMarker(timeline.markers, currentElapsedMs());
    if (marker) {
      seekNow(marker.atMs);
    }
  }, [currentElapsedMs, seekNow]);

  const close = useCallback(() => {
    generationRef.current += 1;
    stopTimer();
    timelineRef.current = null;
    bundleRef.current = null;
    projectionsRef.current = {};
    eventIndexRef.current = 0;
    accumulatedMsRef.current = 0;
    updateState(() => INITIAL_STATE);
  }, [stopTimer, updateState]);

  useEffect(() => {
    stateRef.current = state;
  }, [state]);

  useEffect(() => {
    if (sessionIdRef.current === sessionId) {
      return;
    }
    sessionIdRef.current = sessionId;
    generationRef.current += 1;
    stopTimer();
    timelineRef.current = null;
    bundleRef.current = null;
    projectionsRef.current = {};
    eventIndexRef.current = 0;
    accumulatedMsRef.current = 0;
    updateState(() => INITIAL_STATE);
  }, [sessionId, stopTimer, updateState]);

  useEffect(
    () => () => {
      generationRef.current += 1;
      stopTimer();
    },
    [stopTimer]
  );

  // 后台停时钟（P2）：切走时把已播折算进 accumulated 并停 interval，
  // 回来从原地继续——不空转 32ms 定时器，也不跳过一段没看的回放。
  useEffect(() => {
    const onVisibility = () => {
      if (stateRef.current.status !== "playing") return;
      if (document.hidden) {
        accumulatedMsRef.current = currentElapsedMs();
        stopTimer();
      } else {
        startedAtMsRef.current = Date.now();
        startTimer();
      }
    };
    document.addEventListener("visibilitychange", onVisibility);
    return () =>
      document.removeEventListener("visibilitychange", onVisibility);
  }, [currentElapsedMs, startTimer, stopTimer]);

  const projectionViews = useMemo(() => {
    const views: Record<string, ConversationProjectionView> = {};
    const cache = viewCacheRef.current;
    for (const [nodeSessionId, projectionState] of Object.entries(
      state.projections
    )) {
      let view = cache.get(projectionState);
      if (!view) {
        view = buildReplayProjectionView(nodeSessionId, projectionState);
        cache.set(projectionState, view);
      }
      views[nodeSessionId] = view;
    }
    return views;
  }, [state.projections]);

  const missingSessionIds = useMemo(
    () => new Set(state.missingSessionIds),
    [state.missingSessionIds]
  );
  const replayTurnIds = useMemo(() => {
    const map: Record<string, string> = {};
    const bundle = state.bundle;
    if (!bundle) {
      return map;
    }
    map[bundle.sessionId] = bundle.turnId;
    const walk = (nodes: typeof bundle.subSessions) => {
      for (const node of nodes) {
        const turnId =
          node.snapshot.rows.find((row) => Boolean(row.turnId))?.turnId ||
          node.childRequestId ||
          "";
        if (turnId) {
          map[node.childSessionId] = turnId;
        }
        walk(node.subSessions);
      }
    };
    walk(bundle.subSessions);
    return map;
  }, [state.bundle]);
  const replayTurnRunIds = useMemo(() => {
    const map: Record<string, string[]> = {};
    const bundle = state.bundle;
    if (!bundle) {
      return map;
    }
    const collect = (snapshot: typeof bundle.root) => {
      const ids = new Set<string>();
      if (snapshot.latestRequestId) {
        ids.add(snapshot.latestRequestId);
      }
      for (const row of snapshot.rows) {
        if (row.runId) {
          ids.add(row.runId);
        }
        if (row.kind === "turnHeader" && Array.isArray(row.payload.runIds)) {
          for (const runId of row.payload.runIds) {
            if (typeof runId === "string" && runId.trim()) {
              ids.add(runId.trim());
            }
          }
        }
      }
      return [...ids];
    };
    map[bundle.sessionId] = bundle.requestId
      ? [...new Set([bundle.requestId, ...collect(bundle.root)])]
      : collect(bundle.root);
    const walk = (nodes: typeof bundle.subSessions) => {
      for (const node of nodes) {
        const ids = collect(node.snapshot);
        if (node.childRequestId && !ids.includes(node.childRequestId)) {
          ids.push(node.childRequestId);
        }
        map[node.childSessionId] = ids;
        walk(node.subSessions);
      }
    };
    walk(bundle.subSessions);
    return map;
  }, [state.bundle]);
  const sessionMatches = state.rootSessionId === sessionId;
  const effectiveStatus: TurnReplayStatus = sessionMatches
    ? state.status
    : "idle";
  const effectiveTurnId = sessionMatches ? state.turnId : null;
  const effectiveInstanceId = sessionMatches ? state.instanceId : null;

  const contextValue = useMemo<TurnReplayContextValue>(
    () => ({
      active:
        (state.status === "playing" ||
          state.status === "paused" ||
          state.status === "completed") &&
        sessionMatches,
      status: effectiveStatus,
      instanceId: effectiveInstanceId,
      rootSessionId: sessionId,
      turnId: effectiveTurnId,
      turnIds: replayTurnIds,
      turnRunIds: replayTurnRunIds,
      projections: projectionViews,
      missingSessionIds,
      childStartAtMs: state.childStartAtMs,
      seekToChildStart,
    }),
    [
      sessionMatches,
      effectiveInstanceId,
      effectiveStatus,
      effectiveTurnId,
      missingSessionIds,
      projectionViews,
      replayTurnIds,
      replayTurnRunIds,
      seekToChildStart,
      sessionId,
      state.childStartAtMs,
      state.status,
    ]
  );

  return {
    status: effectiveStatus,
    turnId: effectiveTurnId,
    instanceId: effectiveInstanceId,
    error: state.error,
    elapsedMs: state.elapsedMs,
    durationMs: state.durationMs,
    speed: state.speed,
    markers: state.markers,
    realDurationMs: state.realDurationMs,
    hasNextAnomaly: Boolean(
      nextAnomalyMarker(state.markers, state.elapsedMs)
    ),
    active: contextValue.active,
    rootProjection: sessionId ? projectionViews[sessionId] : undefined,
    contextValue,
    start,
    pause,
    resume,
    restart,
    skip,
    seek,
    seekToChildStart,
    setSpeed,
    jumpToNextAnomaly,
    close,
  };
}
