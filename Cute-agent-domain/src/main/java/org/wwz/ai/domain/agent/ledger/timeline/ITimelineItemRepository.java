package org.wwz.ai.domain.agent.ledger.timeline;

import java.util.List;

/**
 * 时间线目录仓储端口（spec 034 第 5 批）。目录项以事件追加进 runtime_events，
 * 读取按 event_seq 投影折叠重建，无独立目录表，不是第二执行事实源。
 */
public interface ITimelineItemRepository {

    int upsert(TimelineItem item);

    int upsertBatch(List<TimelineItem> items);

    /**
     * 按会话与稳定 itemId 查询目录行，供同一父项复用 order_key。
     */
    TimelineItem queryBySessionAndItemId(String sessionId, String itemId);

    /**
     * 按 run 批量读取目录。入参为空时返回空列表，实现必须使用单条 IN 查询。
     */
    List<TimelineItem> queryByRunIds(List<String> runIds);

    /** 会话 timeline 事件水位（runtime_events.event_seq 最大值），账本因果坐标；SSE 续传水位是会话投影序号，两套坐标不得混用。 */
    default long maxEventSeq(String sessionId) {
        return 0L;
    }
}
