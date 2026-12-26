package org.wwz.ai.application.hotspot.publication;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.application.hotspot.support.HotspotPublicText;
import org.wwz.ai.application.hotspot.support.HotspotRepresentative;
import org.wwz.ai.domain.hotspot.model.Analysis;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.model.EditorialOverride;
import org.wwz.ai.domain.hotspot.model.Publication;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.publication.PublicationPolicy;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository.Membership;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository.SeatMember;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.enums.BodyMode;
import org.wwz.ai.types.hotspot.enums.BodyStatus;
import org.wwz.ai.types.hotspot.enums.GroupingStatus;
import org.wwz.ai.types.hotspot.enums.ParticipationMode;
import org.wwz.ai.types.hotspot.enums.PublicationChannel;
import org.wwz.ai.types.hotspot.enums.Relevance;
import org.wwz.ai.types.hotspot.enums.SourceKind;
import org.wwz.ai.types.hotspot.enums.Tier;
import org.wwz.ai.types.hotspot.enums.Visibility;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * 从资料、分析、人工覆盖重建唯一公开投影，并同步搜索文档、精选席位与缓存版本。
 */
@Service
public class HotspotPublicationService {

    private static final Set<String> UNKNOWN_LANGUAGES = Set.of("und", "unknown", "other", "zxx");
    private static final String ENTITY_TAG_PREFIX = "entity:";
    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");

    private final HotspotPublicationRepository repository;
    private final HotspotSelectedSyncService selectedSync;
    private final HotspotMediaRevocationService mediaRevocation;
    private final HotspotProperties properties;
    private HotspotTopicCatalog topicCatalog = HotspotTopicCatalog.empty();

    public HotspotPublicationService(HotspotPublicationRepository repository) {
        this(repository, null, new HotspotProperties());
    }

    public HotspotPublicationService(HotspotPublicationRepository repository,
                                     HotspotSelectedSyncService selectedSync) {
        this(repository, selectedSync, new HotspotProperties());
    }

    public HotspotPublicationService(HotspotPublicationRepository repository,
                                     HotspotSelectedSyncService selectedSync,
                                     HotspotProperties properties) {
        this(repository, selectedSync, null, properties);
    }

    @Autowired
    public HotspotPublicationService(HotspotPublicationRepository repository,
                                     HotspotSelectedSyncService selectedSync,
                                     HotspotMediaRevocationService mediaRevocation,
                                     HotspotProperties properties) {
        this.repository = repository;
        this.selectedSync = selectedSync;
        this.mediaRevocation = mediaRevocation;
        this.properties = properties == null ? new HotspotProperties() : properties;
    }

