import type { ConversationReplayFrame } from "@/services/agentConversation";
import { isRunFinalReplayFrame } from "@/utils/timeline/timelineStore";
import {
  buildTaskFromEventData,
  combineData,
  settleRootResultConclusion,
} from "@/utils/chat";

type ApplyTimelineFrameOptions = {
  /** 无 itemId 的旧 replay 帧是否允许 result 兼容成结论。 */
  allowLegacyResult: boolean;
  /** result 只合并文件元数据，不覆盖已由流式正文形成的结论。 */
  settleResultMetadata: boolean;
  /** canonical 过程帧不能把 combineData 暂存的正文升级成底部结论。 */
  clearCanonicalProcessConclusion: boolean;
};

/**
 * 旧历史帧的失败态兜底。
 *
 * <p>修复前的回放信封只写 `running`，失败/超时/停止的卡片在 payload 里没有 `status`，
 * 前端 `resolveTaskToolStatus` 读不到失败证据就兜底成 `ok`，于是「写入失败」的历史卡
 * 刷新后变成「成功但内容为空」。帧目录（itemStatus/status）一直记着真实终态，
 * 这里只把它降级写回 eventData，**绝不升格成功态**，避免把进行中的卡片提前封口。</p>
 */
function withFrameStatusFallback(
  frame: ConversationReplayFrame,
  eventData: MESSAGE.EventData
): MESSAGE.EventData {
  // EventData.resultMap 声明为 Task，但线协议里它会平铺 tool 字段（含 status/errorMsg）；
  // 这里按记录读取，不为了一个降级兜底去扩公共类型。
  const resultMap = eventData.resultMap as unknown as
    | Record<string, unknown>
    | undefined;
  if (!resultMap) {
    return eventData;
  }
  // 已经有显式状态（实时链路或修复后的回放）时以 payload 为准。
  const nested = resultMap.resultMap as Record<string, unknown> | undefined;
  if (resultMap.status || nested?.status) {
    return eventData;
  }

  const itemStatus = String(frame.itemStatus || "").toUpperCase();
  const replayStatus = String(frame.status || "").toLowerCase();
  let fallbackStatus = "";
  if (itemStatus === "FAILED" || replayStatus === "failed" || replayStatus === "timeout") {
    fallbackStatus = "failed";
  } else if (itemStatus === "CANCELLED" || replayStatus === "stopped") {
    fallbackStatus = "cancelled";
  }
  if (!fallbackStatus) {
    return eventData;
  }

  return {
    ...eventData,
    resultMap: {
      ...resultMap,
      status: fallbackStatus,
    } as unknown as MESSAGE.Task,
  };
}

/**
 * 主/子 Agent 共用的单帧投影规则。
 *
 * <p>canonical 帧只有 `run:<requestId>:final` 能写 conclusion；旧 replay 帧在
 * 没有 itemId 时才允许兼容 result。其它过程事件仍完整交给 combineData。</p>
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
  const resultEligible = frame.itemId
    ? isRunFinalReplayFrame(frame)
    : options.allowLegacyResult;

  if (innerType === "result" && !resultEligible) {
    return undefined;
  }

  const projected = withFrameStatusFallback(frame, eventData);
  combineData(projected, chat);
  if (innerType !== "result") {
    if (options.clearCanonicalProcessConclusion && frame.itemId) {
      chat.conclusion = undefined;
    }
    return undefined;
  }

  if (options.settleResultMetadata && settleRootResultConclusion(chat, projected)) {
    return chat.conclusion;
  }
  const conclusion = buildTaskFromEventData(projected) as unknown as CHAT.Task;
  chat.conclusion = conclusion;
  return conclusion;
}
