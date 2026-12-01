import { combineData } from "@/utils/chat";
import type { AgentUIEventEnvelope } from "@/types/timeline";
import {
  applyAgentIdentityToEventData,
  normalizeAgentUiEvent,
} from "./agentEventContract";

type ApplyAgentEventOptions = {
  allowLegacyResult?: boolean;
  settleResultMetadata?: boolean;
  clearCanonicalProcessConclusion?: boolean;
};

/**
 * 帧终态的兜底口径。
 *
 * <p>旧回放信封的 payload 可能没有 `status`，真实终态只记在帧目录上；
 * 这里按 item 级优先、run 级兜底的顺序补一个可消费的终态。
 * 只有 payload 完全没有状态时才调用，运行中的卡片不会被提前封口。</p>
 */
function resolveFrameTerminalStatus(envelope: AgentUIEventEnvelope): string {
  if (envelope.itemStatus === "FAILED") return "failed";
  if (envelope.itemStatus === "CANCELLED") return "cancelled";
  const status = String(envelope.status || "").toLowerCase();
  if (status === "failed" || status === "timeout") return "failed";
  if (status === "stopped" || status === "cancelled") return "cancelled";
  if (envelope.itemStatus === "COMPLETED") return "success";
  return "";
}

/**
 * 实时与回放共用的事件应用入口。
 *
 * 具体状态降级 / 跨会话父链裁剪仍由现有 timeline 投影函数处理；这里保证
 * 所有入口都从同一个规范化 envelope 出发，不再按来源补身份字段。
 */
export function applyAgentEventToChat(
  chat: CHAT.ChatItem,
  input: Parameters<typeof normalizeAgentUiEvent>[0],
  options: ApplyAgentEventOptions = {}
): AgentUIEventEnvelope {
  const envelope = normalizeAgentUiEvent(input);
  if (envelope.eventData) {
    let eventData = applyAgentIdentityToEventData(envelope.eventData, envelope);
    const resultMap = eventData.resultMap as unknown as Record<string, unknown> | undefined;
    if (resultMap && !resultMap.status && (envelope.itemStatus || envelope.status)) {
      const status = resolveFrameTerminalStatus(envelope);
      if (status) {
        eventData = {
          ...eventData,
          resultMap: { ...resultMap, status } as unknown as MESSAGE.Task,
        };
      }
    }
    // 兜底后的 payload 必须回写到 envelope：结论构建与卡片渲染读的是同一份数据，
    // 否则终态只对其中一个入口生效。
    envelope.eventData = eventData;
    combineData(eventData, chat);
  }
  if (
    options.clearCanonicalProcessConclusion
    && envelope.itemId
    && envelope.messageType !== "result"
  ) {
    chat.conclusion = undefined;
  }
  return envelope;
}
