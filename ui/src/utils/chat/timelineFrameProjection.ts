import type { ConversationReplayFrame } from "@/services/agentConversation";
import { isRunFinalReplayFrame } from "@/utils/timeline/timelineStore";
import {
  buildTaskFromEventData,
  settleRootResultConclusion,
} from "@/utils/chat";
import { applyAgentEventToChat } from "./agentEventProjection";
import { normalizeAgentUiEvent } from "./agentEventContract";
import { canBecomeConclusion } from "./conclusionEligibility";
import { hasConclusionContent } from "./conclusionContent";

type ApplyTimelineFrameOptions = {
  /** 无 itemId 的旧 replay 帧是否允许 result 兼容成结论。 */
  allowLegacyResult: boolean;
  /** result 只合并文件元数据，不覆盖已由流式正文形成的结论。 */
  settleResultMetadata: boolean;
  /** canonical 过程帧不能把 combineData 暂存的正文升级成底部结论。 */
  clearCanonicalProcessConclusion: boolean;
};

/**
 * 主/子 Agent 共用的单帧投影规则。
 *
 * <p>canonical 帧只有 `run:<requestId>:final` 能写 conclusion；旧 replay 帧在
 * 没有 itemId 时才允许兼容 result。其它过程事件仍完整交给 combineData。
 * 帧终态兜底统一在 `applyAgentEventToChat` 完成，这里直接复用其写回的 payload，
 * 避免卡片与结论读到两份不同的状态。</p>
 */
export function applyTimelineFrameToChat(
  chat: CHAT.ChatItem,
  frame: ConversationReplayFrame,
  eventData: MESSAGE.EventData,
  options: ApplyTimelineFrameOptions
): CHAT.Task | undefined {
  const innerType = String(
    eventData.resultMap?.messageType || eventData.messageType || ""
  );
  const envelope = normalizeAgentUiEvent({ frame, eventData });
  const resultEligible = envelope.semanticRole
    ? canBecomeConclusion(envelope, { frame })
    : frame.itemId
      ? isRunFinalReplayFrame(frame)
      : options.allowLegacyResult;

  if (innerType === "result" && !resultEligible) {
    return undefined;
  }

  const appliedEnvelope = applyAgentEventToChat(chat, { frame, eventData });
  const projected = appliedEnvelope.eventData ?? eventData;
  if (innerType !== "result") {
    // 终轮正文（moreRounds=false）本身就是结论来源，刚由 combineData 写入
    // conclusion；这里再清一次会让它在 result 行缺失/晚到时整段消失。
    if (options.clearCanonicalProcessConclusion && frame.itemId && !resultEligible) {
      chat.conclusion = undefined;
    }
    return undefined;
  }

  if (options.settleResultMetadata && settleRootResultConclusion(chat, projected)) {
    return chat.conclusion;
  }
  const conclusion = buildTaskFromEventData(projected) as unknown as CHAT.Task;
  // eligibility 只说明“可以成为终答”，不代表这一帧真的有内容。
  // 空 result 壳不能覆盖上一轮终答，也不能挡住后面的账本摘要兜底。
  if (!hasConclusionContent(conclusion)) {
    return hasConclusionContent(chat.conclusion) ? chat.conclusion : undefined;
  }
  chat.conclusion = conclusion;
  return conclusion;
}
