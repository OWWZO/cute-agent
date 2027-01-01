package org.wwz.ai.infrastructure.adapter.repository.channel;

import lombok.extern.slf4j.Slf4j;
import org.wwz.ai.domain.agent.channel.port.ChatEventTransportPort;
import org.wwz.ai.infrastructure.channel.dao.IChatEventTransportDao;

/** {@link ChatEventTransportPort} 的 MyBatis 实现；记录失败只告警不抛。 */
@Slf4j
public class MyBatisChatEventTransportAdapter implements ChatEventTransportPort {

    private final IChatEventTransportDao dao;

    public MyBatisChatEventTransportAdapter(IChatEventTransportDao dao) {
        this.dao = dao;
    }

    @Override
    public void recordInbound(String ownerUserId, Long bindingLegacyId,
                              String externalMessageId, String externalChatId, String sessionId) {
        try {
            dao.insertInbound(ownerUserId, bindingLegacyId,
                    externalMessageId, externalChatId, sessionId);
        } catch (RuntimeException e) {
            log.warn("记录渠道入站投递失败 bindingId={} sessionId={}",
                    bindingLegacyId, sessionId, e);
        }
    }
}
