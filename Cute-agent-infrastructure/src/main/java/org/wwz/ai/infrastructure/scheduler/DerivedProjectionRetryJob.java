package org.wwz.ai.infrastructure.scheduler;

import com.alibaba.fastjson.JSON;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.memory.SessionContextChainService;
import org.wwz.ai.infrastructure.memory.file.JdbcMemoryIndexService;

import java.util.List;
import java.util.Map;

/**
 * 派生投影 outbox 重试/死信收口（034 缺口9）。
 *
 * <p>memory_file / run_index / resume_projection 投影失败先落
 * runtime_outbox pending，本任务按 next_attempt_at 到期重放，
 * 成功标 delivered，失败指数退避，尝试满 {@link #MAX_ATTEMPTS}
 * 次标 dead 不再重试（死信可查，不静默丢）。账本与上下文链两事务
 * 的不一致窗口由此对账修复：resume 投影可重刷、搜索投影可重放，
 * 事实层不依赖派生层。</p>
 */
@Slf4j
@Component
public class DerivedProjectionRetryJob {

    static final int MAX_ATTEMPTS = 5;
    private static final int BATCH = 50;

    private final JdbcTemplate jdbc;
    private final ObjectProvider<JdbcMemoryIndexService> memoryIndex;
    private final ObjectProvider<SessionContextChainService> contextChain;

    public DerivedProjectionRetryJob(JdbcTemplate jdbc,
                                     ObjectProvider<JdbcMemoryIndexService> memoryIndex,
                                     ObjectProvider<SessionContextChainService> contextChain) {
        this.jdbc = jdbc;
        this.memoryIndex = memoryIndex;
        this.contextChain = contextChain;
    }

    @Scheduled(fixedDelayString = "${cute.derived.retry-delay-ms:60000}",
            initialDelayString = "${cute.derived.retry-initial-delay-ms:30000}")
    public void retryDue() {
        List<Map<String, Object>> rows;
        try {
            rows = jdbc.queryForList(
                    "SELECT outbox_id, owner_user_id, projection_kind, attempt_count, "
                            + "CAST(payload AS CHAR) AS payload FROM runtime_outbox "
                            + "WHERE state = 'pending' "
                            + "AND projection_kind IN ('memory_file', 'run_index', 'resume_projection') "
                            + "AND (next_attempt_at IS NULL OR next_attempt_at <= NOW(3)) "
                            + "ORDER BY created_at ASC LIMIT ?",
                    BATCH);
        } catch (RuntimeException e) {
            log.debug("derived retry scan skipped: {}", e.toString());
            return;
        }
        for (Map<String, Object> row : rows) {
            retryOne(row);
        }
    }

    private void retryOne(Map<String, Object> row) {
        String outboxId = String.valueOf(row.get("outbox_id"));
        String kind = String.valueOf(row.get("projection_kind"));
        String owner = row.get("owner_user_id") == null
                ? null : String.valueOf(row.get("owner_user_id"));
        int attempts = row.get("attempt_count") instanceof Number n ? n.intValue() : 0;
        try {
            Map<String, Object> payload = row.get("payload") == null
                    ? Map.of() : JSON.parseObject(String.valueOf(row.get("payload")));
            if ("resume_projection".equals(kind)) {
                SessionContextChainService chain = contextChain.getIfAvailable();
                if (chain == null) {
                    throw new IllegalStateException("context chain unavailable");
                }
                chain.refreshResumeProjection(String.valueOf(payload.get("sessionId")));
            } else {
                JdbcMemoryIndexService index = memoryIndex.getIfAvailable();
                if (index == null) {
                    throw new IllegalStateException("memory index unavailable");
                }
                index.retryDerived(kind, owner, payload);
            }
            jdbc.update("UPDATE runtime_outbox SET state = 'delivered', "
                    + "delivered_at = NOW(3), attempt_count = ? WHERE outbox_id = ?",
                    attempts + 1, outboxId);
        } catch (RuntimeException e) {
            int next = attempts + 1;
            if (next >= MAX_ATTEMPTS) {
                jdbc.update("UPDATE runtime_outbox SET state = 'dead', attempt_count = ? "
                        + "WHERE outbox_id = ?", next, outboxId);
                log.error("derived projection dead-letter kind={} outboxId={}", kind, outboxId, e);
            } else {
                long backoffMinutes = 1L << Math.min(next, 5);
                jdbc.update("UPDATE runtime_outbox SET attempt_count = ?, "
                                + "next_attempt_at = DATE_ADD(NOW(3), INTERVAL ? MINUTE) "
                                + "WHERE outbox_id = ?",
                        next, backoffMinutes, outboxId);
                log.warn("derived projection retry failed kind={} attempt={} outboxId={}",
                        kind, next, outboxId, e);
            }
        }
    }
}
