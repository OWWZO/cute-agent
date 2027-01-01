package org.wwz.ai.infrastructure.hotspot.admin;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.serializer.SerializerFeature;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminPort;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminRepository;
import org.wwz.ai.domain.hotspot.model.Budget;
import org.wwz.ai.domain.hotspot.model.Job;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.infrastructure.hotspot.dao.admin.HotspotAuditLogMapper;
import org.wwz.ai.infrastructure.hotspot.dao.admin.HotspotAuditLogPO;
import org.wwz.ai.infrastructure.hotspot.dao.admin.HotspotSettingMapper;
import org.wwz.ai.infrastructure.hotspot.dao.admin.HotspotSettingPO;
import org.wwz.ai.types.hotspot.enums.HotspotWireEnum;
import org.wwz.ai.types.hotspot.enums.JobStatus;
import org.wwz.ai.types.hotspot.enums.ParticipationMode;
import org.wwz.ai.types.hotspot.enums.SourceHealth;
import org.wwz.ai.types.hotspot.enums.SourceKind;
import org.wwz.ai.types.hotspot.enums.Tier;

import javax.sql.DataSource;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 后台聚合仓储实现：MyBatis 负责审计/设置写入，其余后台查询与乐观更新用 JdbcTemplate。
 */
@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotAdminRepositoryAdapter implements HotspotAdminPort, HotspotAdminRepository {

    private static final Set<String> JSON_COLUMNS = Set.of(
            "config", "tags", "uses", "cursor", "detail", "media", "raw", "cover",
            "fields", "output", "before", "after", "candidates", "payload", "usage",
            "models", "summary", "attempts", "submissions");

    private final HotspotAuditLogMapper auditMapper;
    private final HotspotSettingMapper settingMapper;
    private final JdbcTemplate jdbc;

    public HotspotAdminRepositoryAdapter(HotspotAuditLogMapper auditMapper,
                                         HotspotSettingMapper settingMapper,
                                         @Qualifier("hotspotDataSource") DataSource dataSource) {
        this.auditMapper = auditMapper;
        this.settingMapper = settingMapper;
        this.jdbc = new JdbcTemplate(dataSource);
    }

    // ---- HotspotAdminPort ----

    @Override
    public void saveAudit(String actor, String action, String subject, String reason,
                          Object before, Object after, String requestId) {
        HotspotAuditLogPO po = new HotspotAuditLogPO();
        po.setActor(actor);
        po.setAction(action);
        po.setSubject(subject);
        po.setReason(reason);
        po.setBefore(before);
        po.setAfter(after);
        po.setRequestId(requestId);
        po.setEventName(action);
        po.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
        auditMapper.insert(po);
    }

    @Override
    public Optional<Object> findSetting(String key) {
        HotspotSettingPO po = settingMapper.selectById(key);
        return po == null ? Optional.empty() : Optional.ofNullable(po.getValue());
    }

    @Override
    public void saveSetting(String key, Object value, String updatedBy) {
        settingMapper.upsert(key, JSON.toJSONString(value), updatedBy);
    }

    // ---- 信源 ----

    @Override
    public List<Source> searchSources(SourceFilter filter) {
        List<Object> args = new ArrayList<>();
        String where = sourceWhere(filter, args);
        args.add(filter.limit());
        args.add(filter.offset());
        return jdbc.query("SELECT * FROM hotspot_source" + where
                        + " ORDER BY updated_at DESC, id ASC LIMIT ? OFFSET ?",
                (rs, rowNum) -> mapSource(rs), args.toArray());
    }

    @Override
    public long countSources(SourceFilter filter) {
        List<Object> args = new ArrayList<>();
        String where = sourceWhere(filter, args);
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM hotspot_source" + where,
                Long.class, args.toArray());
        return count == null ? 0 : count;
    }

    @Override
    public SourceStats sourceStats() {
        return jdbc.queryForObject("""
                SELECT COUNT(*) total,
                       COALESCE(SUM(enabled = 1), 0) enabled,
                       COALESCE(SUM(health = 'degraded'), 0) degraded,
                       COALESCE(SUM(health = 'failing'), 0) failing
                FROM hotspot_source
                """, (rs, rowNum) -> new SourceStats(rs.getLong("total"), rs.getLong("enabled"),
                rs.getLong("degraded"), rs.getLong("failing")));
    }

    @Override
    public List<FetchRun> listFetchRuns(String sourceId, int limit) {
        return jdbc.query("""
                SELECT * FROM scheduler_job_runs WHERE run_kind = 'fetch' AND source_id = ?
                ORDER BY started_at DESC, id DESC LIMIT ?
                """, (rs, rowNum) -> new FetchRun(rs.getLong("id"), rs.getString("source_id"),
                instant(rs.getObject("started_at")), instant(rs.getObject("finished_at")),
                rs.getString("status"), rs.getInt("found_count"), rs.getInt("new_count"),
                rs.getString("error"), parseJson(rs.getString("detail"))), sourceId, limit);
    }

    @Override
    public List<Map<String, Object>> listRecentArticlesBySource(String sourceId, int limit) {
        return camelRows(jdbc.queryForList("""
                SELECT id, title, url, processing_state, grouping_status, discovered_at, published_at
                FROM hotspot_article WHERE source_id = ?
                ORDER BY discovered_at DESC, id ASC LIMIT ?
                """, sourceId, limit));
    }

    @Override
    public long countArticlesBySource(String sourceId) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM hotspot_article WHERE source_id = ?", Long.class, sourceId);
        return count == null ? 0 : count;
    }

    @Override
    public boolean deleteSource(String sourceId) {
        return jdbc.update("DELETE FROM hotspot_source WHERE id = ?", sourceId) > 0;
    }

    @Override
    public boolean updateSource(Source source, Instant expectedUpdatedAt) {
        int rows = jdbc.update("""
                UPDATE hotspot_source SET
                    name = ?, kind = ?, config = ?, tags = ?, owner_entity_id = ?,
                    tier = ?, selection_class = ?, participation_mode = ?, signal_group_id = ?,
                    uses = ?, interval_minutes = ?, site_fulltext = ?, syndicate_fulltext = ?,
                    enabled = ?, next_fetch_at = ?, updated_at = UTC_TIMESTAMP(3)
                WHERE id = ? AND updated_at = ?
                """,
                source.getName(), enumValue(source.getKind()), jsonOrNull(source.getConfig()),
                jsonOrNull(source.getTags() == null ? List.of() : source.getTags()),
                source.getOwnerEntityId(), enumValue(source.getTier()), source.getSelectionClass(),
                enumValue(source.getParticipationMode()), source.getSignalGroupId(),
                jsonOrNull(source.getUses()), source.getIntervalMinutes(), source.isSiteFulltext(),
                source.isSyndicateFulltext(), source.isEnabled(), utc(source.getNextFetchAt()),
                source.getId(), utc(expectedUpdatedAt));
        return rows > 0;
    }

    // ---- 运行与任务 ----

    @Override
    public JobStats jobStats() {
        Map<String, Long> counts = new LinkedHashMap<>();
        jdbc.query("SELECT status, COUNT(*) cnt FROM runtime_work_items WHERE queue IS NOT NULL GROUP BY status",
                rs -> {
                    counts.put(rs.getString("status"), rs.getLong("cnt"));
                });
        return new JobStats(counts.getOrDefault("pending", 0L), counts.getOrDefault("running", 0L),
                counts.getOrDefault("succeeded", 0L), counts.getOrDefault("failed", 0L),
                counts.getOrDefault("dead", 0L));
    }

    @Override
    public List<Job> searchJobs(JobFilter filter) {
        List<Object> args = new ArrayList<>();
        String where = jobWhere(filter, args);
        args.add(filter.limit());
        args.add(filter.offset());
        return jdbc.query("SELECT legacy_id AS id, queue, dedupe_key, payload, priority, status, attempts, max_attempts,"
                        + " available_at, locked_at, locked_by, lease_expires_at, last_error,"
                        + " created_at, updated_at, finished_at FROM runtime_work_items" + where
                        + " ORDER BY legacy_id DESC LIMIT ? OFFSET ?",
                (rs, rowNum) -> mapJob(rs), args.toArray());
    }

    @Override
    public long countJobs(JobFilter filter) {
        List<Object> args = new ArrayList<>();
        String where = jobWhere(filter, args);
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM runtime_work_items" + where,
                Long.class, args.toArray());
        return count == null ? 0 : count;
    }

    @Override
    public Optional<Job> findJobById(long id) {
        List<Job> jobs = jdbc.query("SELECT *, legacy_id AS id FROM runtime_work_items WHERE legacy_id = ?",
                (rs, rowNum) -> mapJob(rs), id);
        return jobs.isEmpty() ? Optional.empty() : Optional.of(jobs.get(0));
    }

    @Override
    public Optional<Job> findJobByDedupe(String queue, String dedupeKey) {
        List<Job> jobs = jdbc.query(
                "SELECT *, legacy_id AS id FROM runtime_work_items WHERE queue = ? AND dedupe_key = ? LIMIT 1",
                (rs, rowNum) -> mapJob(rs), queue, dedupeKey);
        return jobs.isEmpty() ? Optional.empty() : Optional.of(jobs.get(0));
    }

    @Override
    public boolean retryJob(long id) {
        return jdbc.update("""
                UPDATE runtime_work_items SET status = 'pending', state = 'queued', attempts = 0,
                    attempt_count = 0, locked_at = NULL, locked_by = NULL, lease_owner = NULL,
                    lease_expires_at = NULL, lease_until = NULL, finished_at = NULL,
                    terminalized_at = NULL, available_at = UTC_TIMESTAMP(3),
                    next_attempt_at = UTC_TIMESTAMP(3), updated_at = UTC_TIMESTAMP(3)
                WHERE legacy_id = ? AND status IN ('failed', 'dead')
                """, id) > 0;
    }

    @Override
    public List<JobRun> listJobRuns(String job, int limit) {
        if (job == null || job.isBlank()) {
            return jdbc.query("""
                    SELECT * FROM scheduler_job_runs WHERE run_kind = 'job'
                    ORDER BY started_at DESC, id DESC LIMIT ?
                    """, (rs, rowNum) -> mapJobRun(rs), limit);
        }
        return jdbc.query("""
                SELECT * FROM scheduler_job_runs WHERE run_kind = 'job' AND job = ?
                ORDER BY started_at DESC, id DESC LIMIT ?
                """, (rs, rowNum) -> mapJobRun(rs), job, limit);
    }

    @Override
    public List<QueueBacklog> queueBacklog() {
        return jdbc.query("""
                SELECT queue, status, COUNT(*) cnt, MIN(available_at) oldest
                FROM runtime_work_items WHERE queue IS NOT NULL AND status IN ('pending', 'running', 'failed', 'dead')
                GROUP BY queue, status ORDER BY queue, status
                """, (rs, rowNum) -> new QueueBacklog(rs.getString("queue"),
                rs.getString("status"), rs.getLong("cnt"),
                instant(rs.getObject("oldest"))));
    }

    @Override
    public GroupingWaiting groupingWaiting() {
        return jdbc.queryForObject("""
                SELECT COALESCE(SUM(grouping_status = 'pending'), 0) pending,
                       COALESCE(SUM(grouping_status = 'failed'), 0) failed,
                       MIN(CASE WHEN grouping_status IN ('pending', 'failed') THEN discovered_at END) oldest
                FROM hotspot_article
                """, (rs, rowNum) -> new GroupingWaiting(rs.getLong("pending"),
                rs.getLong("failed"), instant(rs.getObject("oldest"))));
    }

    @Override
    public List<LaggingSource> laggingSources(Instant before, int limit) {
        return jdbc.query("""
                SELECT id, name, health, fail_count, last_fetch_at, last_ok_at, last_error
                FROM hotspot_source
                WHERE enabled = 1 AND (health IN ('failing', 'degraded') OR last_ok_at IS NULL
                      OR last_ok_at < ?)
                ORDER BY last_ok_at IS NULL DESC, last_ok_at ASC, fail_count DESC LIMIT ?
                """, (rs, rowNum) -> new LaggingSource(rs.getString("id"), rs.getString("name"),
                rs.getString("health"), rs.getInt("fail_count"),
                instant(rs.getObject("last_fetch_at")), instant(rs.getObject("last_ok_at")),
                rs.getString("last_error")), utc(before), limit);
    }

    @Override
    public CollectionHealth collectionHealth(Instant fetchOkSince) {
        return jdbc.queryForObject("""
                SELECT
                  (SELECT MAX(a.discovered_at) FROM hotspot_article a
                     JOIN hotspot_source s ON s.id = a.source_id
                    WHERE s.participation_mode = 'editorial'
                      AND a.discovered_at > UTC_TIMESTAMP(3) - INTERVAL 1 DAY) AS last_discovered_at,
                  (EXISTS (SELECT 1 FROM scheduler_job_runs f
                             JOIN hotspot_source s ON s.id COLLATE utf8mb4_unicode_ci = f.source_id
                            WHERE f.run_kind = 'fetch' AND s.participation_mode = 'editorial' AND f.status = 'ok'
                              AND f.started_at > ?)
                   OR EXISTS (SELECT 1 FROM hotspot_source s
                               WHERE s.enabled = 1 AND s.participation_mode = 'editorial'
                                 AND s.health = 'ok' AND s.last_ok_at > ?)) AS fetching,
                  EXISTS (SELECT 1 FROM hotspot_source
                           WHERE enabled = 1 AND participation_mode = 'editorial') AS has_editorial,
                  (SELECT COUNT(*) FROM hotspot_source WHERE enabled = 1) AS enabled_sources,
                  (SELECT COUNT(*) FROM hotspot_source
                    WHERE enabled = 1 AND health = 'failing') AS failing_sources
                """, (rs, rowNum) -> new CollectionHealth(
                instant(rs.getObject("last_discovered_at")),
                rs.getBoolean("fetching"),
                rs.getBoolean("has_editorial"),
                rs.getLong("enabled_sources"),
                rs.getLong("failing_sources")), utc(fetchOkSince), utc(fetchOkSince));
    }

    @Override
    public List<CountByKey> receiptIssues() {
        return jdbc.query("""
                SELECT status, COUNT(*) cnt FROM runtime_llm_calls
                WHERE logical_key IS NOT NULL AND status IN ('unknown', 'failed', 'pending')
                GROUP BY status
                """, (rs, rowNum) -> new CountByKey(rs.getString("status"), rs.getLong("cnt")));
    }

    @Override
    public List<CountByKey> deliveryIssues() {
        return jdbc.query("""
                SELECT status, COUNT(*) cnt FROM runtime_outbox
                WHERE projection_kind = 'hotspot_delivery'
                  AND status IN ('unknown', 'failed', 'pending') GROUP BY status
                """, (rs, rowNum) -> new CountByKey(rs.getString("status"), rs.getLong("cnt")));
    }

    @Override
    public List<ErrorGroup> errorGroups(int limit) {
        return jdbc.query("""
                SELECT queue, COALESCE(last_error, '') last_error, COUNT(*) cnt
                FROM runtime_work_items WHERE queue IS NOT NULL AND status IN ('failed', 'dead')
                GROUP BY queue, last_error ORDER BY cnt DESC LIMIT ?
                """, (rs, rowNum) -> new ErrorGroup(rs.getString("queue"),
                rs.getString("last_error"), rs.getLong("cnt")), limit);
    }

    @Override
    public List<IngestEvent> recentIngest(int limit) {
        return jdbc.query("""
                SELECT * FROM hotspot_ingest_event ORDER BY created_at DESC, id DESC LIMIT ?
                """, (rs, rowNum) -> new IngestEvent(rs.getLong("id"), rs.getString("client"),
                rs.getString("kind"), rs.getString("status"), parseJson(rs.getString("summary")),
                rs.getString("error"), instant(rs.getObject("created_at"))), limit);
    }

    @Override
    public List<String> failedArticleIds(String group, int limit) {
        String normalized = group == null ? "" : group.trim().toLowerCase();
        if (normalized.contains("group")) {
            return jdbc.queryForList("""
                    SELECT id FROM hotspot_article WHERE grouping_status = 'failed'
                    ORDER BY updated_at ASC LIMIT ?
                    """, String.class, limit);
        }
        if (normalized.contains("process") || normalized.contains("analy")) {
            return jdbc.queryForList("""
                    SELECT id FROM hotspot_article WHERE processing_state = 'failed'
                    ORDER BY updated_at ASC LIMIT ?
                    """, String.class, limit);
        }
        return jdbc.queryForList("""
                SELECT id FROM hotspot_article
                WHERE processing_state = 'failed' OR grouping_status = 'failed'
                ORDER BY updated_at ASC LIMIT ?
                """, String.class, limit);
    }

    // ---- 内容 ----

    @Override
    public List<ContentRow> searchContent(ContentFilter filter) {
        List<Object> args = new ArrayList<>();
        String where = contentWhere(filter, args);
        args.add(filter.limit());
        args.add(filter.offset());
        return jdbc.query("""
                SELECT a.id, a.title, p.title public_title, a.url, a.source_id, a.discovered_at,
                       a.published_at, a.processing_state, a.processing_error, a.grouping_status,
                       COALESCE(p.visibility, 'public') visibility, COALESCE(p.selected, 0) selected,
                       p.score, COALESCE(p.indexable, 0) indexable, a.updated_at
                FROM hotspot_article a LEFT JOIN hotspot_publication p ON p.article_id = a.id
                """ + where + " ORDER BY a.discovered_at DESC, a.id ASC LIMIT ? OFFSET ?",
                (rs, rowNum) -> mapContent(rs), args.toArray());
    }

    @Override
    public long countContent(ContentFilter filter) {
        List<Object> args = new ArrayList<>();
        String where = contentWhere(filter, args);
        Long count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM hotspot_article a
                LEFT JOIN hotspot_publication p ON p.article_id = a.id
                """ + where, Long.class, args.toArray());
        return count == null ? 0 : count;
    }

    @Override
    public Optional<ContentRow> findContent(String articleId) {
        List<ContentRow> rows = jdbc.query("""
                SELECT a.id, a.title, p.title public_title, a.url, a.source_id, a.discovered_at,
                       a.published_at, a.processing_state, a.processing_error, a.grouping_status,
                       COALESCE(p.visibility, 'public') visibility, COALESCE(p.selected, 0) selected,
                       p.score, COALESCE(p.indexable, 0) indexable, a.updated_at
                FROM hotspot_article a LEFT JOIN hotspot_publication p ON p.article_id = a.id
                WHERE a.id = ?
                """, (rs, rowNum) -> mapContent(rs), articleId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public Map<String, Object> contentChain(String articleId) {
        Map<String, Object> chain = new LinkedHashMap<>();
        chain.put("article", firstCamel("SELECT * FROM hotspot_article WHERE id = ?", articleId));
        chain.put("discoveries", camelRows(jdbc.queryForList(
                "SELECT * FROM hotspot_article_discovery WHERE article_id = ? ORDER BY discovered_at DESC",
                articleId)));
        chain.put("revisions", camelRows(jdbc.queryForList(
                "SELECT * FROM hotspot_article_revision WHERE article_id = ? ORDER BY revision DESC",
                articleId)));
        chain.put("analyses", camelRows(jdbc.queryForList(
                "SELECT * FROM hotspot_analysis WHERE article_id = ? ORDER BY id DESC", articleId)));
        chain.put("publication", firstCamel(
                "SELECT * FROM hotspot_publication WHERE article_id = ?", articleId));
        chain.put("override", firstCamel(
                "SELECT * FROM hotspot_editorial_override WHERE article_id = ?", articleId));
        chain.put("ledger", camelRows(jdbc.queryForList(
                "SELECT * FROM hotspot_selected_ledger WHERE article_id = ? ORDER BY seq DESC LIMIT 20",
                articleId)));
        chain.put("membership", camelRows(jdbc.queryForList("""
                SELECT fa.*, f.public_id fact_public_id, f.story_id, s.public_id story_public_id
                FROM hotspot_fact_article fa
                LEFT JOIN hotspot_fact f ON f.id = fa.fact_id
                LEFT JOIN hotspot_story s ON s.id = f.story_id
                WHERE fa.article_id = ? ORDER BY fa.created_at DESC
                """, articleId)));
        chain.put("decisions", camelRows(jdbc.queryForList("""
                SELECT * FROM hotspot_grouping_decision WHERE article_id = ? ORDER BY id DESC LIMIT 20
                """, articleId)));
        chain.put("deliveries", camelRows(jdbc.queryForList("""
                SELECT * FROM runtime_outbox WHERE projection_kind = 'hotspot_delivery'
                  AND subject_id = ? ORDER BY id DESC LIMIT 20
                """, articleId)));
        chain.put("receipts", camelRows(jdbc.queryForList("""
                SELECT legacy_id AS id, logical_key, service, model_name AS model, purpose, subject,
                       status, error, attempts, cost, currency, created_at, completed_at
                FROM runtime_llm_calls WHERE subject LIKE ? ORDER BY legacy_id DESC LIMIT 20
                """, "%" + articleId + "%")));
        chain.put("history", camelRows(jdbc.queryForList("""
                SELECT *, event_seq AS id FROM runtime_events
                WHERE event_kind = 'audit' AND subject LIKE ? ORDER BY event_seq DESC LIMIT 30
                """, "article:" + articleId + "%")));
        return chain;
    }

    @Override
    public boolean upsertOverride(String articleId, Object fields, String visibility, String reason,
                                  String updatedBy, int expectedVersion, Instant now) {
        String fieldsJson = JSON.toJSONString(fields == null ? Map.of() : fields,
                SerializerFeature.WriteMapNullValue);
        try {
            if (expectedVersion <= 0) {
                int rows = jdbc.update("""
                        INSERT INTO hotspot_editorial_override
                            (article_id, fields, visibility, reason, version, updated_by, updated_at)
                        VALUES (?, ?, ?, ?, 1, ?, ?)
                        ON DUPLICATE KEY UPDATE article_id = article_id
                        """, articleId, fieldsJson, visibility, reason, updatedBy, utc(now));
                return rows > 0;
            }
            int rows = jdbc.update("""
                    UPDATE hotspot_editorial_override SET fields = ?, visibility = ?, reason = ?,
                        version = version + 1, updated_by = ?, updated_at = ?
                    WHERE article_id = ? AND version = ?
                    """, fieldsJson, visibility, reason, updatedBy, utc(now),
                    articleId, expectedVersion);
            return rows > 0;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    @Override
    public void updatePublicationSeo(String articleId, boolean indexable, Instant now) {
        jdbc.update("""
                UPDATE hotspot_publication SET
                    seo_indexed_at = CASE WHEN ? = 1 THEN COALESCE(seo_indexed_at, ?) ELSE NULL END,
                    seo_excluded_at = CASE WHEN ? = 1 THEN NULL ELSE ? END,
                    updated_at = ?
                WHERE article_id = ?
                """, indexable, utc(now), indexable, utc(now), utc(now), articleId);
    }

    @Override
    public Optional<Long> findFactIdByPublicId(String factPublicId) {
        List<Long> ids = jdbc.queryForList(
                "SELECT id FROM hotspot_fact WHERE public_id = ? LIMIT 1", Long.class, factPublicId);
        return ids.isEmpty() ? Optional.empty() : Optional.of(ids.get(0));
    }

    @Override
    public Optional<Long> findStoryIdByPublicId(String publicId) {
        List<Long> ids = jdbc.queryForList(
                "SELECT id FROM hotspot_story WHERE public_id = ? LIMIT 1", Long.class, publicId);
        if (!ids.isEmpty()) {
            return Optional.of(ids.get(0));
        }
        List<Long> aliases = jdbc.queryForList(
                "SELECT story_id FROM hotspot_story_alias WHERE public_id = ? LIMIT 1",
                Long.class, publicId);
        return aliases.isEmpty() ? Optional.empty() : Optional.of(aliases.get(0));
    }

    // ---- 设置、预算与通知 ----

    @Override
    public List<Budget> listBudgets() {
        return jdbc.query("SELECT * FROM feed_budgets WHERE service IS NOT NULL ORDER BY service",
                (rs, rowNum) -> Budget.builder()
                        .service(rs.getString("service"))
                        .perMinute(rs.getInt("per_minute"))
                        .perHour(rs.getInt("per_hour"))
                        .perDay(rs.getInt("per_day"))
                        .note(rs.getString("note"))
                        .updatedAt(instant(rs.getObject("updated_at")))
                        .build());
    }

    @Override
    public List<NotifyTarget> listNotifyTargets() {
        return jdbc.query("""
                SELECT t.`key`, t.purpose, t.kind, t.enabled, t.enabled_at, t.config_ref, t.note,
                       t.updated_at,
                       (SELECT COUNT(*) FROM runtime_outbox d WHERE d.projection_kind = 'hotspot_delivery' AND d.target_key = t.`key`) recent_deliveries,
                       (SELECT MAX(d.created_at) FROM runtime_outbox d WHERE d.projection_kind = 'hotspot_delivery' AND d.target_key = t.`key`) last_delivery_at
                FROM scheduler_delivery_targets t WHERE t.`key` IS NOT NULL ORDER BY t.purpose, t.kind
                """, (rs, rowNum) -> new NotifyTarget(rs.getString("key"),
                rs.getString("purpose"), rs.getString("kind"), rs.getBoolean("enabled"),
                instant(rs.getObject("enabled_at")), rs.getString("config_ref"),
                rs.getString("note"), instant(rs.getObject("updated_at")),
                rs.getLong("recent_deliveries"), instant(rs.getObject("last_delivery_at"))));
    }

    @Override
    public void upsertNotifyTarget(String key, String purpose, String kind, boolean enabled,
                                   Instant enabledAt, String configRef, String note) {
        jdbc.update("""
                INSERT INTO scheduler_delivery_targets
                    (target_id, owner_user_id, target_kind, secret_ref, status,
                     `key`, purpose, kind, enabled, enabled_at, config_ref, note, updated_at)
                VALUES (UUID(), NULL, ?, ?, CASE WHEN ? = 1 THEN 'active' ELSE 'disabled' END,
                        ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(3))
                ON DUPLICATE KEY UPDATE enabled = VALUES(enabled),
                    status = VALUES(status), target_kind = VALUES(target_kind),
                    enabled_at = IF(VALUES(enabled) = 1, VALUES(enabled_at), enabled_at),
                    config_ref = COALESCE(VALUES(config_ref), config_ref),
                    note = COALESCE(VALUES(note), note),
                    updated_at = UTC_TIMESTAMP(3)
                """, kind, configRef, enabled, key, purpose, kind, enabled, utc(enabledAt),
                configRef, note);
    }

    @Override
    public List<ModelUsageRow> modelUsageRows(Instant since) {
        return jdbc.query("""
                SELECT r.model_name AS model, r.purpose, a.status, a.latency_ms, a.`usage`
                FROM runtime_work_items a
                JOIN runtime_llm_calls r ON r.legacy_id = a.receipt_id
                WHERE a.work_class = 'receipt_attempt' AND a.started_at >= ?
                """, (rs, rowNum) -> new ModelUsageRow(rs.getString("model"),
                rs.getString("purpose"), rs.getString("status"),
                (Integer) rs.getObject("latency_ms"), parseJson(rs.getString("usage"))),
                utc(since));
    }

    // ---- 评测 ----

    @Override
    public long insertSelectbenchRun(String label, String split, Integer sampleSize, Long seed,
                                     String promptVersion, Object models, Object summary,
                                     String importedBy) {
        GeneratedKeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO hotspot_selectbench_run
                        (label, `split`, sample_size, seed, prompt_version, models, summary,
                         created_at, imported_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, label);
            ps.setString(2, split);
            ps.setObject(3, sampleSize);
            ps.setObject(4, seed);
            ps.setString(5, promptVersion);
            ps.setString(6, models == null ? null : JSON.toJSONString(models));
            ps.setString(7, summary == null ? null : JSON.toJSONString(summary));
            ps.setObject(8, utc(Instant.now()));
            ps.setString(9, importedBy);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        return key == null ? 0 : key.longValue();
    }

    @Override
    public void insertSelectbenchResults(long runId, List<SelectBenchResult> results) {
        for (SelectBenchResult result : results) {
            jdbc.update("""
                    INSERT INTO hotspot_selectbench_result
                        (run_id, model, case_id, title, stratum, gold, decision, score, relevance,
                         category, reason, receipt_id, error)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON DUPLICATE KEY UPDATE decision = VALUES(decision), score = VALUES(score),
                        relevance = VALUES(relevance), category = VALUES(category),
                        reason = VALUES(reason), receipt_id = VALUES(receipt_id), error = VALUES(error)
                    """, runId, result.model(), result.caseId(), result.title(), result.stratum(),
                    result.gold(), result.decision(), result.score(), result.relevance(),
                    result.category(), result.reason(), result.receiptId(), result.error());
        }
    }

    @Override
    public List<SelectBenchRun> listSelectbenchRuns() {
        return jdbc.query("SELECT * FROM hotspot_selectbench_run ORDER BY id DESC LIMIT 50",
                (rs, rowNum) -> mapSelectbenchRun(rs));
    }

    @Override
    public Optional<SelectBenchRun> findSelectbenchRun(long id) {
        List<SelectBenchRun> runs = jdbc.query(
                "SELECT * FROM hotspot_selectbench_run WHERE id = ?",
                (rs, rowNum) -> mapSelectbenchRun(rs), id);
        return runs.isEmpty() ? Optional.empty() : Optional.of(runs.get(0));
    }

    @Override
    public List<SelectBenchResult> listSelectbenchResults(long runId) {
        return jdbc.query("""
                SELECT * FROM hotspot_selectbench_result WHERE run_id = ? ORDER BY model, case_id
                """, (rs, rowNum) -> new SelectBenchResult(rs.getString("model"),
                rs.getString("case_id"), rs.getString("title"), rs.getString("stratum"),
                rs.getString("gold"), rs.getString("decision"), rs.getBigDecimal("score"),
                rs.getString("relevance"), rs.getString("category"), rs.getString("reason"),
                (Long) rs.getObject("receipt_id"), rs.getString("error")), runId);
    }

    // ---- 反馈 ----

    @Override
    public List<FeedbackRow> searchFeedback(FeedbackFilter filter) {
        List<Object> args = new ArrayList<>();
        String where = feedbackWhere(filter, args);
        args.add(filter.limit());
        args.add(filter.offset());
        return jdbc.query("SELECT * FROM feed_interactions" + where
                        + " ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?",
                (rs, rowNum) -> mapFeedback(rs), args.toArray());
    }

    @Override
    public long countFeedback(FeedbackFilter filter) {
        List<Object> args = new ArrayList<>();
        String where = feedbackWhere(filter, args);
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM feed_interactions" + where,
                Long.class, args.toArray());
        return count == null ? 0 : count;
    }

    @Override
    public Optional<FeedbackRow> findFeedback(long id) {
        List<FeedbackRow> rows = jdbc.query("SELECT * FROM feed_interactions WHERE id = ?",
                (rs, rowNum) -> mapFeedback(rs), id);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public boolean updateFeedback(long id, String status, String kind, String note,
                                  Instant expectedUpdatedAt) {
        return jdbc.update("""
                UPDATE feed_interactions SET status = ?, kind = ?, interaction_kind = ?,
                    note = ?, updated_at = UTC_TIMESTAMP(3)
                WHERE id = ? AND updated_at = ?
                """, status, kind, kind, note, id, utc(expectedUpdatedAt)) > 0;
    }

    @Override
    public void upsertBan(String sourceHash, String reason, String createdBy, Instant expiresAt) {
        jdbc.update("""
                INSERT INTO feed_interaction_restrictions
                    (restriction_id, owner_user_id, restriction_kind, source_hash, reason,
                     created_by, created_at, expires_at)
                VALUES (UUID(), NULL, 'feedback_ban', ?, ?, ?, UTC_TIMESTAMP(3), ?)
                ON DUPLICATE KEY UPDATE reason = VALUES(reason), created_by = VALUES(created_by),
                    expires_at = VALUES(expires_at)
                """, sourceHash, reason, createdBy, utc(expiresAt));
    }

    @Override
    public boolean deleteBan(String sourceHash) {
        return jdbc.update("DELETE FROM feed_interaction_restrictions WHERE source_hash = ?", sourceHash) > 0;
    }

    @Override
    public boolean deleteFeedback(long id) {
        return jdbc.update("DELETE FROM feed_interactions WHERE id = ?", id) > 0;
    }

    @Override
    public List<AuditRow> listAudit(String subjectPrefix, int limit) {
        if (subjectPrefix == null || subjectPrefix.isBlank()) {
            return jdbc.query("SELECT *, event_seq AS id FROM runtime_events WHERE event_kind = 'audit' ORDER BY event_seq DESC LIMIT ?",
                    (rs, rowNum) -> mapAudit(rs), limit);
        }
        return jdbc.query("""
                SELECT *, event_seq AS id FROM runtime_events
                WHERE event_kind = 'audit' AND subject LIKE ? ORDER BY event_seq DESC LIMIT ?
                """, (rs, rowNum) -> mapAudit(rs), subjectPrefix + "%", limit);
    }

    // ---- SQL 条件与映射 ----

    private String sourceWhere(SourceFilter filter, List<Object> args) {
        StringBuilder sql = new StringBuilder(" WHERE 1=1");
        if (filter.q() != null && !filter.q().isBlank()) {
            sql.append(" AND (id LIKE ? OR name LIKE ?)");
            String like = "%" + filter.q().trim() + "%";
            args.add(like);
            args.add(like);
        }
        if (filter.kind() != null && !filter.kind().isBlank()) {
            sql.append(" AND kind = ?");
            args.add(filter.kind());
        }
        if (filter.health() != null && !filter.health().isBlank()) {
            sql.append(" AND health = ?");
            args.add(filter.health());
        }
        if (filter.tier() != null && !filter.tier().isBlank()) {
            sql.append(" AND tier = ?");
            args.add(filter.tier());
        }
        if (filter.participationMode() != null && !filter.participationMode().isBlank()) {
            sql.append(" AND participation_mode = ?");
            args.add(filter.participationMode());
        }
        if (filter.enabled() != null) {
            sql.append(" AND enabled = ?");
            args.add(filter.enabled());
        }
        return sql.toString();
    }

    private String jobWhere(JobFilter filter, List<Object> args) {
        StringBuilder sql = new StringBuilder(" WHERE queue IS NOT NULL");
        if (filter.queue() != null && !filter.queue().isBlank()) {
            sql.append(" AND queue = ?");
            args.add(filter.queue());
        }
        if (filter.status() != null && !filter.status().isBlank()) {
            sql.append(" AND status = ?");
            args.add(filter.status());
        }
        return sql.toString();
    }

    private String contentWhere(ContentFilter filter, List<Object> args) {
        StringBuilder sql = new StringBuilder(" WHERE 1=1");
        if (filter.q() != null && !filter.q().isBlank()) {
            sql.append(" AND (a.id LIKE ? OR a.title LIKE ? OR a.url LIKE ? OR p.title LIKE ?)");
            String like = "%" + filter.q().trim() + "%";
            args.add(like);
            args.add(like);
            args.add(like);
            args.add(like);
        }
        if (filter.state() != null && !filter.state().isBlank()) {
            sql.append(" AND a.processing_state = ?");
            args.add(filter.state());
        }
        if (filter.selected() != null) {
            sql.append(" AND p.selected = ?");
            args.add(filter.selected());
        }
        if (filter.visibility() != null && !filter.visibility().isBlank()) {
            sql.append(" AND p.visibility = ?");
            args.add(filter.visibility());
        }
        return sql.toString();
    }

    private String feedbackWhere(FeedbackFilter filter, List<Object> args) {
        StringBuilder sql = new StringBuilder(" WHERE source_hash IS NOT NULL");
        if (filter.status() != null && !filter.status().isBlank()) {
            sql.append(" AND status = ?");
            args.add(filter.status());
        }
        if (filter.kind() != null && !filter.kind().isBlank()) {
            sql.append(" AND kind = ?");
            args.add(filter.kind());
        }
        if (filter.q() != null && !filter.q().isBlank()) {
            sql.append(" AND (content LIKE ? OR email LIKE ? OR page_url LIKE ?)");
            String like = "%" + filter.q().trim() + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        return sql.toString();
    }

    private Source mapSource(ResultSet rs) throws SQLException {
        return Source.builder()
                .id(rs.getString("id"))
                .name(rs.getString("name"))
                .kind(parseEnum(SourceKind.class, rs.getString("kind")))
                .config(parseJson(rs.getString("config")))
                .tags(parseJson(rs.getString("tags")))
                .ownerEntityId(rs.getString("owner_entity_id"))
                .tier(parseEnum(Tier.class, rs.getString("tier")))
                .selectionClass(rs.getString("selection_class"))
                .participationMode(parseEnum(ParticipationMode.class, rs.getString("participation_mode")))
                .signalGroupId(rs.getString("signal_group_id"))
                .uses(parseJson(rs.getString("uses")))
                .intervalMinutes(rs.getInt("interval_minutes"))
                .siteFulltext(rs.getBoolean("site_fulltext"))
                .syndicateFulltext(rs.getBoolean("syndicate_fulltext"))
                .enabled(rs.getBoolean("enabled"))
                .health(parseEnum(SourceHealth.class, rs.getString("health")))
                .failCount(rs.getInt("fail_count"))
                .lastFetchAt(instant(rs.getObject("last_fetch_at")))
                .lastOkAt(instant(rs.getObject("last_ok_at")))
                .lastError(rs.getString("last_error"))
                .cursor(parseJson(rs.getString("cursor")))
                .nextFetchAt(instant(rs.getObject("next_fetch_at")))
                .iconUrl(rs.getString("icon_url"))
                .iconCheckedAt(instant(rs.getObject("icon_checked_at")))
                .createdAt(instant(rs.getObject("created_at")))
                .updatedAt(instant(rs.getObject("updated_at")))
                .build();
    }

    private Job mapJob(ResultSet rs) throws SQLException {
        return Job.builder()
                .id(rs.getLong("id"))
                .queue(rs.getString("queue"))
                .dedupeKey(rs.getString("dedupe_key"))
                .payload(parseJson(rs.getString("payload")))
                .priority(rs.getInt("priority"))
                .status(parseEnum(JobStatus.class, rs.getString("status")))
                .attempts(rs.getInt("attempts"))
                .maxAttempts(rs.getInt("max_attempts"))
                .availableAt(instant(rs.getObject("available_at")))
                .lockedAt(instant(rs.getObject("locked_at")))
                .lockedBy(rs.getString("locked_by"))
                .leaseExpiresAt(instant(rs.getObject("lease_expires_at")))
                .lastError(rs.getString("last_error"))
                .createdAt(instant(rs.getObject("created_at")))
                .updatedAt(instant(rs.getObject("updated_at")))
                .finishedAt(instant(rs.getObject("finished_at")))
                .build();
    }

    private JobRun mapJobRun(ResultSet rs) throws SQLException {
        return new JobRun(rs.getLong("id"), rs.getString("job"),
                instant(rs.getObject("started_at")), instant(rs.getObject("finished_at")),
                rs.getString("status"), parseJson(rs.getString("detail")), rs.getString("error"));
    }

    private ContentRow mapContent(ResultSet rs) throws SQLException {
        return new ContentRow(rs.getString("id"), rs.getString("title"),
                rs.getString("public_title"), rs.getString("url"), rs.getString("source_id"),
                instant(rs.getObject("discovered_at")), instant(rs.getObject("published_at")),
                rs.getString("processing_state"), rs.getString("processing_error"),
                rs.getString("grouping_status"), rs.getString("visibility"),
                rs.getBoolean("selected"), rs.getBigDecimal("score"),
                rs.getBoolean("indexable"), instant(rs.getObject("updated_at")));
    }

    private SelectBenchRun mapSelectbenchRun(ResultSet rs) throws SQLException {
        return new SelectBenchRun(rs.getLong("id"), rs.getString("label"),
                rs.getString("split"), (Integer) rs.getObject("sample_size"),
                (Long) rs.getObject("seed"), rs.getString("prompt_version"),
                parseJson(rs.getString("models")), parseJson(rs.getString("summary")),
                instant(rs.getObject("created_at")), rs.getString("imported_by"));
    }

    private FeedbackRow mapFeedback(ResultSet rs) throws SQLException {
        return new FeedbackRow(rs.getLong("id"), rs.getString("content"), rs.getString("email"),
                rs.getString("page_url"), rs.getString("surface_id"), rs.getString("kind"),
                rs.getString("idea"), rs.getString("screenshot_key"), rs.getString("source_hash"),
                rs.getString("status"), rs.getString("note"),
                instant(rs.getObject("created_at")), instant(rs.getObject("updated_at")));
    }

    private AuditRow mapAudit(ResultSet rs) throws SQLException {
        return new AuditRow(rs.getLong("id"), rs.getString("actor"), rs.getString("action"),
                rs.getString("subject"), rs.getString("reason"), parseJson(rs.getString("before")),
                parseJson(rs.getString("after")), rs.getString("request_id"),
                instant(rs.getObject("created_at")));
    }

    private Map<String, Object> firstCamel(String sql, Object arg) {
        List<Map<String, Object>> rows = jdbc.queryForList(sql, arg);
        return rows.isEmpty() ? null : camel(rows.get(0));
    }

    private List<Map<String, Object>> camelRows(List<Map<String, Object>> rows) {
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            out.add(camel(row));
        }
        return out;
    }

    private Map<String, Object> camel(Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            String column = entry.getKey();
            Object value = entry.getValue();
            if (value instanceof String text && JSON_COLUMNS.contains(column)) {
                value = parseJson(text);
            }
            out.put(toCamel(column), value);
        }
        return out;
    }

    private static String toCamel(String column) {
        StringBuilder out = new StringBuilder(column.length());
        boolean upper = false;
        for (char c : column.toCharArray()) {
            if (c == '_') {
                upper = true;
            } else if (upper) {
                out.append(Character.toUpperCase(c));
                upper = false;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static Object parseJson(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return JSON.parse(text);
        } catch (RuntimeException e) {
            return text;
        }
    }

    private static String jsonOrNull(Object value) {
        return value == null ? null : JSON.toJSONString(value);
    }

    private static String enumValue(Enum<?> value) {
        if (value == null) {
            return null;
        }
        if (value instanceof HotspotWireEnum wire) {
            return wire.value();
        }
        return value.name();
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        if (HotspotWireEnum.class.isAssignableFrom(type)) {
            for (E constant : type.getEnumConstants()) {
                if (value.equalsIgnoreCase(((HotspotWireEnum) constant).value())) {
                    return constant;
                }
            }
        }
        try {
            return Enum.valueOf(type, value.toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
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
