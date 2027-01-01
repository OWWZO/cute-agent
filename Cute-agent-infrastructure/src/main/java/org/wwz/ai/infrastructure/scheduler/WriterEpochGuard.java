package org.wwz.ai.infrastructure.scheduler;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * 写入纪元守卫（spec 034 第 10 批收尾，第 1 批建表）。
 * <p>进程启动时认领新纪元（runtime_writer_epoch 自增）并写维护标记；
 * 后启动的进程纪元更高，旧进程在执行派生清理等维护写之前先核对纪元，
 * 纪元已被顶替就跳过，防止旧进程在新 schema 上继续删数据。
 * 认领失败（库不可用）时纪元为 -1，维护写一律跳过，宁可不删不可误删。</p>
 */
@Slf4j
@Component
public class WriterEpochGuard {

    static final String EPOCH_KEY = "primary_writer";

    private final JdbcTemplate jdbc;
    private volatile long claimedEpoch = -1L;

    public WriterEpochGuard(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void claimOnStartup() {
        try {
            claimedEpoch = claim();
            writeMarker("writer_epoch_claim",
                    "{\"epoch\":" + claimedEpoch + "}");
            log.info("writer epoch claimed epoch={}", claimedEpoch);
        } catch (RuntimeException e) {
            claimedEpoch = -1L;
            log.warn("writer epoch claim failed, maintenance writes disabled: {}", e.getMessage());
        }
    }

    /** 认领新纪元并返回纪元值；并发启动时后认领者纪元更高。 */
    long claim() {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("""
                INSERT IGNORE INTO runtime_writer_epoch (epoch_key, epoch_value, updated_at)
                VALUES (?, 0, ?)
                """, EPOCH_KEY, now);
        jdbc.update("""
                UPDATE runtime_writer_epoch
                SET epoch_value = epoch_value + 1, updated_at = ?
                WHERE epoch_key = ?
                """, now, EPOCH_KEY);
        Long epoch = jdbc.queryForObject(
                "SELECT epoch_value FROM runtime_writer_epoch WHERE epoch_key = ?",
                Long.class, EPOCH_KEY);
        return epoch == null ? -1L : epoch;
    }

    /** 本进程纪元是否仍是当前纪元；未认领或已被新进程顶替都返回 false。 */
    public boolean isCurrentEpoch() {
        long claimed = claimedEpoch;
        if (claimed < 0) {
            return false;
        }
        try {
            Long current = jdbc.queryForObject(
                    "SELECT epoch_value FROM runtime_writer_epoch WHERE epoch_key = ?",
                    Long.class, EPOCH_KEY);
            return current != null && current == claimed;
        } catch (RuntimeException e) {
            log.warn("writer epoch check failed: {}", e.getMessage());
            return false;
        }
    }

    public long claimedEpoch() {
        return claimedEpoch;
    }

    /** 写维护标记（runtime_maintenance_markers），供运维核对维护动作留痕。 */
    public void writeMarker(String markerKind, String detailJson) {
        jdbc.update("""
                INSERT INTO runtime_maintenance_markers (marker_id, marker_kind, detail_json, created_at)
                VALUES (?, ?, CAST(? AS JSON), ?)
                """, UUID.randomUUID().toString(), markerKind, detailJson, LocalDateTime.now());
    }
}
