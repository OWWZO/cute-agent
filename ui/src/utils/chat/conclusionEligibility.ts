import type { AgentUIEventEnvelope } from "@/types/timeline";
import type { ConversationReplayFrame } from "@/services/agentConversation";

import { isRunFinalReplayFrame } from "@/utils/timeline/timelineStore";

/**
 * 单一结论入口：只有显式标记为 USER_VISIBLE 且允许成为结论的事件能进入终答区。
 *
 * 老数据没有语义字段时，只认 canonical run-final；不再从普通 agent_stream 反推结论。
 */
export function canBecomeConclusion(
  envelope: AgentUIEventEnvelope,
  source: { frame?: ConversationReplayFrame } = {}
): boolean {
  if (envelope.semanticRole) {
    return envelope.conclusionEligible === true
      && envelope.visibility === "USER_VISIBLE"
      && !envelope.producerToolCallId;
  }
  const resultMap = envelope.eventData?.resultMap as unknown as
    | Record<string, unknown>
    | undefined;
  if (
    envelope.messageType === "agent_stream"
    && resultMap?.isFinal === true
    && resultMap.moreRounds === false
  ) {
    return true;
  }
  return isRunFinalReplayFrame(source.frame ?? envelope.frame);
}
