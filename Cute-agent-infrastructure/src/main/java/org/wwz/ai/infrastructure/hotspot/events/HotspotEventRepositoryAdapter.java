package org.wwz.ai.infrastructure.hotspot.events;

import com.alibaba.fastjson.JSON;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository;
import org.wwz.ai.domain.hotspot.model.Story;
import org.wwz.ai.domain.hotspot.reports.HotspotReportItem;
import org.wwz.ai.types.hotspot.enums.FactRole;
import org.wwz.ai.types.hotspot.enums.ParticipationMode;
import org.wwz.ai.types.hotspot.enums.SourceKind;
import org.wwz.ai.types.hotspot.enums.StoryOrigin;
import org.wwz.ai.types.hotspot.enums.Tier;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotEventRepositoryAdapter implements HotspotEventRepository {

    private final JdbcTemplate jdbc;

    public HotspotEventRepositoryAdapter(@Qualifier("hotspotDataSource") DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @Override
    public void saveEmbedding(String kind, String refId, String model, String textHash,
                              byte[] vecI8, Instant createdAt) {
        jdbc.update("""
                INSERT INTO hotspot_embedding (kind, ref_id, model, text_hash, vec_i8, created_at)
                VALUES (?,?,?,?,?,?)
                ON DUPLICATE KEY UPDATE text_hash=VALUES(text_hash), vec_i8=VALUES(vec_i8),
                    created_at=VALUES(created_at)
                """, kind, refId, model, textHash, vecI8, utc(createdAt));
    }

    @Override
    public Optional<byte[]> findEmbedding(String kind, String refId, String model) {
        var rows = jdbc.query("SELECT vec_i8 FROM hotspot_embedding WHERE kind=? AND ref_id=? AND model=?",
                (rs, rowNum) -> rs.getBytes("vec_i8"), kind, refId, model);
        return rows.isEmpty() ? Optional.empty() : Optional.ofNullable(rows.get(0));
    }

    @Override
    public List<EmbeddingRecord> listEmbeddingsSince(String kind, Instant since) {
        return jdbc.query("""
                SELECT kind, ref_id, model, text_hash, vec_i8, created_at
                FROM hotspot_embedding WHERE kind=? AND created_at>=? ORDER BY created_at DESC
                """, (rs, rowNum) -> new EmbeddingRecord(rs.getString("kind"), rs.getString("ref_id"),
                rs.getString("model"), rs.getString("text_hash"), rs.getBytes("vec_i8"),
                instant(rs.getObject("created_at"))), kind, utc(since));
    }

    @Override
    public List<FactRecord> listFactsSince(Instant since) {
        return jdbc.query("""
                SELECT id, public_id, story_id, title, subject, action, object, conditions,
                       occurred_at, manual, created_at, updated_at
                FROM hotspot_fact WHERE created_at>=? OR updated_at>=? ORDER BY id
                """, (rs, rowNum) -> mapFact(rs), utc(since), utc(since));
    }

    @Override
    public Optional<FactRecord> findFact(long factId) {
        var rows = jdbc.query("""
                SELECT id, public_id, story_id, title, subject, action, object, conditions,
                       occurred_at, manual, created_at, updated_at
                FROM hotspot_fact WHERE id=?
                """, (rs, rowNum) -> mapFact(rs), factId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public long insertFact(FactRecord fact) {
        return insertAndReturnId("""
                INSERT INTO hotspot_fact
                    (public_id, story_id, title, subject, action, object, conditions, occurred_at, manual, created_at, updated_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?)
                """, fact.publicId(), fact.storyId(), fact.title(), fact.subject(), fact.action(),
                fact.object(), fact.conditions(), utc(fact.occurredAt()), fact.manual(),
                utc(fact.createdAt() == null ? Instant.now() : fact.createdAt()),
                utc(fact.updatedAt() == null ? Instant.now() : fact.updatedAt()));
    }

    @Override
    public void updateFact(FactRecord fact) {
        jdbc.update("""
                UPDATE hotspot_fact SET story_id=?, title=?, subject=?, action=?, object=?,
                    conditions=?, occurred_at=?, manual=?, updated_at=? WHERE id=?
                """, fact.storyId(), fact.title(), fact.subject(), fact.action(), fact.object(),
                fact.conditions(), utc(fact.occurredAt()), fact.manual(),
                utc(Instant.now()), fact.id());
    }

    @Override
    public List<FactArticleRecord> listFactArticlesForFacts(List<Long> factIds) {
        if (factIds == null || factIds.isEmpty()) {
            return List.of();
        }
        String marks = String.join(",", factIds.stream().map(id -> "?").toList());
        List<Object> args = new ArrayList<>(factIds);
        return jdbc.query("""
                SELECT fact_id, article_id, role, evidence, manual, created_at
                FROM hotspot_fact_article WHERE fact_id IN (%s) ORDER BY fact_id, article_id
                """.formatted(marks), (rs, rowNum) -> mapFactArticle(rs), args.toArray());
    }

    @Override
    public List<FactArticleRecord> listFactArticlesByArticle(String articleId) {
        return jdbc.query("""
                SELECT fact_id, article_id, role, evidence, manual, created_at
                FROM hotspot_fact_article WHERE article_id=? ORDER BY manual DESC, created_at
                """, (rs, rowNum) -> mapFactArticle(rs), articleId);
    }

    @Override
    public List<Long> listFactIdsByStory(long storyId) {
        return jdbc.query("SELECT id FROM hotspot_fact WHERE story_id=? ORDER BY id",
                (rs, rowNum) -> rs.getLong(1), storyId);
    }

    @Override
    public Optional<FactArticleRecord> findManualMembership(String articleId) {
        var rows = jdbc.query("""
                SELECT fact_id, article_id, role, evidence, manual, created_at
                FROM hotspot_fact_article WHERE article_id=? AND manual=1 ORDER BY created_at LIMIT 1
                """, (rs, rowNum) -> mapFactArticle(rs), articleId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public void insertFactArticle(FactArticleRecord membership) {
        jdbc.update("""
                INSERT INTO hotspot_fact_article (fact_id, article_id, role, evidence, manual, created_at)
                VALUES (?,?,?,?,?,?)
                ON DUPLICATE KEY UPDATE role=VALUES(role), evidence=VALUES(evidence), manual=VALUES(manual)
                """, membership.factId(), membership.articleId(), membership.role(),
                jsonOrNull(membership.evidence()), membership.manual(),
                utc(membership.createdAt() == null ? Instant.now() : membership.createdAt()));
    }

    @Override
    public void deleteAutomaticMembership(String articleId) {
        jdbc.update("DELETE FROM hotspot_fact_article WHERE article_id=? AND manual=0", articleId);
    }

    @Override
    public void deleteFactArticle(long factId, String articleId) {
        jdbc.update("DELETE FROM hotspot_fact_article WHERE fact_id=? AND article_id=?", factId, articleId);
    }

    @Override
    public Optional<Story> findStoryById(long storyId) {
        var rows = jdbc.query("SELECT * FROM hotspot_story WHERE id=?", (rs, rowNum) -> mapStory(rs), storyId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public Optional<Story> findStoryByPublicId(String publicId) {
        var rows = jdbc.query("SELECT * FROM hotspot_story WHERE public_id=?", (rs, rowNum) -> mapStory(rs), publicId);
        if (!rows.isEmpty()) {
            return Optional.of(rows.get(0));
        }
        var aliases = jdbc.query("SELECT story_id FROM hotspot_story_alias WHERE public_id=?",
                (rs, rowNum) -> rs.getLong(1), publicId);
        return aliases.isEmpty() ? Optional.empty() : findStoryById(aliases.get(0));
    }

    @Override
    public Optional<Story> findStoryByFactId(long factId) {
        var rows = jdbc.query("""
                SELECT s.* FROM hotspot_story s JOIN hotspot_fact f ON f.story_id=s.id WHERE f.id=?
                """, (rs, rowNum) -> mapStory(rs), factId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public List<Story> listActiveStories() {
        return jdbc.query("SELECT * FROM hotspot_story WHERE merged_into IS NULL ORDER BY latest_at DESC",
                (rs, rowNum) -> mapStory(rs));
    }

    @Override
    public List<HotspotReportItem> listStoryReports(long storyId) {
        return jdbc.query("""
                SELECT p.article_id, p.title, p.summary, p.url, p.category, p.tags, p.score,
                       p.selected, p.eligible, p.backfill, p.timeline_at, p.published_at,
                       p.source_id, s.name AS source_name, s.kind AS source_kind, s.tier AS source_tier,
                       s.participation_mode, p.first_party,
                       f.id AS fact_id, f.public_id AS fact_public_id, f.title AS fact_title,
                       f.conditions AS fact_conditions, fa.role AS fact_role,
                       st.id AS story_id, st.public_id AS story_public_id, st.title AS story_title
                FROM hotspot_publication p
                JOIN hotspot_source s ON s.id = p.source_id
                LEFT JOIN hotspot_fact f ON f.id = p.fact_id
                LEFT JOIN hotspot_fact_article fa ON fa.fact_id = f.id AND fa.article_id = p.article_id
                LEFT JOIN hotspot_story st ON st.id = COALESCE(f.story_id, p.story_id)
                WHERE COALESCE(f.story_id, p.story_id) = ?
                  AND p.visibility = 'public' AND p.eligible = 1 AND p.backfill = 0
                ORDER BY p.timeline_at, p.article_id
                """, (rs, rowNum) -> mapReportItem(rs), storyId);
    }

    @Override
    public List<StoryRef> listStoryRefsByArticles(List<String> articleIds) {
        if (articleIds == null || articleIds.isEmpty()) {
            return List.of();
        }
        String marks = String.join(",", articleIds.stream().map(id -> "?").toList());
        List<Object> args = new ArrayList<>(articleIds);
        return jdbc.query("""
                SELECT p.article_id, f.public_id AS fact_public_id,
                       COALESCE((SELECT st.id FROM hotspot_story st
                           WHERE st.id = f.story_id AND st.merged_into IS NULL), f.story_id) AS story_id
                FROM hotspot_publication p
                LEFT JOIN hotspot_fact f ON f.id = p.fact_id
                WHERE p.article_id IN (%s)
                """.formatted(marks), (rs, rowNum) -> new StoryRef(rs.getString("article_id"),
                rs.getString("fact_public_id"), (Long) rs.getObject("story_id")), args.toArray());
    }

    @Override
    public long insertStory(Story story) {
        return insertAndReturnId("""
                INSERT INTO hotspot_story
                    (public_id, title, first_report_at, latest_at, digest, digest_updated_at,
                     digest_version, summary, merged_into, version, origin, created_at, updated_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, story.getPublicId(), story.getTitle(), utc(story.getFirstReportAt()),
                utc(story.getLatestAt() == null ? Instant.now() : story.getLatestAt()),
                story.getDigest(), utc(story.getDigestUpdatedAt()), story.getDigestVersion(),
                story.getSummary(), story.getMergedInto(), story.getVersion(),
                value(story.getOrigin() == null ? StoryOrigin.MODEL : story.getOrigin()),
                utc(story.getCreatedAt() == null ? Instant.now() : story.getCreatedAt()),
                utc(story.getUpdatedAt() == null ? Instant.now() : story.getUpdatedAt()));
    }

    @Override
    public void updateStory(Story story) {
        jdbc.update("""
                UPDATE hotspot_story SET title=?, first_report_at=?, latest_at=?, digest=?,
                    digest_updated_at=?, digest_version=?, summary=?, merged_into=?, version=?,
                    origin=?, updated_at=? WHERE id=?
                """, story.getTitle(), utc(story.getFirstReportAt()), utc(story.getLatestAt()),
                story.getDigest(), utc(story.getDigestUpdatedAt()), story.getDigestVersion(),
                story.getSummary(), story.getMergedInto(), story.getVersion(),
                value(story.getOrigin()), utc(Instant.now()), story.getId());
    }

    @Override
    public void mergeStory(long oldStoryId, long newStoryId, String reason) {
        if (oldStoryId == newStoryId) {
            return;
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, public_id, merged_into FROM hotspot_story WHERE id IN (?,?)", oldStoryId, newStoryId);
        Map<String, Object> from = rows.stream()
                .filter(row -> ((Number) row.get("id")).longValue() == oldStoryId).findFirst().orElse(null);
        Map<String, Object> into = rows.stream()
                .filter(row -> ((Number) row.get("id")).longValue() == newStoryId).findFirst().orElse(null);
        if (from == null || into == null || from.get("merged_into") != null || into.get("merged_into") != null) {
            return;
        }
        String fromPublicId = String.valueOf(from.get("public_id"));
        List<String> flattened = jdbc.query(
                "SELECT public_id FROM hotspot_story WHERE merged_into=?", (rs, rowNum) -> rs.getString(1), oldStoryId);
        jdbc.update("UPDATE hotspot_fact SET story_id=?, updated_at=NOW(3) WHERE story_id=?",
                newStoryId, oldStoryId);
        jdbc.update("""
                INSERT INTO hotspot_story_signal
                    (story_id, article_id, participant_key, source_id, kind, observed_at)
                SELECT ?, article_id, participant_key, source_id, kind, observed_at
                FROM hotspot_story_signal WHERE story_id = ?
                ON DUPLICATE KEY UPDATE participant_key = VALUES(participant_key)
                """, newStoryId, oldStoryId);
        jdbc.update("DELETE FROM hotspot_story_signal WHERE story_id=?", oldStoryId);
        jdbc.update("UPDATE hotspot_story SET merged_into=?, version=version+1, updated_at=NOW(3) WHERE id=?",
                newStoryId, oldStoryId);
        jdbc.update("UPDATE hotspot_story SET merged_into=?, updated_at=NOW(3) WHERE merged_into=?",
                newStoryId, oldStoryId);
        jdbc.update("""
                UPDATE hotspot_story s
                JOIN hotspot_story f ON f.id = ?
                SET s.latest_at = GREATEST(s.latest_at, f.latest_at),
                    s.first_report_at = LEAST(COALESCE(s.first_report_at, f.first_report_at), f.first_report_at),
                    s.version = s.version + 1,
                    s.updated_at = NOW(3)
                WHERE s.id = ?
                """, oldStoryId, newStoryId);
        jdbc.update("UPDATE hotspot_story_alias SET story_id=? WHERE story_id=?", newStoryId, oldStoryId);
        jdbc.update("""
                INSERT INTO hotspot_story_alias (public_id, story_id, created_at)
                VALUES (?,?,NOW(3)) ON DUPLICATE KEY UPDATE story_id=VALUES(story_id)
                """, fromPublicId, newStoryId);
        for (String publicId : flattened) {
            jdbc.update("""
                    INSERT INTO hotspot_story_alias (public_id, story_id, created_at)
                    VALUES (?,?,NOW(3)) ON DUPLICATE KEY UPDATE story_id=VALUES(story_id)
                    """, publicId, newStoryId);
        }
        jdbc.update("UPDATE hotspot_publication SET story_id=?, updated_at=NOW(3) WHERE story_id=?",
                newStoryId, oldStoryId);
        jdbc.update("UPDATE hotspot_grouping_decision SET story_id=? WHERE story_id=?",
                newStoryId, oldStoryId);
    }

    @Override
    public void saveStoryAlias(String publicId, long storyId) {
        jdbc.update("""
                INSERT INTO hotspot_story_alias (public_id, story_id, created_at)
                VALUES (?,?,NOW(3)) ON DUPLICATE KEY UPDATE story_id=VALUES(story_id)
                """, publicId, storyId);
    }

    @Override
    public boolean mergeFactInto(long fromFactId, long intoFactId, String reason) {
        if (fromFactId == intoFactId) {
            return false;
        }
        List<Map<String, Object>> facts = jdbc.queryForList(
                "SELECT id, story_id FROM hotspot_fact WHERE id IN (?,?)", fromFactId, intoFactId);
        Map<String, Object> from = facts.stream()
                .filter(row -> ((Number) row.get("id")).longValue() == fromFactId).findFirst().orElse(null);
        Map<String, Object> into = facts.stream()
                .filter(row -> ((Number) row.get("id")).longValue() == intoFactId).findFirst().orElse(null);
        Long fromStory = from == null || from.get("story_id") == null
                ? null : ((Number) from.get("story_id")).longValue();
        Long intoStory = into == null || into.get("story_id") == null
                ? null : ((Number) into.get("story_id")).longValue();
        if (facts.size() < 2 || intoStory == null) {
            return false;
        }
        Integer placed = jdbc.queryForObject(
                "SELECT COUNT(*) FROM hotspot_fact_article WHERE fact_id=? AND manual=1",
                Integer.class, fromFactId);
        if (placed != null && placed > 0) {
            return false;
        }
        List<Map<String, Object>> members = jdbc.queryForList(
                "SELECT article_id, role, evidence, created_at FROM hotspot_fact_article WHERE fact_id=?",
                fromFactId);
        if (members.isEmpty()) {
            return false;
        }
        Integer primaryCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM hotspot_fact_article WHERE fact_id=? AND role='primary'",
                Integer.class, intoFactId);
        boolean intoHasPrimary = primaryCount != null && primaryCount > 0;
        List<String> movedIds = new ArrayList<>();
        for (Map<String, Object> member : members) {
            String articleId = String.valueOf(member.get("article_id"));
            String role = String.valueOf(member.get("role"));
            movedIds.add(articleId);
            List<Map<String, Object>> existing = jdbc.queryForList(
                    "SELECT role FROM hotspot_fact_article WHERE fact_id=? AND article_id=?",
                    intoFactId, articleId);
            if (existing.isEmpty()) {
                String newRole = "primary".equalsIgnoreCase(role) && intoHasPrimary ? "report" : role;
                jdbc.update("""
                        INSERT INTO hotspot_fact_article
                            (fact_id, article_id, role, evidence, manual, created_at)
                        VALUES (?,?,?,?,0,?)
                        """, intoFactId, articleId, newRole, member.get("evidence"), member.get("created_at"));
                if ("primary".equalsIgnoreCase(newRole)) {
                    intoHasPrimary = true;
                }
            } else if ("mention".equalsIgnoreCase(String.valueOf(existing.get(0).get("role")))
                    && !"mention".equalsIgnoreCase(role)) {
                jdbc.update("""
                        UPDATE hotspot_fact_article
                        SET role=?, evidence=COALESCE(evidence, ?)
                        WHERE fact_id=? AND article_id=?
                        """, role, member.get("evidence"), intoFactId, articleId);
            }
        }
        jdbc.update("DELETE FROM hotspot_fact_article WHERE fact_id=?", fromFactId);
        for (String articleId : movedIds) {
            jdbc.update("""
                    UPDATE hotspot_grouping_decision d
                    JOIN (SELECT id FROM hotspot_grouping_decision
                          WHERE article_id=? AND verdict <> 'kept' ORDER BY id DESC LIMIT 1) latest
                      ON latest.id = d.id
                    SET d.fact_id=?, d.story_id=?
                    WHERE d.fact_id=?
                    """, articleId, intoFactId, intoStory, fromFactId);
        }
        jdbc.update("""
                UPDATE hotspot_grouping_decision d
                JOIN (SELECT article_id, MAX(id) AS id FROM hotspot_grouping_decision
                      WHERE verdict IN ('signal','signal-native') GROUP BY article_id) latest
                  ON latest.id = d.id
                SET d.fact_id=?, d.story_id=?
                WHERE d.fact_id=?
                  AND NOT EXISTS (SELECT 1 FROM hotspot_fact_article m
                                  WHERE m.article_id = d.article_id AND m.manual = 1)
                """, intoFactId, intoStory, fromFactId);
        if (fromStory != null && !fromStory.equals(intoStory)) {
            jdbc.update("""
                    INSERT INTO hotspot_story_signal
                        (story_id, article_id, participant_key, source_id, kind, observed_at)
                    SELECT ?, article_id, participant_key, source_id, kind, observed_at
                    FROM hotspot_story_signal WHERE story_id=?
                    ON DUPLICATE KEY UPDATE participant_key = VALUES(participant_key)
                    """, intoStory, fromStory);
            jdbc.update("DELETE FROM hotspot_story_signal WHERE story_id=?", fromStory);
            jdbc.update("""
                    UPDATE hotspot_story s
                    LEFT JOIN (SELECT MIN(observed_at) AS mn, MAX(observed_at) AS mx
                               FROM hotspot_story_signal WHERE story_id=?) sig ON 1=1
                    SET s.latest_at = GREATEST(s.latest_at, COALESCE(sig.mx, s.latest_at)),
                        s.first_report_at = LEAST(COALESCE(s.first_report_at, sig.mn),
                                                  COALESCE(sig.mn, s.first_report_at)),
                        s.updated_at = NOW(3)
                    WHERE s.id=?
                    """, intoStory, intoStory);
            Integer left = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM hotspot_fact f
                    JOIN hotspot_fact_article fa ON fa.fact_id = f.id
                    WHERE f.story_id=? AND fa.role IN ('primary','report')
                    """, Integer.class, fromStory);
            if (left != null && left > 0) {
                jdbc.update("UPDATE hotspot_fact SET story_id=?, updated_at=NOW(3) WHERE id=?",
                        intoStory, fromFactId);
            } else {
                mergeStory(fromStory, intoStory, reason);
            }
        }
        for (String articleId : movedIds) {
            jdbc.update("""
                    UPDATE hotspot_publication
                    SET fact_id=?, story_id=?, updated_at=NOW(3)
                    WHERE article_id=?
                    """, intoFactId, intoStory, articleId);
        }
        return true;
    }

    @Override
    public void saveStoryLink(long storyId, long otherId, String relation) {
        jdbc.update("""
                INSERT INTO hotspot_story_link (story_id, other_id, relation, created_at)
                VALUES (?,?,?,NOW(3)) ON DUPLICATE KEY UPDATE relation=VALUES(relation)
                """, storyId, otherId, relation);
    }

    @Override
    public List<StoryLinkRecord> listStoryLinks(long storyId) {
        return jdbc.query("SELECT story_id, other_id, relation FROM hotspot_story_link WHERE story_id=? ORDER BY other_id",
                (rs, rowNum) -> new StoryLinkRecord(rs.getLong("story_id"), rs.getLong("other_id"),
                        rs.getString("relation")), storyId);
    }

    @Override
    public void clearStoryLinks(String relation) {
        jdbc.update("DELETE FROM hotspot_story_link WHERE relation=?", relation);
    }

    @Override
    public List<BridgeDecisionRecord> listBridgeDecisions(Instant since) {
        return jdbc.query("""
                SELECT article_id, fact_id, story_id, verdict, candidates, created_at
                FROM hotspot_grouping_decision
                WHERE created_at >= ? AND verdict NOT IN ('roundup', 'skipped')
                ORDER BY id
                """, (rs, rowNum) -> new BridgeDecisionRecord(rs.getString("article_id"),
                (Long) rs.getObject("fact_id"), (Long) rs.getObject("story_id"),
                rs.getString("verdict"), parseJson(rs.getString("candidates")),
                instant(rs.getObject("created_at"))), utc(since));
    }

    @Override
    public Optional<GroupingOverrideRecord> findGroupingOverride(String articleId) {
        var rows = jdbc.query("""
                SELECT article_id, mode, reason, actor, created_at FROM hotspot_grouping_override WHERE article_id=?
                """, (rs, rowNum) -> new GroupingOverrideRecord(rs.getString("article_id"),
                rs.getString("mode"), rs.getString("reason"), rs.getString("actor"),
                instant(rs.getObject("created_at"))), articleId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public void saveGroupingDecision(GroupingDecisionRecord decision) {
        jdbc.update("""
                INSERT INTO hotspot_grouping_decision
                    (article_id, fact_id, story_id, verdict, candidates, receipt_id, created_at)
                VALUES (?,?,?,?,?,?,?)
                """, decision.articleId(), decision.factId(), decision.storyId(), decision.verdict(),
                jsonOrNull(decision.candidates()), decision.receiptId(),
                utc(decision.createdAt() == null ? Instant.now() : decision.createdAt()));
    }

    @Override
    public List<Long> listDecisionStoryIds(String articleId) {
        return jdbc.query("""
                SELECT DISTINCT story_id FROM hotspot_grouping_decision
                WHERE article_id=? AND story_id IS NOT NULL ORDER BY story_id
                """, (rs, rowNum) -> rs.getLong(1), articleId);
    }

    @Override
    public int countStoryEvidence(long storyId) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(DISTINCT fa.article_id)
                FROM hotspot_fact f
                JOIN hotspot_fact_article fa ON fa.fact_id = f.id
                LEFT JOIN hotspot_publication p ON p.article_id = fa.article_id
                LEFT JOIN hotspot_source s ON s.id = COALESCE(p.source_id,
                    (SELECT a.source_id FROM hotspot_article a WHERE a.id = fa.article_id))
                WHERE f.story_id = ? AND fa.role IN ('primary', 'report')
                  AND COALESCE(p.visibility, 'public') <> 'withdrawn'
                  AND COALESCE(p.eligible, 1) = 1
                  AND COALESCE(p.backfill, 0) = 0
                  AND COALESCE(s.participation_mode, 'editorial') = 'editorial'
                """, Integer.class, storyId);
        return count == null ? 0 : count;
    }

    @Override
    public void saveGroupingOverride(String articleId, String mode, String reason, String actor) {
        jdbc.update("""
                INSERT INTO hotspot_grouping_override (article_id, mode, reason, actor, created_at)
                VALUES (?,?,?,?,NOW(3)) ON DUPLICATE KEY UPDATE mode=VALUES(mode),
                    reason=VALUES(reason), actor=VALUES(actor), created_at=NOW(3)
                """, articleId, mode, reason, actor);
    }

    @Override
    public void deleteGroupingOverride(String articleId) {
        jdbc.update("DELETE FROM hotspot_grouping_override WHERE article_id=?", articleId);
    }

    @Override
    public void saveStorySignal(StorySignalRecord signal) {
        jdbc.update("""
                INSERT INTO hotspot_story_signal
                    (story_id, article_id, participant_key, source_id, kind, observed_at)
                VALUES (?,?,?,?,?,?)
                ON DUPLICATE KEY UPDATE participant_key=VALUES(participant_key),
                    source_id=VALUES(source_id), kind=VALUES(kind), observed_at=VALUES(observed_at)
                """, signal.storyId(), signal.articleId(), signal.participantKey(),
                signal.sourceId(), signal.kind(), utc(signal.observedAt()));
    }

    @Override
    public void deleteStorySignalsByArticle(String articleId) {
        jdbc.update("DELETE FROM hotspot_story_signal WHERE article_id=?", articleId);
    }

    @Override
    public void deleteStorySignalsByArticleExceptStory(String articleId, long storyId) {
        jdbc.update("DELETE FROM hotspot_story_signal WHERE article_id=? AND story_id<>?",
                articleId, storyId);
    }

    @Override
    public List<StorySignalRecord> listStorySignalsSince(Instant since) {
        return jdbc.query("""
                SELECT ss.story_id, ss.article_id, ss.participant_key, ss.source_id, ss.kind, ss.observed_at
                FROM hotspot_story_signal ss
                JOIN hotspot_article a ON a.id = ss.article_id
                JOIN hotspot_source s ON s.id = a.source_id
                LEFT JOIN hotspot_publication p ON p.article_id = ss.article_id
                WHERE ss.observed_at >= ? AND s.participation_mode <> 'isolated'
                  AND COALESCE(p.visibility, 'public') <> 'withdrawn'
                  AND NOT EXISTS (SELECT 1 FROM hotspot_grouping_override go
                                  WHERE go.article_id = ss.article_id AND go.mode = 'standalone')
                  AND (s.participation_mode <> 'editorial' OR EXISTS (
                        SELECT 1 FROM hotspot_fact_article fa JOIN hotspot_fact f ON f.id = fa.fact_id
                        WHERE fa.article_id = ss.article_id AND fa.role <> 'mention'
                          AND f.story_id = ss.story_id))
                ORDER BY ss.observed_at
                """, (rs, rowNum) -> new StorySignalRecord(rs.getLong("story_id"),
                rs.getString("article_id"), rs.getString("participant_key"),
                rs.getString("source_id"), rs.getString("kind"),
                instant(rs.getObject("observed_at"))), utc(since));
    }

    @Override
    public List<String> listUnattachedSignalArticleIds(Instant since, int limit) {
        return jdbc.query("""
                SELECT a.id FROM hotspot_article a
                JOIN hotspot_source s ON s.id = a.source_id
                WHERE s.participation_mode = 'hot_signal'
                  AND a.grouping_status = 'complete'
                  AND a.discovered_at > ?
                  AND COALESCE(a.published_at, a.discovered_at) > ?
                  AND NOT EXISTS (SELECT 1 FROM hotspot_story_signal ss WHERE ss.article_id = a.id)
                  AND NOT EXISTS (SELECT 1 FROM hotspot_grouping_override o WHERE o.article_id = a.id)
                  AND COALESCE((SELECT d.verdict FROM hotspot_grouping_decision d
                                WHERE d.article_id = a.id ORDER BY d.id DESC LIMIT 1),
                               'signal-unmatched') = 'signal-unmatched'
                ORDER BY a.discovered_at DESC
                LIMIT ?
                """, (rs, rowNum) -> rs.getString(1), utc(since), utc(since), limit);
    }

    @Override
    public List<String> listUnattachedSignalReplies(String tweetId, Instant since) {
        if (tweetId == null || tweetId.isBlank()) {
            return List.of();
        }
        String statusLike = "%/status/" + tweetId + "%";
        String statusesLike = "%/statuses/" + tweetId + "%";
        return jdbc.query("""
                SELECT a.id FROM hotspot_article a
                JOIN hotspot_source s ON s.id = a.source_id
                WHERE s.participation_mode = 'hot_signal'
                  AND a.grouping_status = 'complete'
                  AND a.discovered_at > ?
                  AND COALESCE(a.published_at, a.discovered_at) > ?
                  AND NOT EXISTS (SELECT 1 FROM hotspot_story_signal ss WHERE ss.article_id = a.id)
                  AND NOT EXISTS (SELECT 1 FROM hotspot_grouping_override o WHERE o.article_id = a.id)
                  AND COALESCE((SELECT d.verdict FROM hotspot_grouping_decision d
                                WHERE d.article_id = a.id ORDER BY d.id DESC LIMIT 1),
                               'signal-unmatched') = 'signal-unmatched'
                  AND (
                      JSON_UNQUOTE(JSON_EXTRACT(a.x_post, '$.replyTo')) = ?
                      OR JSON_UNQUOTE(JSON_EXTRACT(a.x_post, '$.quoted.tweetId')) = ?
                      OR JSON_UNQUOTE(JSON_EXTRACT(a.x_post, '$.quoted.url')) LIKE ?
                      OR JSON_UNQUOTE(JSON_EXTRACT(a.x_post, '$.quoted.url')) LIKE ?
                  )
                ORDER BY a.discovered_at DESC
                """, (rs, rowNum) -> rs.getString(1), utc(since), utc(since),
                tweetId, tweetId, statusLike, statusesLike);
    }

    @Override
    public Optional<StoryDigestRecord> findLatestStoryDigest(long storyId) {
        var rows = jdbc.query("""
                SELECT story_id, version, digest, receipt_id, article_ids, inputs_hash, created_at
                FROM hotspot_story_digest WHERE story_id=? ORDER BY version DESC LIMIT 1
                """, (rs, rowNum) -> new StoryDigestRecord(rs.getLong("story_id"),
                rs.getInt("version"), rs.getString("digest"), (Long) rs.getObject("receipt_id"),
                parseJson(rs.getString("article_ids")), rs.getString("inputs_hash"),
                instant(rs.getObject("created_at"))), storyId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public void insertStoryDigest(StoryDigestRecord digest) {
        jdbc.update("""
                INSERT INTO hotspot_story_digest
                    (story_id, version, digest, receipt_id, article_ids, inputs_hash, created_at)
                VALUES (?,?,?,?,?,?,?)
                """, digest.storyId(), digest.version(), digest.digest(), digest.receiptId(),
                jsonOrNull(digest.articleIds()), digest.inputsHash(),
                utc(digest.createdAt() == null ? Instant.now() : digest.createdAt()));
    }

    @Override
    public void upsertStoryHeatHourly(long storyId, Instant hour, double heat, int participants,
                                      String cohort, boolean complete) {
        jdbc.update("""
                INSERT INTO hotspot_story_heat_hourly
                    (story_id, `hour`, heat, participants, cohort, complete)
                VALUES (?,?,?,?,?,?)
                ON DUPLICATE KEY UPDATE heat=VALUES(heat), participants=VALUES(participants),
                    cohort=VALUES(cohort), complete=VALUES(complete)
                """, storyId, utc(hour), heat, participants, cohort, complete);
    }

    @Override
    public void insertHotRanking(Instant computedAt, String ruleVersion, Object entries,
                                 Object evidence, boolean published) {
        jdbc.update("""
                INSERT INTO hotspot_hot_ranking (computed_at, rule_version, entries, evidence, published)
                VALUES (?,?,?,?,?)
                """, utc(computedAt), ruleVersion, json(entries), jsonOrNull(evidence), published);
    }

    @Override
    public Optional<HotRankingRecord> findLatestHotRanking() {
        var rows = jdbc.query("""
                SELECT id, computed_at, rule_version, entries, evidence
                FROM hotspot_hot_ranking WHERE published=1 ORDER BY computed_at DESC, id DESC LIMIT 1
                """, (rs, rowNum) -> new HotRankingRecord(rs.getLong("id"),
                instant(rs.getObject("computed_at")), rs.getString("rule_version"),
                parseJson(rs.getString("entries")), parseJson(rs.getString("evidence"))));
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public void updatePublicationGrouping(String articleId, Long factId, Long storyId) {
        jdbc.update("UPDATE hotspot_publication SET fact_id=?, story_id=?, updated_at=NOW(3) WHERE article_id=?",
                factId, storyId, articleId);
    }

    private long insertAndReturnId(String sql, Object... args) {
        GeneratedKeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("insert did not return generated id");
        }
        return key.longValue();
    }

    private static FactRecord mapFact(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new FactRecord(rs.getLong("id"), rs.getString("public_id"),
                (Long) rs.getObject("story_id"), rs.getString("title"), rs.getString("subject"),
                rs.getString("action"), rs.getString("object"), rs.getString("conditions"),
                instant(rs.getObject("occurred_at")), Boolean.TRUE.equals(rs.getObject("manual")),
                instant(rs.getObject("created_at")), instant(rs.getObject("updated_at")));
    }

    private static FactArticleRecord mapFactArticle(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new FactArticleRecord(rs.getLong("fact_id"), rs.getString("article_id"),
                rs.getString("role"), parseJson(rs.getString("evidence")),
                Boolean.TRUE.equals(rs.getObject("manual")), instant(rs.getObject("created_at")));
    }

    private static HotspotReportItem mapReportItem(java.sql.ResultSet rs) throws java.sql.SQLException {
        return HotspotReportItem.builder()
                .articleId(rs.getString("article_id"))
                .title(rs.getString("title"))
                .summary(rs.getString("summary"))
                .url(rs.getString("url"))
                .category(rs.getString("category"))
                .tags(parseJson(rs.getString("tags")))
                .score(rs.getBigDecimal("score"))
                .selected(Boolean.TRUE.equals(rs.getObject("selected")))
                .eligible(Boolean.TRUE.equals(rs.getObject("eligible")))
                .backfill(Boolean.TRUE.equals(rs.getObject("backfill")))
                .timelineAt(instant(rs.getObject("timeline_at")))
                .publishedAt(instant(rs.getObject("published_at")))
                .sourceId(rs.getString("source_id"))
                .sourceName(rs.getString("source_name"))
                .sourceKind(parse(SourceKind.class, rs.getString("source_kind")))
                .sourceTier(parse(Tier.class, rs.getString("source_tier")))
                .participationMode(parse(ParticipationMode.class, rs.getString("participation_mode")))
                .firstParty(Boolean.TRUE.equals(rs.getObject("first_party")))
                .factId((Long) rs.getObject("fact_id"))
                .factPublicId(rs.getString("fact_public_id"))
                .factTitle(rs.getString("fact_title"))
                .factConditions(rs.getString("fact_conditions"))
                .factRole(parse(FactRole.class, rs.getString("fact_role")))
                .storyId((Long) rs.getObject("story_id"))
                .storyPublicId(rs.getString("story_public_id"))
                .storyTitle(rs.getString("story_title"))
                .build();
    }

    private static Story mapStory(java.sql.ResultSet rs) throws java.sql.SQLException {
        return Story.builder()
                .id(rs.getLong("id"))
                .publicId(rs.getString("public_id"))
                .title(rs.getString("title"))
                .firstReportAt(instant(rs.getObject("first_report_at")))
                .latestAt(instant(rs.getObject("latest_at")))
                .digest(rs.getString("digest"))
                .digestUpdatedAt(instant(rs.getObject("digest_updated_at")))
                .digestVersion(rs.getInt("digest_version"))
                .summary(rs.getString("summary"))
                .mergedInto((Long) rs.getObject("merged_into"))
                .version(rs.getInt("version"))
                .origin(parse(StoryOrigin.class, rs.getString("origin")))
                .createdAt(instant(rs.getObject("created_at")))
                .updatedAt(instant(rs.getObject("updated_at")))
                .build();
    }

    private static String jsonOrNull(Object value) {
        return value == null ? null : json(value);
    }

    private static String json(Object value) {
        return JSON.toJSONString(value);
    }

    private static Object parseJson(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return JSON.parse(value);
        } catch (RuntimeException e) {
            return value;
        }
    }

    private static LocalDateTime utc(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LocalDateTime time) {
            return time.toInstant(ZoneOffset.UTC);
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toInstant();
        }
        return null;
    }

    private static String value(Object enumValue) {
        if (enumValue == null) {
            return null;
        }
        try {
            return (String) enumValue.getClass().getMethod("value").invoke(enumValue);
        } catch (ReflectiveOperationException e) {
            return String.valueOf(enumValue);
        }
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String value) {
        if (value == null) {
            return null;
        }
        for (E constant : type.getEnumConstants()) {
            try {
                if (value.equals(constant.getClass().getMethod("value").invoke(constant))) {
                    return constant;
                }
            } catch (ReflectiveOperationException ignored) {
                // continue
            }
            if (constant.name().equalsIgnoreCase(value)) {
                return constant;
            }
        }
        return null;
    }
}
