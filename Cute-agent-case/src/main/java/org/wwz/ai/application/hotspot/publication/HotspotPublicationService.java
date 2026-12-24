package org.wwz.ai.application.hotspot.publication;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.model.Analysis;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.model.EditorialOverride;
import org.wwz.ai.domain.hotspot.model.Publication;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.publication.PublicationPolicy;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;
import org.wwz.ai.types.hotspot.enums.BodyMode;
import org.wwz.ai.types.hotspot.enums.GroupingStatus;
import org.wwz.ai.types.hotspot.enums.PublicationChannel;
import org.wwz.ai.types.hotspot.enums.Relevance;
import org.wwz.ai.types.hotspot.enums.Tier;
import org.wwz.ai.types.hotspot.enums.Visibility;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 从资料、分析、人工覆盖重建唯一公开投影，并同步搜索文档与缓存版本。
 */
@Service
public class HotspotPublicationService {

    private final HotspotPublicationRepository repository;
    private final HotspotSelectedSyncService selectedSync;

    public HotspotPublicationService(HotspotPublicationRepository repository) {
        this(repository, null);
    }

    @Autowired
    public HotspotPublicationService(HotspotPublicationRepository repository,
                                     HotspotSelectedSyncService selectedSync) {
        this.repository = repository;
        this.selectedSync = selectedSync;
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Publication rebuild(String articleId) {
        Article article = repository.findArticle(articleId)
                .orElseThrow(() -> new HotspotException(HotspotErrorCode.NOT_FOUND, "article not found: " + articleId));
        Source source = repository.findSource(article.getSourceId()).orElse(null);
        Analysis analysis = repository.findLatestAnalysis(articleId).orElse(null);
        EditorialOverride override = repository.findOverride(articleId).orElse(null);
        Publication existing = repository.findPublication(articleId).orElse(null);
        JSONObject fields = overrideFields(override);

        Visibility visibility = override != null && override.getVisibility() != null
                ? override.getVisibility() : Visibility.PUBLIC;
        String title = textField(fields, "title",
                analysis != null && hasText(analysis.getTitleZh()) ? analysis.getTitleZh() : article.getTitle());
        String summary = textField(fields, "summary", analysis == null ? null : analysis.getSummaryZh());
        boolean hasTitleAndSummary = analysis != null && hasText(title) && hasText(summary);
        boolean eligible = analysis != null
                && analysis.getRelevance() == Relevance.PASS
                && hasTitleAndSummary
                && visibility != Visibility.WITHDRAWN;
        Boolean selectedOverride = booleanField(fields, "selected");
        boolean judgedSelected = selectedOverride != null
                ? selectedOverride : Boolean.TRUE.equals(analysis == null ? null : analysis.getSelected());
        boolean selectionCandidate = eligible && judgedSelected
                && (source == null || source.getTier() != Tier.EXCLUDE_MP);
        boolean groupingComplete = article.getGroupingStatus() == GroupingStatus.COMPLETE;
        // 精选候选要等归组和新增信息判断都落定；人工明确选中可覆盖模型判断。
        boolean selected = selectionCandidate && groupingComplete
                && (Boolean.TRUE.equals(selectedOverride)
                || !Boolean.FALSE.equals(article.getSelectionAddsValue()));
        boolean suppressOriginal = Boolean.TRUE.equals(booleanField(fields, "suppressOriginal"));
        String bodyMode = suppressOriginal
                ? BodyMode.SUMMARY.value()
                : (source != null && source.isSiteFulltext() ? BodyMode.FULL.value() : BodyMode.SUMMARY.value());
        String channel = article.getXPost() != null
                ? PublicationChannel.X.value() : PublicationChannel.NEWS.value();
        Instant now = Instant.now();
        boolean indexable = existing != null
                ? existing.isIndexable() && eligible && visibility == Visibility.PUBLIC
                : eligible && visibility == Visibility.PUBLIC;
        Publication publication = Publication.builder()
                .articleId(articleId)
                .analysisId(analysis == null ? null : analysis.getId())
                .revision(article.getRevision())
                .visibility(visibility)
                .eligible(eligible)
                .selected(selected)
                .seat(selected)
                .selectionCandidate(selectionCandidate)
                .title(title)
                .originalTitle(article.getTitle())
                .summary(summary)
                .reason(textField(fields, "reason", analysis == null ? null : analysis.getReasonZh()))
                .category(textField(fields, "category", analysis == null ? null : analysis.getCategory()))
                .tags(tagsField(fields, analysis == null ? List.of() : analysis.getTags()))
                .score(scoreField(fields, analysis == null ? null : analysis.getScore()))
                .sourceId(article.getSourceId())
                .channel(PublicationChannel.NEWS.value().equals(channel)
                        ? PublicationChannel.NEWS : PublicationChannel.X)
                .firstParty(source != null && hasText(source.getOwnerEntityId()))
                .url(article.getUrl())
                .publishedAt(article.getPublishedAt())
                .discoveredAt(article.getDiscoveredAt())
                .timelineAt(article.getTimelineAt())
                .sortAt(article.getTimelineAt())
                .backfill(article.isBackfill())
                .selectedReadyAt(selected
                        ? (existing != null && existing.isSelected() && existing.getSelectedReadyAt() != null
                        ? existing.getSelectedReadyAt() : now)
                        : null)
                .visibleAfter(null)
                .bodyMode(BodyMode.FULL.value().equals(bodyMode) ? BodyMode.FULL : BodyMode.SUMMARY)
                .suppressOriginal(suppressOriginal)
                .strippedImages(existing == null ? null : existing.getStrippedImages())
                .syndicate(false)
                .indexable(indexable)
                .seoIndexedAt(existing == null ? null : existing.getSeoIndexedAt())
                .seoExcludedAt(existing == null ? null : existing.getSeoExcludedAt())
                .storyId(existing == null ? null : existing.getStoryId())
                .factId(existing == null ? null : existing.getFactId())
                .searchText(buildSearchText(article, analysis, title, summary))
                .updatedAt(now)
                .build();
        PublicationPolicy.validateInvariants(publication);
        repository.upsertPublication(publication);
        repository.upsertSearchDocument(articleId, publication.getTitle(), publication.getSummary(),
                article.getBodyText(), publication.getSearchText());
        repository.incrementCacheVersion("all");
        repository.incrementCacheVersion("lists");
        if (publication.getStoryId() != null) {
            repository.incrementCacheVersion("stories");
        }
        if (selectedSync != null) {
            selectedSync.sync(articleId);
        }
        return publication;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static JSONObject overrideFields(EditorialOverride override) {
        if (override == null || override.getFields() == null) {
            return null;
        }
        return HotspotJson.object(override.getFields());
    }

    private static String textField(JSONObject fields, String key, String fallback) {
        if (fields == null || !fields.containsKey(key) || fields.get(key) == null) {
            return fallback;
        }
        return String.valueOf(fields.get(key));
    }

    private static Boolean booleanField(JSONObject fields, String key) {
        if (fields == null || !fields.containsKey(key) || fields.get(key) == null) {
            return null;
        }
        Object value = fields.get(key);
        if (value instanceof Boolean flag) {
            return flag;
        }
        return Boolean.parseBoolean(String.valueOf(value));
    }

    private static BigDecimal scoreField(JSONObject fields, BigDecimal fallback) {
        if (fields == null || !fields.containsKey("score") || fields.get("score") == null) {
            return fallback;
        }
        try {
            return new BigDecimal(String.valueOf(fields.get("score")));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static Object tagsField(JSONObject fields, Object fallback) {
        if (fields == null || !fields.containsKey("tags") || fields.get("tags") == null) {
            return fallback;
        }
        Object tags = fields.get("tags");
        if (tags instanceof JSONArray || tags instanceof List<?>) {
            return tags;
        }
        return List.of(String.valueOf(tags));
    }

    private static String buildSearchText(Article article, Analysis analysis, String title, String summary) {
        List<String> parts = new ArrayList<>();
        parts.add(title);
        if (summary != null) {
            parts.add(summary);
        }
        if (article.getBodyText() != null) {
            parts.add(article.getBodyText());
        }
        if (analysis != null && analysis.getCategory() != null) {
            parts.add(analysis.getCategory());
        }
        return String.join("\n", parts);
    }
}
