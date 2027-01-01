package org.wwz.ai.domain.agent.channel.port;

/**
 * 渠道消息投递记录端口（spec 034 第 5 批，chat_event_transports）。
 * 记录失败不阻断消息主流程，由实现方吞异常或调用方兜底。
 */
public interface ChatEventTransportPort {

    /**
     * 记录一条入站渠道消息。
     *
     * @param ownerUserId       渠道身份对应的内部用户（ch_*）
     * @param bindingLegacyId   bot 绑定行 legacy_id
     * @param externalMessageId 平台消息 id，可空
     * @param externalChatId    平台会话目标 id，可空
     * @param sessionId         内部会话 id
     */
    void recordInbound(String ownerUserId, Long bindingLegacyId,
                       String externalMessageId, String externalChatId, String sessionId);
}
