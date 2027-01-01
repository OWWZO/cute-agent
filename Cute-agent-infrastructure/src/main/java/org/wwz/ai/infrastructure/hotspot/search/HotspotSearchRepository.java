package org.wwz.ai.infrastructure.hotspot.search;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.ItemQuery;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog;
import org.wwz.ai.infrastructure.hotspot.publication.HotspotPublicSql;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * MySQL FULLTEXT ngram 搜索：先过滤公开投影，再按标题×3、摘要×2、正文×1 加权；
 * 支持相关度/时间排序、分页与实体标签召回。
 */
@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotSearchRepository {

    private final JdbcTemplate jdbc;
    private final HotspotTopicCatalog topics;
    private final int browseFloor;

    public HotspotSearchRepository(DataSource dataSource, HotspotTopicCatalog topics) {
        this(dataSource, topics, null);
    }

    @Autowired
    public HotspotSearchRepository(@Qualifier("hotspotDataSource") DataSource dataSource,
                                   HotspotTopicCatalog topics,
                                   HotspotIndustryPack industry) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.topics = topics == null ? HotspotTopicCatalog.empty() : topics;
        this.browseFloor = industry == null || industry.getSelection() == null
                ? 40 : industry.getSelection().getBrowseFloor();
    }

    public List<PublicItem> search(ItemQuery query) {
        Optional<String> entityTag = query.getQ() == null
                ? Optional.empty() : topics.entityTagForQuery(query.getQ());
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder(HotspotPublicSql.ITEM_COLUMNS);
        sql.append(" JOIN runtime_search_documents sd ON sd.article_id = p.article_id COLLATE utf8mb4_unicode_ci WHERE ");
        sql.append(scope(query, args));
        sql.append(" AND ").append(matchExpression(query, entityTag, args));
        sql.append(" ORDER BY ").append(orderExpression(query, entityTag, args));
        sql.append(" LIMIT ? OFFSET ?");
        args.add(query.getLimit());
        args.add(Math.max(0, query.getOffset()));
        return jdbc.query(sql.toString(),
                (rs, rowNum) -> HotspotPublicSql.mapItem(rs), args.toArray());
    }

    public long count(ItemQuery query) {
        Optional<String> entityTag = query.getQ() == null
                ? Optional.empty() : topics.entityTagForQuery(query.getQ());
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM hotspot_publication p");
        sql.append(" JOIN hotspot_source s ON s.id = p.source_id");
        sql.append(" JOIN runtime_search_documents sd ON sd.article_id = p.article_id COLLATE utf8mb4_unicode_ci");
        sql.append(" WHERE ").append(scope(query, args));
        sql.append(" AND ").append(matchExpression(query, entityTag, args));
        Long count = jdbc.queryForObject(sql.toString(), Long.class, args.toArray());
        return count == null ? 0L : count;
    }

    private String scope(ItemQuery query, List<Object> args) {
        List<String> parts = new ArrayList<>();
        if (query.isSitePool()) {
            parts.add("p.visibility = 'public' AND p.eligible = 1"
                    + " AND (p.visible_after IS NULL OR p.visible_after <= ?)");
            args.add(HotspotPublicSql.utc(query.getNow()));
            if (query.getQ() == null || query.getQ().isBlank()) {
                parts.add("(p.score IS NULL OR p.score >= ?)");
                args.add(browseFloor);
            }
        } else {
            parts.add("p.visibility = 'public' AND p.eligible = 1"
                    + " AND (p.visible_after IS NULL OR p.visible_after <= ?)");
            args.add(HotspotPublicSql.utc(query.getNow()));
            if ("selected".equals(query.getMode())) {
                parts.add("p.selected = 1 AND p.seat = 1");
            } else if (query.getQ() == null || query.getQ().isBlank()) {
                parts.add("(p.score IS NULL OR p.score >= ?)");
                args.add(browseFloor);
            }
        }
        if (query.getCategory() != null) {
            parts.add("p.category = ?");
            args.add(query.getCategory());
        }
        HotspotPublicSql.appendItemFilters(query, parts, args);
        if (!query.isSitePool() && query.getWindowStart() != null) {
            String expression = sortExpression(query);
            parts.add(expression + " >= ? AND " + expression + " <= ?");
            args.add(HotspotPublicSql.utc(query.getWindowStart()));
            args.add(HotspotPublicSql.utc(query.getNow()));
        }
        if (query.getAfterSortAt() != null && !isRelevance(query)) {
            String expression = sortExpression(query);
            parts.add("(" + expression + " < ? OR (" + expression + " = ? AND p.article_id < ?))");
            args.add(HotspotPublicSql.utc(query.getAfterSortAt()));
            args.add(HotspotPublicSql.utc(query.getAfterSortAt()));
            args.add(query.getAfterArticleId());
        }
        return String.join(" AND ", parts);
    }

    private static boolean isRelevance(ItemQuery query) {
        return !query.isSitePool() || "relevance".equals(query.getTab());
    }

    private static String matchExpression(ItemQuery query, Optional<String> entityTag,
                                          List<Object> args) {
        boolean body = isRelevance(query);
        String term = query.getQ();
        List<String> alternatives = new ArrayList<>();
        alternatives.add("MATCH(sd.title) AGAINST (? IN NATURAL LANGUAGE MODE) > 0");
        alternatives.add("MATCH(sd.summary) AGAINST (? IN NATURAL LANGUAGE MODE) > 0");
        args.add(term);
        args.add(term);
        if (body) {
            alternatives.add("MATCH(sd.body_text) AGAINST (? IN NATURAL LANGUAGE MODE) > 0");
            args.add(term);
        }
        if (entityTag.isPresent()) {
            alternatives.add("JSON_CONTAINS(p.tags, JSON_QUOTE(?))");
            args.add(entityTag.get());
        }
        return "(" + String.join(" OR ", alternatives) + ")";
    }

    private static String orderExpression(ItemQuery query, Optional<String> entityTag,
                                          List<Object> args) {
        if (!isRelevance(query)) {
            return "p.timeline_at DESC, p.article_id DESC";
        }
        String term = query.getQ();
        StringBuilder order = new StringBuilder("(MATCH(sd.title) AGAINST (? IN NATURAL LANGUAGE MODE) * 3")
                .append(" + MATCH(sd.summary) AGAINST (? IN NATURAL LANGUAGE MODE) * 2");
        args.add(term);
        args.add(term);
        order.append(" + MATCH(sd.body_text) AGAINST (? IN NATURAL LANGUAGE MODE)");
        args.add(term);
        if (entityTag.isPresent()) {
            order.append(" + CASE WHEN JSON_CONTAINS(p.tags, JSON_QUOTE(?)) THEN 1 ELSE 0 END");
            args.add(entityTag.get());
        }
        order.append(") DESC, p.timeline_at DESC, p.article_id DESC");
        return order.toString();
    }

    private static String sortExpression(ItemQuery query) {
        if ("published".equals(query.getBy())) {
            return "COALESCE(p.published_at, p.discovered_at)";
        }
        return "selected".equals(query.getMode()) ? "p.sort_at" : "p.timeline_at";
    }
}
