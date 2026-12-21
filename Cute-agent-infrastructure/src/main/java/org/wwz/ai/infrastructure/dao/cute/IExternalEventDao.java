package org.wwz.ai.infrastructure.dao.cute;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.wwz.ai.infrastructure.dao.cute.po.ExternalEventPO;

@Mapper
public interface IExternalEventDao {

    int insertIfAbsent(ExternalEventPO row);

    ExternalEventPO selectByEventId(@Param("eventId") String eventId);

    ExternalEventPO selectBySourceAndKey(@Param("source") String source,
                                         @Param("idempotencyKey") String idempotencyKey);

    int updateStatus(@Param("eventId") String eventId,
                     @Param("status") String status,
                     @Param("targetSessionId") String targetSessionId,
                     @Param("errorMsg") String errorMsg);

    int reopenForRetry(@Param("eventId") String eventId,
                       @Param("expectedVersion") long expectedVersion);

    int markSuperseded(@Param("eventId") String eventId,
                       @Param("supersededByEventId") String supersededByEventId);

    int markFailureIfPending(@Param("eventId") String eventId,
                             @Param("status") String status,
                             @Param("errorMsg") String errorMsg);

    int incrementReplayCount(@Param("eventId") String eventId,
                             @Param("expectedVersion") long expectedVersion);
}
