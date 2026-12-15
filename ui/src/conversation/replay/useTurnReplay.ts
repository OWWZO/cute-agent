import { useCallback, useEffect, useMemo, useRef, useState } from "react";

import { conversationReplayApi } from "@/services/conversationReplay";

import type { SessionProjectionState } from "../data/conversationProjectionStore";
import type { ConversationProjectionView } from "../data/useConversationProjection";
import {
  type ReplayTimeline,
  type ReplayTimelineEvent,
  buildReplayTimeline,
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
  error: string | null;
  missingSessionIds: string[];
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
  error: null,
  missingSessionIds: [],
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

  const runClockTick = useCallback(() => {
    const timeline = timelineRef.current;
    if (!timeline) {
      return;
    }
    const elapsed = Math.min(
      timeline.durationMs,
      accumulatedMsRef.current + Math.max(0, Date.now() - startedAtMsRef.current)
    );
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
  }, [stopTimer, updateState]);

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
        error: null,
        missingSessionIds: bundle.meta.missingSubSessionIds,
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
    const elapsed = Math.min(
      timeline.durationMs,
      accumulatedMsRef.current + Math.max(0, Date.now() - startedAtMsRef.current)
    );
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
  }, [stopTimer, updateState]);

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
      sessionId,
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
    active: contextValue.active,
    rootProjection: sessionId ? projectionViews[sessionId] : undefined,
    contextValue,
    start,
    pause,
    resume,
    restart,
    skip,
    close,
  };
}
