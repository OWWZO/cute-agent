package org.wwz.ai.infrastructure.channel.dao;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** chat_event_transports DAO（spec 034 第 5 批）。 */
@Mapper
public interface IChatEventTransportDao {

    int insertInbound(@Param("ownerUserId") String ownerUserId,
                      @Param("bindingLegacyId") Long bindingLegacyId,
                      @Param("externalMessageId") String externalMessageId,
                      @Param("externalChatId") String externalChatId,
                      @Param("sessionId") String sessionId);
}
