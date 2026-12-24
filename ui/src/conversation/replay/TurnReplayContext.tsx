import { createContext, useContext } from "react";

import type { ConversationProjectionView } from "../data/useConversationProjection";

export type TurnReplayStatus =
  | "idle"
  | "loading"
  | "playing"
  | "paused"
  | "completed"
  | "error";

export type TurnReplayContextValue = {
  active: boolean;
  status: TurnReplayStatus;
  instanceId: string | null;
  rootSessionId: string;
  turnId: string | null;
  /** 回放树内每个会话正在回放的 turnId；用于区分其他实时轮次。 */
  turnIds: Record<string, string>;
  /** 回放树内每个会话关联的 run/requestId；兼容摘要链路用 runId 作为轮次键的场景。 */
  turnRunIds: Record<string, readonly string[]>;
  projections: Record<string, ConversationProjectionView>;
  missingSessionIds: ReadonlySet<string>;
  /** Demo-clock start (dispatch + offset) per session in the replay tree. */
  childStartAtMs?: Record<string, number>;
  /**
   * Seek the shared replay clock back to just before a child session was
   * dispatched and keep playing, so opening a sub-agent card late still
   * streams its trajectory instead of showing the final state. No-op when
   * the clock has not reached the dispatch yet.
   */
  seekToChildStart?: (childSessionId: string) => void;
};

export const TurnReplayContext =
  createContext<TurnReplayContextValue | null>(null);

export function useTurnReplayContext(): TurnReplayContextValue | null {
  return useContext(TurnReplayContext);
}
