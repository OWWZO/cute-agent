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
                FROM hotspot_notify_target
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
                FROM hotspot_notify_target WHERE `key` = ?
                """, (rs, rowNum) -> new Target(rs.getString("key"), rs.getString("purpose"),
                rs.getString("kind"), rs.getBoolean("enabled"),
                instant(rs.getObject("enabled_at")), rs.getString("config_ref")), key);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public Optional<Delivery> findDelivery(String targetKey, String dedupeKey) {
        List<Delivery> rows = jdbc.query("""
                SELECT * FROM hotspot_delivery WHERE target_key = ? AND dedupe_key = ?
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
                INSERT IGNORE INTO hotspot_delivery
                    (target_key, subject_kind, subject_id, dedupe_key, status, attempts,
                     payload, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'pending', 0, ?, ?, ?)
                """, targetKey, subjectKind, subjectId, dedupeKey,
                payload == null ? null : JSON.toJSONString(payload), at, at);
        return rows > 0;
    }

    @Override
    public void markSending(long id, Instant now) {
        jdbc.update("""
                UPDATE hotspot_delivery SET status = 'sending', attempts = attempts + 1, updated_at = ?
                WHERE id = ? AND status = 'pending'
                """, utc(now), id);
    }

    @Override
    public void markResult(long id, String status, String response, Instant sentAt, Instant now) {
        jdbc.update("""
                UPDATE hotspot_delivery SET status = ?, response = ?, sent_at = ?, updated_at = ?
                WHERE id = ?
                """, status, response, sentAt == null ? null : utc(sentAt), utc(now), id);
    }

    @Override
    public boolean acquireLease(String leaseKey, String holder, Duration lease, Instant now) {
        LocalDateTime at = utc(now);
        LocalDateTime expiresAt = utc(now.plus(lease));
        jdbc.update("""
                INSERT INTO hotspot_delivery_lease (lease_key, holder, expires_at)
                VALUES (?, ?, ?)
                ON DUPLICATE KEY UPDATE
                    holder = IF(expires_at < ?, VALUES(holder), holder),
                    expires_at = IF(expires_at < ?, VALUES(expires_at), expires_at)
                """, leaseKey, holder, expiresAt, at, at);
        List<String> current = jdbc.queryForList(
                "SELECT holder FROM hotspot_delivery_lease WHERE lease_key = ?",
                String.class, leaseKey);
        return !current.isEmpty() && holder.equals(current.get(0));
    }

    @Override
    public void releaseLease(String leaseKey, String holder) {
        jdbc.update("DELETE FROM hotspot_delivery_lease WHERE lease_key = ? AND holder = ?",
                leaseKey, holder);
    }

    @Override
    public int markStaleDeliveries(Instant cutoff, Instant now) {
        LocalDateTime at = utc(now);
        LocalDateTime before = utc(cutoff);
        int sending = jdbc.update("""
                UPDATE hotspot_delivery SET status = 'unknown',
                    response = COALESCE(response, '发送中进程中断，是否送达未知'), updated_at = ?
                WHERE status = 'sending' AND updated_at < ?
                """, at, before);
        int pending = jdbc.update("""
                UPDATE hotspot_delivery SET status = 'failed',
                    response = COALESCE(response, '发送前进程中断，没有发出'), updated_at = ?
                WHERE status = 'pending' AND updated_at < ?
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
