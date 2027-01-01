package org.wwz.ai.infrastructure.hotspot.feedback;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import org.wwz.ai.domain.hotspot.feedback.port.HotspotFeedbackRepository;

import javax.sql.DataSource;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * 反馈限流状态、封禁和反馈记录的 MySQL 实现；并发串行化依赖调用方事务内的行锁。
 */
@Repository
public class HotspotFeedbackRepositoryAdapter implements HotspotFeedbackRepository {

    private final JdbcTemplate jdbc;

    public HotspotFeedbackRepositoryAdapter(@Qualifier("hotspotDataSource") DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @Override
    public void ensureState(String sourceHash, Instant expiresAt) {
        jdbc.update("INSERT INTO runtime_work_items "
                        + "(work_id, owner_user_id, source, work_class, state, deadline_at, "
                        + "source_hash, submission_attempts, submissions, expires_at) "
                        + "VALUES (UUID(), NULL, 'system', 'feedback_submission', 'waiting', ?, "
                        + "?, JSON_ARRAY(), JSON_ARRAY(), ?) "
                        + "ON DUPLICATE KEY UPDATE expires_at = expires_at",
                utc(expiresAt), sourceHash, utc(expiresAt));
    }

    @Override
    public Optional<SubmissionState> lockState(String sourceHash) {
        List<SubmissionState> rows = jdbc.query(
                "SELECT source_hash, submission_attempts AS attempts, submissions, expires_at "
                        + "FROM runtime_work_items WHERE work_class = 'feedback_submission' "
                        + "AND source_hash = ? FOR UPDATE",
                (rs, rowNum) -> new SubmissionState(
                        rs.getString("source_hash"),
                        parseAttempts(rs.getString("attempts")),
                        parseSubmissions(rs.getString("submissions")),
                        instant(rs.getObject("expires_at"))),
                sourceHash);
        return rows.stream().findFirst();
    }

    @Override
    public Optional<Ban> activeBan(List<String> keys, Instant now) {
        if (keys.isEmpty()) {
            return Optional.empty();
        }
        String placeholders = String.join(",", Collections.nCopies(keys.size(), "?"));
        List<Object> args = new ArrayList<>(keys);
        args.add(utc(now));
        List<Ban> rows = jdbc.query(
                "SELECT source_hash, expires_at, reason FROM feed_interaction_restrictions "
                        + "WHERE source_hash IN (" + placeholders + ") "
                        + "AND (expires_at IS NULL OR expires_at > ?) "
                        + "ORDER BY (expires_at IS NULL) DESC, expires_at DESC LIMIT 1",
                (rs, rowNum) -> new Ban(rs.getString("source_hash"),
                        instant(rs.getObject("expires_at")), rs.getString("reason")),
                args.toArray());
        return rows.stream().findFirst();
    }

    @Override
    public void deleteExpiredBans(List<String> keys, Instant now) {
        if (keys.isEmpty()) {
            return;
        }
        String placeholders = String.join(",", Collections.nCopies(keys.size(), "?"));
        List<Object> args = new ArrayList<>(keys);
        args.add(utc(now));
        jdbc.update("DELETE FROM feed_interaction_restrictions WHERE source_hash IN (" + placeholders + ") "
                + "AND expires_at IS NOT NULL AND expires_at <= ?", args.toArray());
    }

    @Override
    public void insertAutoBan(String sourceHash, String reason, String createdBy, Instant expiresAt) {
        jdbc.update("INSERT IGNORE INTO feed_interaction_restrictions "
                        + "(restriction_id, owner_user_id, restriction_kind, source_hash, reason, "
                        + "created_by, created_at, expires_at) "
                        + "VALUES (UUID(), NULL, 'feedback_ban', ?, ?, ?, UTC_TIMESTAMP(3), ?)",
                sourceHash, reason, createdBy, utc(expiresAt));
    }

    @Override
    public void saveState(SubmissionState state) {
        jdbc.update("UPDATE runtime_work_items "
                        + "SET submission_attempts = ?, submissions = ?, expires_at = ?, "
                        + "deadline_at = ? WHERE work_class = 'feedback_submission' AND source_hash = ?",
                attemptsJson(state.attempts()), submissionsJson(state.submissions()),
                utc(state.expiresAt()), utc(state.expiresAt()), state.sourceHash());
    }

    @Override
    public long insert(NewFeedback feedback) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO feed_interactions "
                            + "(interaction_id, owner_user_id, target_key, interaction_kind, "
                            + "content, email, page_url, surface_id, kind, screenshot_key, "
                            + "source_hash, status, forward_error) "
                            + "VALUES (UUID(), NULL, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'pending')",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, feedback.surfaceId());
            ps.setString(2, feedback.kind());
            ps.setString(3, feedback.content());
            ps.setString(4, feedback.email());
            ps.setString(5, feedback.pageUrl());
            ps.setString(6, feedback.surfaceId());
            ps.setString(7, feedback.kind());
            ps.setString(8, feedback.screenshotKey());
            ps.setString(9, feedback.sourceHash());
            ps.setString(10, feedback.status());
            return ps;
        }, keys);
        Number key = keys.getKey();
        if (key == null) {
            throw new IllegalStateException("feed_interactions insert returned no id");
        }
        return key.longValue();
    }

    @Override
    public List<PendingFeedback> listPendingForward(Instant createdBefore, Instant createdAfter,
                                                    int limit) {
        return jdbc.query("""
                SELECT id, content, email, page_url, surface_id, kind, note,
                       screenshot_key, created_at
                FROM feed_interactions
                WHERE forwarded_at IS NULL AND forward_error IS NOT NULL
                  AND created_at < ? AND created_at > ?
                ORDER BY id LIMIT ?
                """, (rs, rowNum) -> new PendingFeedback(rs.getLong("id"),
                rs.getString("content"), rs.getString("email"), rs.getString("page_url"),
                rs.getString("surface_id"), rs.getString("kind"), rs.getString("note"),
                rs.getString("screenshot_key"), instant(rs.getObject("created_at"))),
                utc(createdBefore), utc(createdAfter), limit);
    }

    @Override
    public Optional<PendingFeedback> findPendingForward(long id) {
        List<PendingFeedback> rows = jdbc.query("""
                SELECT id, content, email, page_url, surface_id, kind, note,
                       screenshot_key, created_at
                FROM feed_interactions
                WHERE id = ? AND forwarded_at IS NULL
                """, (rs, rowNum) -> new PendingFeedback(rs.getLong("id"),
                rs.getString("content"), rs.getString("email"), rs.getString("page_url"),
                rs.getString("surface_id"), rs.getString("kind"), rs.getString("note"),
                rs.getString("screenshot_key"), instant(rs.getObject("created_at"))), id);
        return rows.stream().findFirst();
    }

    @Override
    public void markForwarded(long id, Instant now) {
        jdbc.update("""
                UPDATE feed_interactions
                SET forwarded_at = ?, forward_error = NULL
                WHERE id = ? AND forwarded_at IS NULL
                """, utc(now), id);
    }

    @Override
    public void markForwardError(long id, String error) {
        String text = error == null || error.isBlank() ? "forward failed" : error;
        jdbc.update("UPDATE feed_interactions SET forward_error = ? WHERE id = ? AND forwarded_at IS NULL",
                text.length() <= 300 ? text : text.substring(0, 300), id);
    }

    private static String attemptsJson(List<Instant> attempts) {
        JSONArray array = new JSONArray();
        for (Instant attempt : attempts) {
            array.add(attempt.toEpochMilli());
        }
        return JSON.toJSONString(array);
    }

    private static String submissionsJson(List<Submission> submissions) {
        JSONArray array = new JSONArray();
        for (Submission submission : submissions) {
            JSONObject item = new JSONObject();
            item.put("id", submission.id());
            item.put("at", submission.at().toEpochMilli());
            item.put("fingerprint", submission.fingerprint());
            array.add(item);
        }
        return JSON.toJSONString(array);
    }

    private static List<Instant> parseAttempts(String json) {
        if (json == null || json.isBlank()) {
            return new ArrayList<>();
        }
        List<Instant> attempts = new ArrayList<>();
        for (Object value : JSON.parseArray(json)) {
            if (value instanceof Number number) {
                attempts.add(Instant.ofEpochMilli(number.longValue()));
            }
        }
        return attempts;
    }

    private static List<Submission> parseSubmissions(String json) {
        if (json == null || json.isBlank()) {
            return new ArrayList<>();
        }
        List<Submission> submissions = new ArrayList<>();
        for (Object value : JSON.parseArray(json)) {
            if (value instanceof JSONObject item) {
                submissions.add(new Submission(item.getLongValue("id"),
                        Instant.ofEpochMilli(item.getLongValue("at")),
                        item.getString("fingerprint")));
            }
        }
        return submissions;
    }

    private static LocalDateTime utc(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(Object value) {
        if (value instanceof LocalDateTime time) {
            return time.toInstant(ZoneOffset.UTC);
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toInstant();
        }
        return null;
    }
}
