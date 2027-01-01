package org.wwz.ai.infrastructure.scheduler;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.UUID;
import java.util.function.IntSupplier;

/**
 * 派生数据保留期清理（spec 034 第 10 批 T101，data-model 保留期口径）。
 * <p>事实层（runtime_events / runtime_messages / 账本）永不自动删，只清派生层：</p>
 * <ul>
 *   <li>runtime_outbox 已投递（state=delivered）保留 7 天；pending 不动，
 *       dead 死信留待人工处理，不自动删。</li>
 *   <li>子 Agent 进度投影（agent_subagent_progress 三表）跟随 run（FR-025）：
 *       run 终态后保留 30 天宽限（排障/回放窗口），宽限过后才删，运行中永不删。</li>
 *   <li>event payload fields 投影表已删（无生产写入方，审计修复）：
 *       事件字段查询走 runtime_events.payload_json，不再维护派生字段表。</li>
 * </ul>
 * <p>每日凌晨 03:45 执行（避开热点清理 03:15 与备份/蒸馏 03:30），
 * 执行前核对写入纪元，旧进程跳过；结果写 runtime_events 系统事件与
 * runtime_maintenance_markers 维护标记留痕。分批删除防长锁。</p>
 */
@Slf4j
@Component
public class DerivedRetentionCleanupJob {

    static final int OUTBOX_DELIVERED_RETENTION_DAYS = 7;
    static final int DERIVED_RETENTION_DAYS = 30;
    static final int BATCH_SIZE = 5000;
    static final int MAX_BATCHES = 40;

    private final JdbcTemplate jdbc;
    private final WriterEpochGuard epochGuard;

    public DerivedRetentionCleanupJob(JdbcTemplate jdbc, WriterEpochGuard epochGuard) {
        this.jdbc = jdbc;
        this.epochGuard = epochGuard;
    }

    public record CleanupResult(boolean skippedStaleEpoch, int outboxDeleted,
                                int progressDeleted, int progressEventsDeleted) {
    }

    @Scheduled(cron = "0 45 3 * * *", zone = "Asia/Shanghai")
    public void nightlyCleanup() {
        LocalDateTime startedAt = LocalDateTime.now();
        try {
            CleanupResult result = runCleanup(startedAt);
            log.info("derived retention cleanup done {}", result);
            recordJobRun(result.skippedStaleEpoch() ? "skipped" : "completed", startedAt,
                    "{\"outboxDeleted\":" + result.outboxDeleted()
                            + ",\"progressDeleted\":" + result.progressDeleted()
                            + ",\"progressEventsDeleted\":" + result.progressEventsDeleted()
                            + ",\"skippedStaleEpoch\":" + result.skippedStaleEpoch() + "}", null);
        } catch (RuntimeException e) {
            log.warn("derived retention cleanup failed: {}", e.getMessage());
            recordJobRun("failed", startedAt, "{}", e.getMessage());
        }
    }

    /** cron 执行落 scheduler_job_runs（job 名/结果/时间），记录失败不影响清理本身。 */
    private void recordJobRun(String status, LocalDateTime startedAt, String detail, String error) {
        try {
            jdbc.update("""
                    INSERT INTO scheduler_job_runs
                        (job_run_id, job, status, scheduled_at, started_at, finished_at, detail, error)
                    VALUES (?, 'derived_retention_cleanup', ?, ?, ?, NOW(3), CAST(? AS JSON), ?)
                    """, UUID.randomUUID().toString(), status, startedAt, startedAt, detail, error);
        } catch (RuntimeException e) {
            log.warn("record derived_retention_cleanup job run failed: {}", e.getMessage());
        }
    }

    public CleanupResult runCleanup(LocalDateTime now) {
        if (!epochGuard.isCurrentEpoch()) {
            epochGuard.writeMarker("retention_cleanup_skipped",
                    "{\"reason\":\"stale_epoch\",\"claimedEpoch\":" + epochGuard.claimedEpoch() + "}");
            log.warn("derived retention cleanup skipped: stale writer epoch claimed={}",
                    epochGuard.claimedEpoch());
            return new CleanupResult(true, 0, 0, 0);
        }
        LocalDateTime outboxCutoff = now.minusDays(OUTBOX_DELIVERED_RETENTION_DAYS);
        LocalDateTime derivedCutoff = now.minusDays(DERIVED_RETENTION_DAYS);

        int outboxDeleted = deleteInBatches(() -> jdbc.update("""
                DELETE FROM runtime_outbox
                WHERE state = 'delivered'
                  AND COALESCE(delivered_at, sent_at, updated_at) < ?
                LIMIT ?
                """, outboxCutoff, BATCH_SIZE));

        int progressEventsDeleted = deleteInBatches(() -> jdbc.update("""
                DELETE FROM agent_subagent_progress_message_events
                WHERE child_agent_id IN (
                    SELECT child_agent_id FROM agent_subagent_progress
                    WHERE status <> 'running' AND updated_at < ?)
                LIMIT ?
                """, derivedCutoff, BATCH_SIZE))
                + deleteInBatches(() -> jdbc.update("""
                DELETE FROM agent_subagent_progress_tool_events
                WHERE child_agent_id IN (
                    SELECT child_agent_id FROM agent_subagent_progress
                    WHERE status <> 'running' AND updated_at < ?)
                LIMIT ?
                """, derivedCutoff, BATCH_SIZE));

        int progressDeleted = deleteInBatches(() -> jdbc.update("""
                DELETE FROM agent_subagent_progress
                WHERE status <> 'running' AND updated_at < ?
                LIMIT ?
                """, derivedCutoff, BATCH_SIZE));

        CleanupResult result = new CleanupResult(false, outboxDeleted, progressDeleted,
                progressEventsDeleted);
        String detail = "{\"outboxDeleted\":" + outboxDeleted
                + ",\"progressDeleted\":" + progressDeleted
                + ",\"progressEventsDeleted\":" + progressEventsDeleted
                + ",\"epoch\":" + epochGuard.claimedEpoch() + "}";
        jdbc.update("""
                INSERT INTO runtime_events
                    (event_id, event_kind, event_name, visibility, source, payload_json, created_at)
                VALUES (?, 'system', 'maintenance.retention_cleanup', 'internal', 'scheduler',
                        CAST(? AS JSON), ?)
                """, UUID.randomUUID().toString(), detail, now);
        epochGuard.writeMarker("retention_cleanup", detail);
        return result;
    }

    private int deleteInBatches(IntSupplier deleteBatch) {
        int total = 0;
        for (int batch = 0; batch < MAX_BATCHES; batch++) {
            int deleted = deleteBatch.getAsInt();
            total += deleted;
            if (deleted < BATCH_SIZE) {
                break;
            }
        }
        return total;
    }
}
