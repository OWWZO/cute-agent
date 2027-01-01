package org.wwz.ai.infrastructure.dao.cute;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.wwz.ai.infrastructure.dao.cute.po.TimelineEventRow;

import java.util.List;

/**
 * timeline 事件 DAO（spec 034 第 5 批）：目录项追加进 runtime_events，
 * 读取原始事件行后由投影器折叠，无独立目录表。
 */
@Mapper
public interface ITimelineItemDao {

    int insertEvent(@Param("sessionId") String sessionId,
                    @Param("runId") String runId,
                    @Param("eventKind") String eventKind,
                    @Param("idempotencyKey") String idempotencyKey,
                    @Param("payloadJson") String payloadJson);

    List<TimelineEventRow> queryEventsBySession(
            @Param("sessionId") String sessionId);

    List<TimelineEventRow> queryEventsByRunIds(@Param("runIds") List<String> runIds);

    Long queryMaxEventSeq(@Param("sessionId") String sessionId);
}
