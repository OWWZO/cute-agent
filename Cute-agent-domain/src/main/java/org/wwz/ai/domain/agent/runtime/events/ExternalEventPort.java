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

    /**
     * 以乐观锁抢占一次重试：只有当前 version 与读取时一致才成功。
     *
     * <p>返回 true 表示本次调用抢到了处理权（行已进入 PROCESSING 且 version+1）；
     * 返回 false 表示另一个执行者先抢到，调用方必须按重复事件处理。</p>
     */
    boolean claimForRetry(String eventId, long expectedVersion);

    /** 把同幂等键下的旧行收敛成 SUPERSEDED，避免它永远停在 RECEIVED。 */
    boolean markSuperseded(String eventId, String supersededByEventId);

    /** 事务回滚后补记失败审计；只覆盖 RECEIVED / FAILED，不能降级已路由事件。 */
    void markFailureIfPending(String eventId, String status, String errorMsg);

    /**
     * 原子抢占重放并自增重放次数；版本不匹配或状态不允许时返回 0。
     *
     * <p>用于生成重放专用 Inbox 幂等键，同时保证两个并发重放只有一个成功。</p>
     */
    int incrementReplayCount(String eventId, long expectedVersion);

    List<ExternalEventSubscription> listEnabledSubscriptions(String source);
}