    @Autowired(required = false)
    public void setTopicCatalog(HotspotTopicCatalog topicCatalog) {
        this.topicCatalog = topicCatalog == null ? HotspotTopicCatalog.empty() : topicCatalog;
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Publication rebuild(String articleId) {
        return rebuildDetailed(articleId, null).publication();
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public RebuildOutcome rebuildDetailed(String articleId, Instant releasedAt) {
        Article article = repository.findArticleForUpdate(articleId)
                .orElseThrow(() -> new HotspotException(HotspotErrorCode.NOT_FOUND, "article not found: " + articleId));
        boolean releasedImport = releasedAt != null
                && article.getGroupingStatus() == GroupingStatus.PENDING;
        if (releasedImport) {
            repository.markGroupingComplete(articleId, releasedAt);
        }
        Source source = repository.findSource(article.getSourceId()).orElse(null);
        if (source == null) {
            return null;
        }
        Analysis analysis = repository.findLatestAnalysis(articleId).orElse(null);
        EditorialOverride override = repository.findOverride(articleId).orElse(null);
        Publication existing = repository.findPublication(articleId).orElse(null);
        // 非编辑来源（hot_signal / isolated）不进入 publications；已有行保留以便清理旧投影。
        if (source.getParticipationMode() != ParticipationMode.EDITORIAL && existing == null) {
            return null;
        }
        Membership membership = repository.findMembership(articleId).orElse(null);
        Long factId = membership == null ? null : membership.factId();
        Long storyId = membership == null ? null : membership.storyId();
        Long previousFactId = existing == null ? null : existing.getFactId();
        List<Long> seatFacts = new ArrayList<>();
        if (previousFactId != null) {
            seatFacts.add(previousFactId);
        }
        if (factId != null && !seatFacts.contains(factId)) {
            seatFacts.add(factId);
        }
        seatFacts.sort(Comparator.naturalOrder());
        repository.lockFacts(seatFacts);
        repository.lockReportCandidatesShared();
        JSONObject fields = overrideFields(override);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        boolean hasXPost = article.getXPost() != null;
        PublicationChannel channel = source.getKind() == SourceKind.X_SEARCH || hasXPost
                ? PublicationChannel.X : PublicationChannel.NEWS;
        boolean awaitingReview = properties.isReviewAnalysis()
                && source.getParticipationMode() == ParticipationMode.EDITORIAL
                && (analysis == null || analysis.getInputRevision() < article.getRevision());
        JSONObject analysisOutput = analysis == null ? new JSONObject() : HotspotJson.payload(analysis.getOutput());
        boolean summaryOnlyByAnalysis = !awaitingReview && analysisOutput.getBooleanValue("summaryOnly");
        boolean withdrawnByAnalysis = analysisOutput.getBooleanValue("withdrawn");
        Boolean overrideSuppress = booleanField(fields, "suppressOriginal");
        boolean suppressOriginal;
        if (awaitingReview) {
            suppressOriginal = true;
        } else if (channel == PublicationChannel.X && summaryOnlyByAnalysis) {
            suppressOriginal = true;
        } else if (overrideSuppress != null) {
            suppressOriginal = overrideSuppress;
        } else if (analysis != null) {
            suppressOriginal = analysisOutput.getBooleanValue("suppressOriginal");
        } else {
            suppressOriginal = existing != null && existing.isSuppressOriginal();
        }

        boolean chineseTitle = isChineseText(article.getTitle(), article.getLanguage());
        OriginalCopy original = suppressOriginal ? null : originalPostCopy(article);
        String zhTitle = analysis != null && hasText(analysis.getTitleZh())
                ? analysis.getTitleZh().trim() : null;
        String collapsedTitle = collapseWhitespace(article.getTitle());
        String fallbackTitle = original != null ? original.title()
                : zhTitle != null ? zhTitle
                : (!suppressOriginal && (chineseTitle || hasXPost) ? collapsedTitle : null);
        String title = pickString(fields, "title", fallbackTitle);
        if (!hasText(title)) {
            title = suppressOriginal ? "" : collapsedTitle;
        }
        String fallbackSummary = original != null ? original.summary()
                : analysis == null ? null : analysis.getSummaryZh();
        String summary = pickString(fields, "summary", fallbackSummary);
        String originalTitle = suppressOriginal
                || (chineseTitle && Objects.equals(title, collapsedTitle))
                ? null : collapsedTitle;

        List<String> entityTags = new ArrayList<>();
        if (analysis != null && analysis.getSubjects() != null) {
            for (String subject : HotspotJson.stringList(analysis.getSubjects())) {
                entityTags.add(ENTITY_TAG_PREFIX + subject);
            }
        }
        Object tags = mergeTags(fields, analysis, entityTags);
        BigDecimal score = round1(scoreField(fields, analysis == null ? null : analysis.getScore()));
        Relevance relevance = relevanceField(fields, analysis == null ? null : analysis.getRelevance());
        Boolean overrideSelected = booleanField(fields, "selected");
        Boolean judgedSelected = overrideSelected != null ? overrideSelected
                : (analysis == null ? null : analysis.getSelected());
        Visibility visibility;
        if (source.getParticipationMode() == ParticipationMode.ISOLATED) {
            visibility = Visibility.WITHDRAWN;
        } else if (override != null && override.getVisibility() != null) {
            visibility = override.getVisibility();
        } else if (withdrawnByAnalysis || (suppressOriginal && !hasText(title))) {
            visibility = Visibility.WITHDRAWN;
        } else {
            visibility = Visibility.PUBLIC;
        }
        boolean eligible = source.getParticipationMode() == ParticipationMode.EDITORIAL
                && relevance == Relevance.PASS
                && hasText(title)
                && (hasText(summary) || original != null)
                && (!article.isBackfill() || article.getPublishedAt() != null || releasedAt != null);
        boolean selectionCandidate = eligible
                && Boolean.TRUE.equals(judgedSelected)
                && source.getTier() != Tier.EXCLUDE_MP;
        boolean groupingComplete = article.getGroupingStatus() == GroupingStatus.COMPLETE
                || releasedImport;
        // 精选候选要等归组和新增信息判断都落定；人工明确选中可覆盖模型判断。
        boolean selected = selectionCandidate && groupingComplete
                && (Boolean.TRUE.equals(overrideSelected)
                || !Boolean.FALSE.equals(article.getSelectionAddsValue()));
        String reason = selected
                ? pickString(fields, "reason", original != null || analysis == null ? null : analysis.getReasonZh())
                : null;
        boolean hasBody = hasBody(article);
        BodyMode bodyMode = suppressOriginal || summaryOnlyByAnalysis
                ? BodyMode.SUMMARY : bodyModeOf(source, article.getBodyStatus(), hasBody);
        boolean syndicate = !suppressOriginal && !summaryOnlyByAnalysis
                && source.isSyndicateFulltext() && bodyMode == BodyMode.FULL;
        Object strippedImages = suppressOriginal || summaryOnlyByAnalysis
                ? List.of() : normalizeStrippedImages(analysisOutput.get("strippedImages"));
        boolean seoIndexed = existing != null && existing.getSeoIndexedAt() != null;
        boolean seoExcluded = existing != null && existing.getSeoExcludedAt() != null;
        boolean indexable = visibility == Visibility.PUBLIC
                && source.getParticipationMode() == ParticipationMode.EDITORIAL
                && hasText(summary)
                && !seoExcluded
                && (selected || seoIndexed);
        Instant selectedReadyAt = existing != null && existing.getSelectedReadyAt() != null
                ? existing.getSelectedReadyAt()
                : (selectionCandidate
                    ? (releasedAt != null ? releasedAt
                    : analysis != null && Boolean.TRUE.equals(analysis.getSelected())
                        && analysis.getCreatedAt() != null ? analysis.getCreatedAt() : now)
                    : null);
        Instant visibleAfter = null;
        if (selected) {
            if (existing != null && existing.isSelected() && existing.getVisibleAfter() != null) {
                visibleAfter = existing.getVisibleAfter();
            } else if (releasedAt != null) {
                visibleAfter = releasedAt;
            } else {
                Instant prior = repository.findFirstSelectedLedgerUpsertAt(articleId).orElse(null);
                if (prior == null) {
                    visibleAfter = now;
                } else {
                    Instant effective = prior.isAfter(article.getTimelineAt()) ? prior : article.getTimelineAt();
                    LocalDate day = LocalDate.ofInstant(effective, BEIJING);
                    visibleAfter = repository.hasDailyReportForWindowWithoutArticle(articleId, day, effective)
                            ? now : prior;
                }
            }
        }
        Instant sortAt = article.getTimelineAt();
        if (selected && factId != null) {
            Instant anchor = repository.minFoldableTimelineForFact(factId, articleId);
            if (anchor != null && (sortAt == null || anchor.isBefore(sortAt))) {
                sortAt = anchor;
            }
        }

        Publication projection = Publication.builder()
                .articleId(articleId)
                .analysisId(analysis == null ? null : analysis.getId())
                .revision(existing == null ? 1 : existing.getRevision())
                .visibility(visibility)
                .eligible(eligible)
                .selected(selected)
                .seat(existing != null && existing.isSeat())
                .selectionCandidate(selectionCandidate)
                .title(title)
                .originalTitle(originalTitle)
                .summary(summary)
                .reason(reason)
                .category(pickString(fields, "category", analysis == null ? null : analysis.getCategory()))
                .tags(tags)
                .score(score)
                .sourceId(article.getSourceId())
                .channel(channel)
                .firstParty(source.getTier() == Tier.T1)
                .url(article.getUrl())
                .publishedAt(article.getPublishedAt())
                .discoveredAt(article.getDiscoveredAt())
                .timelineAt(article.getTimelineAt())
                .sortAt(sortAt)
                .backfill(article.isBackfill())
                .selectedReadyAt(selectedReadyAt)
                .visibleAfter(visibleAfter)
                .bodyMode(bodyMode)
                .suppressOriginal(suppressOriginal)
                .strippedImages(strippedImages)
                .syndicate(syndicate)
                .indexable(indexable)
                .seoIndexedAt(existing == null ? null : existing.getSeoIndexedAt())
                .seoExcludedAt(existing == null ? null : existing.getSeoExcludedAt())
                .storyId(storyId)
                .factId(factId)
                .searchText(buildSearchText(analysis, title, originalTitle, summary, source, tags))
                .updatedAt(now)
                .build();
        boolean changed = existing == null || projectionChanged(existing, projection);
        int revision = existing == null ? 1 : existing.getRevision() + (changed ? 1 : 0);
        Publication publication = projection.toBuilder().revision(revision).build();
        PublicationPolicy.validateInvariants(publication);
        boolean rowChanged = existing == null || changed
                || !Objects.equals(existing.getSearchText(), publication.getSearchText())
                || !Objects.equals(existing.getAnalysisId(), publication.getAnalysisId())
                || !sameInstant(existing.getSelectedReadyAt(), publication.getSelectedReadyAt())
                || existing.isSeat() != publication.isSeat();
        if (rowChanged) {
            repository.upsertPublication(publication);
        }

        boolean seat = settleSeats(factId, articleId);
        if (previousFactId != null && !previousFactId.equals(factId)) {
            settleSeats(previousFactId, null);
        }
        Publication settled = publication.toBuilder().seat(seat).build();

        if (eligible) {
            String body = bodyMode == BodyMode.FULL && article.getBodyText() != null
                    ? article.getBodyText().substring(0, Math.min(12000, article.getBodyText().length()))
                            .toLowerCase(Locale.ROOT)
                    : "";
            repository.upsertSearchDocument(articleId, settled.getTitle(), settled.getSummary(),
                    body, settled.getSearchText());
        } else {
            repository.deleteSearchDocument(articleId);
        }
        boolean seatChanged = existing == null || existing.isSeat() != seat;
        if (rowChanged || seatChanged) {
            repository.incrementCacheVersion("all");
            repository.incrementCacheVersion("lists");
            if (storyId != null) {
                repository.incrementCacheVersion("stories");
            }
        }
        if (selectedSync != null) {
            selectedSync.sync(articleId, releasedAt != null);
        }
        if (mediaRevocation != null) {
            boolean showsPost = channel == PublicationChannel.X && !suppressOriginal
                    && (!properties.isXPostIsFullText() || bodyMode == BodyMode.FULL);
            boolean showsMedia = source.getParticipationMode() == ParticipationMode.EDITORIAL
                    && visibility == Visibility.PUBLIC && !suppressOriginal
                    && (bodyMode == BodyMode.FULL || showsPost);
            mediaRevocation.recordShownMedia(articleId, article, showsMedia,
                    bodyMode == BodyMode.FULL, strippedImages, now);
        }
        return outcome(existing, settled, changed, rowChanged, seatChanged);
    }

    private RebuildOutcome outcome(Publication previous, Publication next, boolean changed,
                                   boolean rowChanged, boolean seatChanged) {
        List<String> changedFields = changedFieldNames(previous, next);
        Set<String> admissionFields = Set.of("selected", "reason", "indexable", "storyId",
                "factId", "sortAt", "visibleAfter");
        Set<String> firstAnalysisFields = new LinkedHashSet<>(admissionFields);
        firstAnalysisFields.addAll(Set.of("eligible", "selectionCandidate", "title",
                "originalTitle", "summary", "category", "tags", "score", "strippedImages"));
        boolean sameIdentity = previous != null
                && (previous.getStoryId() == null || Objects.equals(previous.getStoryId(), next.getStoryId()))
                && (previous.getFactId() == null || Objects.equals(previous.getFactId(), next.getFactId()));
        boolean admission = previous != null && !previous.isSelected() && next.isSelected()
                && sameIdentity && admissionFields.containsAll(changedFields);
        boolean firstAnalysis = previous != null && !previous.isEligible()
                && !hasText(previous.getSummary())
                && previous.getVisibility() == Visibility.PUBLIC
                && next.getVisibility() == Visibility.PUBLIC && next.isEligible()
                && sameIdentity && firstAnalysisFields.containsAll(changedFields);
        boolean firstIdentity = previous != null && !previous.isSelected()
                && previous.getFactId() == null && previous.getStoryId() == null
                && previous.getVisibility() == Visibility.PUBLIC
                && next.getVisibility() == Visibility.PUBLIC && next.isEligible()
                && next.getStoryId() != null && admissionFields.containsAll(changedFields);
        boolean initial = (admission || firstAnalysis || firstIdentity)
                && !repository.hasSelectedState(next.getArticleId());
        String changeKind = initial ? "detail" : "content";
        boolean wasPublic = previous != null
                && previous.getVisibility() != Visibility.WITHDRAWN && previous.isEligible();
        boolean hiddenBefore = previous != null
                && (previous.getVisibility() != Visibility.PUBLIC || previous.isSuppressOriginal());
        boolean showsPostBefore = previous != null && !hiddenBefore
                && showsPost(previous.getChannel(), previous.getBodyMode(),
                previous.isSuppressOriginal());
        Set<String> prevStripped = new LinkedHashSet<>(HotspotJson.stringList(
                previous == null ? null : previous.getStrippedImages()));
        List<String> newlyStripped = previous != null && !hiddenBefore
                && (previous.getBodyMode() == BodyMode.FULL || showsPostBefore)
                ? HotspotJson.stringList(next.getStrippedImages()).stream()
                    .filter(url -> url.startsWith("http://") || url.startsWith("https://"))
                    .filter(url -> !prevStripped.contains(url))
                    .toList()
                : List.of();
        boolean reduced = wasPublic
                && (next.getVisibility() == Visibility.WITHDRAWN || !next.isEligible()
                || (previous.getVisibility() == Visibility.PUBLIC
                    && next.getVisibility() != Visibility.PUBLIC)
                || (previous.isSelected() && !next.isSelected())
                || (previous.getBodyMode() == BodyMode.FULL && next.getBodyMode() != BodyMode.FULL)
                || (!previous.isSuppressOriginal() && next.isSuppressOriginal())
                || !newlyStripped.isEmpty());
        Long previousStoryId = previous == null ? null : previous.getStoryId();
        List<String> previousTopicSlugs = previous == null || !hasText(previous.getTitle())
                ? List.of()
                : topicCatalog.matchSlugs(previous.getTitle(), previous.getOriginalTitle(),
                HotspotJson.stringList(previous.getTags()));
        return new RebuildOutcome(next, changed, changeKind, reduced, previousStoryId,
                previousTopicSlugs, rowChanged || seatChanged);
    }

    private boolean showsPost(PublicationChannel channel, BodyMode bodyMode,
                              boolean suppressOriginal) {
        return channel == PublicationChannel.X && !suppressOriginal
                && (!properties.isXPostIsFullText() || bodyMode == BodyMode.FULL);
    }

    private static List<String> changedFieldNames(Publication before, Publication after) {
        if (before == null) {
            return List.of();
        }
        List<String> fields = new ArrayList<>();
        if (!Objects.equals(before.getSourceId(), after.getSourceId())) fields.add("sourceId");
        if (before.isFirstParty() != after.isFirstParty()) fields.add("firstParty");
        if (before.getVisibility() != after.getVisibility()) fields.add("visibility");
        if (before.isEligible() != after.isEligible()) fields.add("eligible");
        if (before.isSelected() != after.isSelected()) fields.add("selected");
        if (before.isSelectionCandidate() != after.isSelectionCandidate()) fields.add("selectionCandidate");
        if (!Objects.equals(before.getTitle(), after.getTitle())) fields.add("title");
        if (!Objects.equals(before.getOriginalTitle(), after.getOriginalTitle())) fields.add("originalTitle");
        if (!Objects.equals(before.getSummary(), after.getSummary())) fields.add("summary");
        if (!Objects.equals(before.getReason(), after.getReason())) fields.add("reason");
        if (!Objects.equals(before.getCategory(), after.getCategory())) fields.add("category");
        if (!Objects.equals(sortedStrings(before.getTags()), sortedStrings(after.getTags()))) fields.add("tags");
        if (!sameScore(before.getScore(), after.getScore())) fields.add("score");
        if (before.getBodyMode() != after.getBodyMode()) fields.add("bodyMode");
        if (before.isSuppressOriginal() != after.isSuppressOriginal()) fields.add("suppressOriginal");
        if (!Objects.equals(sortedStrings(before.getStrippedImages()),
                sortedStrings(after.getStrippedImages()))) fields.add("strippedImages");
        if (!Objects.equals(before.getStoryId(), after.getStoryId())) fields.add("storyId");
        if (!Objects.equals(before.getFactId(), after.getFactId())) fields.add("factId");
        if (before.isIndexable() != after.isIndexable()) fields.add("indexable");
        if (!Objects.equals(before.getUrl(), after.getUrl())) fields.add("url");
        if (before.getChannel() != after.getChannel()) fields.add("channel");
        if (before.isSyndicate() != after.isSyndicate()) fields.add("syndicate");
        if (!sameInstant(before.getPublishedAt(), after.getPublishedAt())) fields.add("publishedAt");
        if (!sameInstant(before.getDiscoveredAt(), after.getDiscoveredAt())) fields.add("discoveredAt");
        if (!sameInstant(before.getTimelineAt(), after.getTimelineAt())) fields.add("timelineAt");
        if (before.isBackfill() != after.isBackfill()) fields.add("backfill");
        if (!sameInstant(before.getSortAt(), after.getSortAt())) fields.add("sortAt");
        if (!sameInstant(before.getVisibleAfter(), after.getVisibleAfter())) fields.add("visibleAfter");
        return fields;
    }

    /**
     * 每个事实共享一个精选席位：T1、已核实发布方、全文、分数、时间靠前的报道占位；
     * 未占位或独立来源的报道各自保留席位。不改变事实归属。
     */
    private boolean settleSeats(Long factId, String selfArticleId) {
        if (factId == null) {
            if (selfArticleId != null) {
                repository.updateSeat(selfArticleId, true);
            }
            return true;
        }
        List<SeatMember> members = repository.listSeatMembers(factId);
        List<SeatMember> candidates = new ArrayList<>();
        for (SeatMember member : members) {
            if (member.holds()) {
                candidates.add(member);
            }
        }
        SeatMember representative = candidates.isEmpty() ? null : pickRepresentative(candidates);
        boolean selfSeat = false;
        boolean selfFound = false;
        for (SeatMember member : members) {
            boolean seat = !member.holds()
                    || (representative != null && member.articleId().equals(representative.articleId()));
            if (member.articleId().equals(selfArticleId)) {
                selfFound = true;
                selfSeat = seat;
            }
            if (seat == member.seat()) {
                continue;
            }
            repository.updateSeat(member.articleId(), seat);
            if (!member.articleId().equals(selfArticleId) && selectedSync != null) {
                selectedSync.sync(member.articleId());
            }
        }
        return selfFound ? selfSeat : false;
    }

    private static SeatMember pickRepresentative(List<SeatMember> candidates) {
        return candidates.stream()
                .min(Comparator.comparingInt(HotspotPublicationService::representativePriority)
                        .thenComparingInt(member -> member.bodyMode() == BodyMode.FULL ? 0 : 1)
                        .thenComparing(member -> member.score() == null ? BigDecimal.ZERO : member.score(),
                                Comparator.reverseOrder())
                        .thenComparing(member -> member.timelineAt() == null
                                ? Instant.MAX : member.timelineAt())
                        .thenComparing(SeatMember::articleId))
                .orElse(null);
    }

    private static int representativePriority(SeatMember member) {
        return HotspotRepresentative.priority(
                member.sourceTier() == null ? null : member.sourceTier().name(),
                member.publisherRole(), member.ownerEntityId(), member.factSubject());
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static boolean projectionChanged(Publication before, Publication after) {
        return !Objects.equals(before.getSourceId(), after.getSourceId())
                || before.isFirstParty() != after.isFirstParty()
                || before.getVisibility() != after.getVisibility()
                || before.isEligible() != after.isEligible()
                || before.isSelected() != after.isSelected()
                || before.isSelectionCandidate() != after.isSelectionCandidate()
                || !Objects.equals(before.getTitle(), after.getTitle())
                || !Objects.equals(before.getOriginalTitle(), after.getOriginalTitle())
                || !Objects.equals(before.getSummary(), after.getSummary())
                || !Objects.equals(before.getReason(), after.getReason())
                || !Objects.equals(before.getCategory(), after.getCategory())
                || !Objects.equals(sortedStrings(before.getTags()), sortedStrings(after.getTags()))
                || !sameScore(before.getScore(), after.getScore())
                || before.getBodyMode() != after.getBodyMode()
                || before.isSuppressOriginal() != after.isSuppressOriginal()
                || !Objects.equals(sortedStrings(before.getStrippedImages()),
                        sortedStrings(after.getStrippedImages()))
                || !Objects.equals(before.getStoryId(), after.getStoryId())
                || !Objects.equals(before.getFactId(), after.getFactId())
                || before.isIndexable() != after.isIndexable()
                || !Objects.equals(before.getUrl(), after.getUrl())
                || before.getChannel() != after.getChannel()
                || before.isSyndicate() != after.isSyndicate()
                || !sameInstant(before.getPublishedAt(), after.getPublishedAt())
                || !sameInstant(before.getDiscoveredAt(), after.getDiscoveredAt())
                || !sameInstant(before.getTimelineAt(), after.getTimelineAt())
                || before.isBackfill() != after.isBackfill()
                || !sameInstant(before.getSortAt(), after.getSortAt())
                || !sameInstant(before.getVisibleAfter(), after.getVisibleAfter());
    }

    private static List<String> sortedStrings(Object raw) {
        List<String> values = new ArrayList<>(HotspotJson.stringList(raw));
        values.sort(String::compareTo);
        return values;
    }

    private static boolean sameScore(BigDecimal before, BigDecimal after) {
        if (before == null || after == null) {
            return before == after;
        }
        return before.compareTo(after) == 0;
    }

    private static boolean sameInstant(Instant before, Instant after) {
        if (before == null || after == null) {
            return before == after;
        }
        return before.toEpochMilli() == after.toEpochMilli();
    }

    private static boolean hasBody(Article article) {
        if (hasText(article.getBodyText())) {
            return true;
        }
        if (article.getXPost() == null) {
            return false;
        }
        JSONObject post = HotspotJson.payload(article.getXPost());
        if (hasText(post.getString("text"))) {
            return true;
        }
        Object media = post.get("media");
        if (media instanceof JSONArray array && !array.isEmpty()) {
            return true;
        }
        JSONObject quoted = post.getJSONObject("quoted");
        return quoted != null && hasText(quoted.getString("text"));
    }

    private static BodyMode bodyModeOf(Source source, BodyStatus bodyStatus, boolean hasBody) {
        return source.isSiteFulltext() && bodyStatus == BodyStatus.OK && hasBody
                ? BodyMode.FULL : BodyMode.SUMMARY;
    }

    private static boolean isEmptyOrLinkOnly(String text) {
        return text == null || text.replaceAll("(?i)https?://\\S+", "").trim().isEmpty();
    }

    private static OriginalCopy originalPostCopy(Article article) {
        if (article.getXPost() == null) {
            return null;
        }
        if (article.getXArticle() != null) {
            JSONObject xArticle = HotspotJson.payload(article.getXArticle());
            if (hasText(xArticle.getString("text"))) {
                return null;
            }
        }
        JSONObject post = HotspotJson.payload(article.getXPost());
        String text = post.getString("text");
        if (text == null) {
            text = "";
        }
        if (!isEmptyOrLinkOnly(text)) {
            return null;
        }
        String collapsed = collapseWhitespace(text);
        String title = collapsed.isEmpty() ? article.getUrl() : collapsed;
        return new OriginalCopy(title, text.trim().isEmpty() ? null : text);
    }

    private static String collapseWhitespace(String value) {
        return value == null ? "" : value.replaceAll("\\s+", " ").trim();
    }

    private static boolean isChineseText(String text, String language) {
        if (!hasText(text)) {
            return false;
        }
        String declared = language == null ? null : language.trim().toLowerCase(Locale.ROOT)
                .split("[-_]")[0];
        if ("zh".equals(declared)) {
            return true;
        }
        if (declared != null && !declared.isBlank() && !UNKNOWN_LANGUAGES.contains(declared)) {
            return false;
        }
        int letters = 0;
        int han = 0;
        for (int offset = 0; offset < text.length(); ) {
            int codePoint = text.codePointAt(offset);
            offset += Character.charCount(codePoint);
            Character.UnicodeScript script = Character.UnicodeScript.of(codePoint);
            if (script == Character.UnicodeScript.HIRAGANA
                    || script == Character.UnicodeScript.KATAKANA
                    || script == Character.UnicodeScript.HANGUL) {
                return false;
            }
            if (Character.isLetter(codePoint)) {
                letters++;
            }
            if (script == Character.UnicodeScript.HAN) {
                han++;
            }
        }
        return han > 0 && (letters < 200 || (double) han / letters >= 0.1d);
    }

    private static List<String> normalizeStrippedImages(Object raw) {
        List<?> items = null;
        if (raw instanceof JSONArray array) {
            items = array;
        } else if (raw instanceof List<?> list) {
            items = list;
        }
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        TreeSet<String> keys = new TreeSet<>();
        for (Object item : items) {
            if (!(item instanceof String value)) {
                continue;
            }
            String trimmed = value.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.startsWith("data-sha256:")) {
                keys.add(trimmed);
            } else if (trimmed.regionMatches(true, 0, "data:", 0, 5)) {
                keys.add("data-sha256:" + HotspotJson.sha256(trimmed));
            } else {
                keys.add(trimmed);
            }
        }
        return new ArrayList<>(keys);
    }

    private static BigDecimal round1(BigDecimal score) {
        return score == null ? null : score.setScale(1, RoundingMode.HALF_UP);
    }

    private static JSONObject overrideFields(EditorialOverride override) {
        if (override == null || override.getFields() == null) {
            return null;
        }
        return HotspotJson.object(override.getFields());
    }

    private static String pickString(JSONObject fields, String key, String fallback) {
        if (fields == null || !fields.containsKey(key) || fields.get(key) == null) {
            return fallback;
        }
        String trimmed = String.valueOf(fields.get(key)).trim();
        return trimmed.isEmpty() ? fallback : trimmed;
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

    private static Relevance relevanceField(JSONObject fields, Relevance fallback) {
        if (fields == null || !fields.containsKey("relevance") || fields.get("relevance") == null) {
            return fallback;
        }
        String raw = String.valueOf(fields.get("relevance"));
        for (Relevance value : Relevance.values()) {
            if (value.value().equalsIgnoreCase(raw)) {
                return value;
            }
        }
        return fallback;
    }

    private static BigDecimal scoreField(JSONObject fields, BigDecimal fallback) {
        if (fields == null || !fields.containsKey("score")) {
            return fallback;
        }
        Object value = fields.get("score");
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return new BigDecimal(number.toString());
        }
        return fallback;
    }

    private static Object mergeTags(JSONObject fields, Analysis analysis, List<String> entityTags) {
        LinkedHashSet<String> merged = new LinkedHashSet<>();
        Object rawTags = fields == null ? null : fields.get("tags");
        if (rawTags instanceof JSONArray || rawTags instanceof List<?>) {
            for (String tag : HotspotJson.stringList(rawTags)) {
                merged.add(tag);
            }
            if (merged.stream().noneMatch(tag -> tag.startsWith(ENTITY_TAG_PREFIX))) {
                merged.addAll(entityTags);
            }
            return new ArrayList<>(merged);
        }
        if (analysis != null) {
            for (String tag : HotspotJson.stringList(analysis.getTags())) {
                merged.add(tag);
            }
        }
        merged.addAll(entityTags);
        return new ArrayList<>(merged);
    }

    private static String buildSearchText(Analysis analysis, String title, String originalTitle,
                                          String summary, Source source, Object tags) {
        List<String> parts = new ArrayList<>();
        if (hasText(title)) {
            parts.add(title);
        }
        if (hasText(originalTitle)) {
            parts.add(originalTitle);
        }
        if (hasText(summary)) {
            parts.add(summary);
        }
        if (source != null && hasText(source.getName())) {
            parts.add(HotspotPublicText.publicSourceName(source.getName()));
        }
        for (String tag : HotspotJson.stringList(tags)) {
            if (!tag.startsWith(ENTITY_TAG_PREFIX)) {
                parts.add(tag);
            }
        }
        if (analysis != null) {
            for (String subject : HotspotJson.stringList(analysis.getSubjects())) {
                parts.add(subject);
            }
        }
        return collapseWhitespace(String.join(" ", parts)).toLowerCase(Locale.ROOT);
    }

    private record OriginalCopy(String title, String summary) {
    }

    public record RebuildOutcome(Publication publication, boolean changed, String changeKind,
                                 boolean reduced, Long previousStoryId,
                                 List<String> previousTopicSlugs, boolean cacheChanged) {
    }
}
