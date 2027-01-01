package org.wwz.ai.infrastructure.hotspot.notify;

import com.alibaba.fastjson.JSON;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.notify.HotspotDeliveryRepository;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotDeliveryRepositoryAdapter implements HotspotDeliveryRepository {

    private final JdbcTemplate jdbc;

    public HotspotDeliveryRepositoryAdapter(@Qualifier("hotspotDataSource") DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @Override
    public List<Target> enabledTargets(String purpose) {
        return jdbc.query("""
                SELECT `key`, purpose, kind, enabled, enabled_at, config_ref
                FROM scheduler_delivery_targets
                WHERE purpose = ? AND enabled = 1
                ORDER BY `key`
                """, (rs, rowNum) -> new Target(rs.getString("key"), rs.getString("purpose"),
                rs.getString("kind"), rs.getBoolean("enabled"),
                instant(rs.getObject("enabled_at")), rs.getString("config_ref")), purpose);
    }

    @Override
    public Optional<Target> findTarget(String key) {
        List<Target> rows = jdbc.query("""
                SELECT `key`, purpose, kind, enabled, enabled_at, config_ref
                FROM scheduler_delivery_targets WHERE `key` = ?
                """, (rs, rowNum) -> new Target(rs.getString("key"), rs.getString("purpose"),
                rs.getString("kind"), rs.getBoolean("enabled"),
                instant(rs.getObject("enabled_at")), rs.getString("config_ref")), key);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public Optional<Delivery> findDelivery(String targetKey, String dedupeKey) {
        List<Delivery> rows = jdbc.query("""
                SELECT * FROM runtime_outbox WHERE projection_kind = 'hotspot_delivery'
                  AND target_key = ? AND dedupe_key = ?
                """, (rs, rowNum) -> new Delivery(rs.getLong("id"), rs.getString("target_key"),
                rs.getString("subject_kind"), rs.getString("subject_id"),
                rs.getString("dedupe_key"), rs.getString("status"), rs.getInt("attempts"),
                parseJson(rs.getString("payload")), rs.getString("response"),
                instant(rs.getObject("created_at")), instant(rs.getObject("sent_at")),
                instant(rs.getObject("updated_at"))), targetKey, dedupeKey);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public boolean insertPending(String targetKey, String subjectKind, String subjectId,
                                 String dedupeKey, Object payload, Instant now) {
        LocalDateTime at = utc(now);
        int rows = jdbc.update("""
                INSERT IGNORE INTO runtime_outbox
                    (outbox_id, owner_user_id, projection_kind, state, attempt_count,
                     target_key, subject_kind, subject_id, dedupe_key, status, attempts,
                     payload, created_at, updated_at)
                VALUES (UUID(), NULL, 'hotspot_delivery', 'pending', 0,
                        ?, ?, ?, ?, 'pending', 0, ?, ?, ?)
                """, targetKey, subjectKind, subjectId, dedupeKey,
                payload == null ? null : JSON.toJSONString(payload), at, at);
        return rows > 0;
    }

    @Override
    public void markSending(long id, Instant now) {
        jdbc.update("""
                UPDATE runtime_outbox SET status = 'sending', state = 'pending',
                    attempts = attempts + 1, attempt_count = attempt_count + 1, updated_at = ?
                WHERE id = ? AND status = 'pending'
                """, utc(now), id);
    }

    @Override
    public void markResult(long id, String status, String response, Instant sentAt, Instant now) {
        jdbc.update("""
                UPDATE runtime_outbox SET status = ?,
                    state = CASE WHEN ? IN ('sent', 'skipped') THEN 'delivered'
                                 WHEN ? IN ('failed', 'unknown') THEN 'dead' ELSE 'pending' END,
                    response = ?, sent_at = ?, delivered_at = ?, updated_at = ?
                WHERE id = ?
                """, status, status, status, response, sentAt == null ? null : utc(sentAt),
                sentAt == null ? null : utc(sentAt), utc(now), id);
    }

    @Override
    public boolean acquireLease(String leaseKey, String holder, Duration lease, Instant now) {
        LocalDateTime at = utc(now);
        LocalDateTime expiresAt = utc(now.plus(lease));
        jdbc.update("""
                INSERT INTO runtime_work_items
                    (work_id, owner_user_id, source, work_class, state, lease_owner, lease_until,
                     deadline_at, lease_key, holder, expires_at)
                VALUES (UUID(), NULL, 'system', 'delivery_lease', 'running', ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE
                    holder = IF(expires_at < ?, VALUES(holder), holder),
                    lease_owner = IF(expires_at < ?, VALUES(lease_owner), lease_owner),
                    expires_at = IF(expires_at < ?, VALUES(expires_at), expires_at),
                    lease_until = IF(expires_at < ?, VALUES(lease_until), lease_until),
                    deadline_at = IF(expires_at < ?, VALUES(deadline_at), deadline_at)
                """, holder, expiresAt, expiresAt, leaseKey, holder, expiresAt,
                at, at, at, at, at);
        List<String> current = jdbc.queryForList(
                "SELECT holder FROM runtime_work_items WHERE work_class = 'delivery_lease' AND lease_key = ?",
                String.class, leaseKey);
        return !current.isEmpty() && holder.equals(current.get(0));
    }

    @Override
    public void releaseLease(String leaseKey, String holder) {
        jdbc.update("DELETE FROM runtime_work_items WHERE work_class = 'delivery_lease' AND lease_key = ? AND holder = ?",
                leaseKey, holder);
    }

    @Override
    public int markStaleDeliveries(Instant cutoff, Instant now) {
        LocalDateTime at = utc(now);
        LocalDateTime before = utc(cutoff);
        int sending = jdbc.update("""
                UPDATE runtime_outbox SET status = 'unknown', state = 'dead',
                    response = COALESCE(response, '发送中进程中断，是否送达未知'), updated_at = ?
                WHERE projection_kind = 'hotspot_delivery'
                  AND status = 'sending' AND updated_at < ?
                """, at, before);
        int pending = jdbc.update("""
                UPDATE runtime_outbox SET status = 'failed', state = 'dead',
                    response = COALESCE(response, '发送前进程中断，没有发出'), updated_at = ?
                WHERE projection_kind = 'hotspot_delivery'
                  AND status = 'pending' AND updated_at < ?
                """, at, before);
        return sending + pending;
    }

    private static Object parseJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return JSON.parse(json);
        } catch (RuntimeException e) {
            return json;
        }
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LocalDateTime time) {
            return time.toInstant(ZoneOffset.UTC);
        }
        if (value instanceof Timestamp time) {
            return time.toInstant();
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        throw new IllegalArgumentException("Unsupported time value: " + value.getClass());
    }
}
