package org.wwz.ai.domain.agent.runtime.events;

import java.util.List;
import java.util.Optional;

/**
 * 外部事件审计与订阅持久化端口。
 */
public interface ExternalEventPort {

    /** 唯一键 (source, idempotencyKey) 插入；重复返回 false。 */
    boolean insertIfAbsent(ExternalEventRecord record);

    Optional<ExternalEventRecord> findByEventId(String eventId);

    Optional<ExternalEventRecord> findBySourceAndIdempotencyKey(String source, String idempotencyKey);

    void updateStatus(String eventId, String status, String targetSessionId, String errorMsg);

    /** 仅允许 FAILED / RECEIVED 行重新进入处理中；并发完成的行不会被回退。 */
    boolean reopenForRetry(String eventId);

    /** 事务回滚后补记失败审计；只覆盖 RECEIVED / FAILED，不能降级已路由事件。 */
    void markFailureIfPending(String eventId, String status, String errorMsg);

    /** 原子自增重放次数并返回新值；用于生成重放专用 Inbox 幂等键。 */
    int incrementReplayCount(String eventId);

    List<ExternalEventSubscription> listEnabledSubscriptions(String source);
}
