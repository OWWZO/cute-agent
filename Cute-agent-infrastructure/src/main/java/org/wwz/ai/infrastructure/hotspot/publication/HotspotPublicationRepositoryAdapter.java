package org.wwz.ai.infrastructure.hotspot.publication;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.model.Analysis;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.model.EditorialOverride;
import org.wwz.ai.domain.hotspot.model.Publication;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotAnalysisMapper;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotAnalysisPO;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotArticleMapper;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotArticlePO;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotEditorialOverrideMapper;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotEditorialOverridePO;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotCacheVersionMapper;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotPublicationMapper;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotPublicationPO;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotSearchDocumentMapper;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotSearchDocumentPO;
import org.wwz.ai.infrastructure.hotspot.dao.source.HotspotSourceMapper;
import org.wwz.ai.infrastructure.hotspot.dao.source.HotspotSourcePO;
import org.wwz.ai.types.hotspot.enums.AnalysisOrigin;
import org.wwz.ai.types.hotspot.enums.BodyMode;
import org.wwz.ai.types.hotspot.enums.BodyStatus;
import org.wwz.ai.types.hotspot.enums.GroupingStatus;
import org.wwz.ai.types.hotspot.enums.ParticipationMode;
import org.wwz.ai.types.hotspot.enums.ProcessingState;
import org.wwz.ai.types.hotspot.enums.PublicationChannel;
import org.wwz.ai.types.hotspot.enums.Relevance;
import org.wwz.ai.types.hotspot.enums.SourceHealth;
import org.wwz.ai.types.hotspot.enums.SourceKind;
import org.wwz.ai.types.hotspot.enums.Tier;
import org.wwz.ai.types.hotspot.enums.Visibility;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotPublicationRepositoryAdapter implements HotspotPublicationRepository {

    private final HotspotArticleMapper articleMapper;
    private final HotspotSourceMapper sourceMapper;
    private final HotspotAnalysisMapper analysisMapper;
    private final HotspotEditorialOverrideMapper overrideMapper;
    private final HotspotPublicationMapper publicationMapper;
    private final HotspotSearchDocumentMapper searchDocumentMapper;
    private final HotspotCacheVersionMapper cacheVersionMapper;

    public HotspotPublicationRepositoryAdapter(HotspotArticleMapper articleMapper,
                                               HotspotSourceMapper sourceMapper,
                                               HotspotAnalysisMapper analysisMapper,
                                               HotspotEditorialOverrideMapper overrideMapper,
                                               HotspotPublicationMapper publicationMapper,
                                               HotspotSearchDocumentMapper searchDocumentMapper,
                                               HotspotCacheVersionMapper cacheVersionMapper) {
        this.articleMapper = articleMapper;
        this.sourceMapper = sourceMapper;
        this.analysisMapper = analysisMapper;
        this.overrideMapper = overrideMapper;
        this.publicationMapper = publicationMapper;
        this.searchDocumentMapper = searchDocumentMapper;
        this.cacheVersionMapper = cacheVersionMapper;
    }

    @Override
    public Optional<Article> findArticle(String articleId) {
        return Optional.ofNullable(articleMapper.selectById(articleId)).map(this::toArticle);
    }

    @Override
    public Optional<Article> findArticleForUpdate(String articleId) {
        return Optional.ofNullable(articleMapper.selectForUpdate(articleId)).map(this::toArticle);
    }

    @Override
    public Optional<Source> findSource(String sourceId) {
        return Optional.ofNullable(sourceMapper.selectById(sourceId)).map(this::toSource);
    }

    @Override
    public Optional<Analysis> findLatestAnalysis(String articleId) {
        HotspotAnalysisPO po = analysisMapper.selectOne(new QueryWrapper<HotspotAnalysisPO>()
                .eq("article_id", articleId)
                .orderByDesc("input_revision")
                .orderByDesc("id")
                .last("LIMIT 1"));
        return Optional.ofNullable(po).map(this::toAnalysis);
    }

    @Override
    public Optional<EditorialOverride> findOverride(String articleId) {
        return Optional.ofNullable(overrideMapper.selectById(articleId)).map(this::toOverride);
    }

    @Override
    public Optional<Publication> findPublication(String articleId) {
        return Optional.ofNullable(publicationMapper.selectById(articleId)).map(this::toPublication);
    }

    @Override
    public List<String> listArticleIdsBySource(String sourceId) {
        return articleMapper.selectList(new QueryWrapper<HotspotArticlePO>()
                        .select("id")
                        .eq("source_id", sourceId))
                .stream()
                .map(HotspotArticlePO::getId)
                .toList();
    }

    @Override
    public Optional<Membership> findMembership(String articleId) {
        Map<String, Object> row = publicationMapper.selectMembership(articleId);
        if (row == null) {
            return Optional.empty();
        }
        return Optional.of(new Membership(asLong(row.get("factId")), asLong(row.get("storyId"))));
    }

    @Override
    public List<SeatMember> listSeatMembers(long factId) {
        List<SeatMember> members = new ArrayList<>();
        for (Map<String, Object> row : publicationMapper.selectSeatMembers(factId)) {
            Object bodyMode = row.get("bodyMode");
            Object sourceTier = row.get("sourceTier");
            members.add(new SeatMember(
                    asString(row.get("articleId")),
                    asString(row.get("sourceId")),
                    bodyMode == null ? BodyMode.SUMMARY : parse(BodyMode.class, String.valueOf(bodyMode)),
                    asDecimal(row.get("score")),
                    toInstant(asLocalDateTime(row.get("timelineAt"))),
                    asBoolean(row.get("seat")),
                    asBoolean(row.get("holds")),
                    sourceTier == null ? Tier.T2 : parse(Tier.class, String.valueOf(sourceTier)),
                    asString(row.get("publisherRole")),
                    asString(row.get("ownerEntityId")),
                    asString(row.get("factSubject"))));
        }
        return members;
    }

    @Override
    public void lockFacts(List<Long> factIds) {
        if (factIds == null) {
            return;
        }
        factIds.stream().filter(Objects::nonNull).distinct().sorted()
                .forEach(publicationMapper::lockFact);
    }

    @Override
    public void lockReportCandidatesShared() {
        publicationMapper.lockReportCandidatesShared();
    }

    @Override
    public void updateSeat(String articleId, boolean seat) {
        publicationMapper.updateSeat(articleId, seat);
    }

    @Override
    public void markGroupingComplete(String articleId, Instant groupedAt) {
        publicationMapper.markGroupingComplete(articleId,
                groupedAt == null ? null : LocalDateTime.ofInstant(groupedAt, ZoneOffset.UTC));
    }

    @Override
    public boolean hasSelectedState(String articleId) {
        return publicationMapper.countSelectedState(articleId) > 0;
    }

    @Override
    public Instant minFoldableTimelineForFact(long factId, String excludeArticleId) {
        return toInstant(publicationMapper.selectMinFoldableTimeline(factId, excludeArticleId));
    }

    @Override
    public void upsertPublication(Publication publication) {
        HotspotPublicationPO po = toPublicationPO(publication);
        if (publicationMapper.selectById(publication.getArticleId()) == null) {
            publicationMapper.insert(po);
        } else {
            publicationMapper.updateById(po);
        }
    }

    @Override
    public void upsertSearchDocument(String articleId, String title, String summary,
                                     String bodyText, String searchText) {
        HotspotSearchDocumentPO po = new HotspotSearchDocumentPO();
        po.setArticleId(articleId);
        po.setTitle(title);
        po.setSummary(summary);
        po.setBodyText(bodyText);
        po.setSearchText(searchText);
        po.setOwnerKey(articleId);
        po.setTitleText(title == null ? null
                : title.substring(0, Math.min(512, title.length())));
        po.setContentHash(sha256Hex(searchText));
        po.setUpdatedAt(LocalDateTime.now(ZoneOffset.UTC));
        if (searchDocumentMapper.selectById(articleId) == null) {
            searchDocumentMapper.insert(po);
        } else {
            searchDocumentMapper.updateById(po);
        }
    }

    @Override
    public void deleteSearchDocument(String articleId) {
        searchDocumentMapper.deleteById(articleId);
    }

    @Override
    public Optional<Instant> findFirstSelectedLedgerUpsertAt(String articleId) {
        return Optional.ofNullable(toInstant(publicationMapper.selectFirstSelectedUpsertAt(articleId)));
    }

    @Override
    public boolean hasDailyReportForWindowWithoutArticle(String articleId, LocalDate day, Instant effectiveAt) {
        return publicationMapper.countDailyReportsMissingArticle(articleId, day.toString(),
                day.plusDays(1).toString(), utc(effectiveAt)) > 0;
    }

    @Override
    public void incrementCacheVersion(String scope) {
        cacheVersionMapper.increment(scope);
    }

    private Article toArticle(HotspotArticlePO po) {
        return Article.builder()
                .id(po.getId())
                .sourceId(po.getSourceId())
                .identityKey(po.getIdentityKey())
                .url(po.getUrl())
                .title(po.getTitle())
                .author(po.getAuthor())
                .language(po.getLanguage())
                .publishedAt(toInstant(po.getPublishedAt()))
                .publishedAtClaim(toInstant(po.getPublishedAtClaim()))
                .publicationTime(po.getPublicationTime())
                .discoveredAt(toInstant(po.getDiscoveredAt()))
                .sourceUpdatedAt(toInstant(po.getSourceUpdatedAt()))
                .timelineAt(toInstant(po.getTimelineAt()))
                .backfill(Boolean.TRUE.equals(po.getBackfill()))
                .backfillReason(po.getBackfillReason())
                .revision(po.getRevision() == null ? 1 : po.getRevision())
                .contentHash(po.getContentHash())
                .excerpt(po.getExcerpt())
                .bodyText(po.getBodyText())
                .bodyHtml(po.getBodyHtml())
                .bodyStatus(parse(BodyStatus.class, po.getBodyStatus()))
                .media(po.getMedia())
                .xPost(po.getXPost())
                .xArticle(po.getXArticle())
                .raw(po.getRaw())
                .cover(po.getCover())
                .groupedAt(toInstant(po.getGroupedAt()))
                .processingState(parse(ProcessingState.class, po.getProcessingState()))
                .processingError(po.getProcessingError())
                .processingQueuedAt(toInstant(po.getProcessingQueuedAt()))
                .processingAttempts(po.getProcessingAttempts() == null ? 0 : po.getProcessingAttempts())
                .processingRetryAt(toInstant(po.getProcessingRetryAt()))
                .processingAttemptTag(po.getProcessingAttemptTag())
                .groupingStatus(parse(GroupingStatus.class, po.getGroupingStatus()))
                .groupingReceiptId(po.getGroupingReceiptId())
                .groupingError(po.getGroupingError())
                .selectionAddsValue(po.getSelectionAddsValue())
                .selectionValueReason(po.getSelectionValueReason())
                .createdAt(toInstant(po.getCreatedAt()))
                .updatedAt(toInstant(po.getUpdatedAt()))
                .build();
    }

    private Source toSource(HotspotSourcePO po) {
        return Source.builder()
                .id(po.getId())
                .name(po.getName())
                .kind(parse(SourceKind.class, po.getKind()))
                .config(po.getConfig())
                .tags(po.getTags())
                .ownerEntityId(po.getOwnerEntityId())
                .tier(parse(Tier.class, po.getTier()))
                .selectionClass(po.getSelectionClass())
                .participationMode(parse(ParticipationMode.class, po.getParticipationMode()))
                .signalGroupId(po.getSignalGroupId())
                .uses(po.getUses())
                .intervalMinutes(po.getIntervalMinutes() == null ? 30 : po.getIntervalMinutes())
                .siteFulltext(Boolean.TRUE.equals(po.getSiteFulltext()))
                .syndicateFulltext(Boolean.TRUE.equals(po.getSyndicateFulltext()))
                .enabled(Boolean.TRUE.equals(po.getEnabled()))
                .health(parse(SourceHealth.class, po.getHealth()))
                .failCount(po.getFailCount() == null ? 0 : po.getFailCount())
                .lastFetchAt(toInstant(po.getLastFetchAt()))
                .lastOkAt(toInstant(po.getLastOkAt()))
                .lastError(po.getLastError())
                .cursor(po.getCursor())
                .nextFetchAt(toInstant(po.getNextFetchAt()))
                .iconUrl(po.getIconUrl())
                .iconCheckedAt(toInstant(po.getIconCheckedAt()))
                .createdAt(toInstant(po.getCreatedAt()))
                .updatedAt(toInstant(po.getUpdatedAt()))
                .build();
    }

    private Analysis toAnalysis(HotspotAnalysisPO po) {
        return Analysis.builder()
                .id(po.getId())
                .articleId(po.getArticleId())
                .inputRevision(po.getInputRevision() == null ? 0 : po.getInputRevision())
                .origin(parse(AnalysisOrigin.class, po.getOrigin()))
                .model(po.getModel())
                .promptVersion(po.getPromptVersion())
                .receiptIds(po.getReceiptIds())
                .relevance(parse(Relevance.class, po.getRelevance()))
                .category(po.getCategory())
                .tags(po.getTags())
                .subjects(po.getSubjects())
                .titleZh(po.getTitleZh())
                .summaryZh(po.getSummaryZh())
                .reasonZh(po.getReasonZh())
                .score(po.getScore())
                .selected(po.getSelected())
                .output(po.getOutput())
                .createdAt(toInstant(po.getCreatedAt()))
                .build();
    }

    private EditorialOverride toOverride(HotspotEditorialOverridePO po) {
        return EditorialOverride.builder()
                .articleId(po.getArticleId())
                .fields(po.getFields())
                .visibility(parse(Visibility.class, po.getVisibility()))
                .reason(po.getReason())
                .version(po.getVersion() == null ? 1 : po.getVersion())
                .updatedBy(po.getUpdatedBy())
                .updatedAt(toInstant(po.getUpdatedAt()))
                .build();
    }

    private Publication toPublication(HotspotPublicationPO po) {
        return Publication.builder()
                .articleId(po.getArticleId())
                .analysisId(po.getAnalysisId())
                .revision(po.getRevision() == null ? 1 : po.getRevision())
                .visibility(parse(Visibility.class, po.getVisibility()))
                .eligible(Boolean.TRUE.equals(po.getEligible()))
                .selected(Boolean.TRUE.equals(po.getSelected()))
                .seat(Boolean.TRUE.equals(po.getSeat()))
                .selectionCandidate(Boolean.TRUE.equals(po.getSelectionCandidate()))
                .title(po.getTitle())
                .originalTitle(po.getOriginalTitle())
                .summary(po.getSummary())
                .reason(po.getReason())
                .category(po.getCategory())
                .tags(po.getTags())
                .score(po.getScore())
                .sourceId(po.getSourceId())
                .channel(parse(PublicationChannel.class, po.getChannel()))
                .firstParty(Boolean.TRUE.equals(po.getFirstParty()))
                .url(po.getUrl())
                .publishedAt(toInstant(po.getPublishedAt()))
                .discoveredAt(toInstant(po.getDiscoveredAt()))
                .timelineAt(toInstant(po.getTimelineAt()))
                .sortAt(toInstant(po.getSortAt()))
                .backfill(Boolean.TRUE.equals(po.getBackfill()))
                .selectedReadyAt(toInstant(po.getSelectedReadyAt()))
                .visibleAfter(toInstant(po.getVisibleAfter()))
                .bodyMode(parse(BodyMode.class, po.getBodyMode()))
                .suppressOriginal(Boolean.TRUE.equals(po.getSuppressOriginal()))
                .strippedImages(po.getStrippedImages())
                .syndicate(Boolean.TRUE.equals(po.getSyndicate()))
                .indexable(Boolean.TRUE.equals(po.getIndexable()))
                .seoIndexedAt(toInstant(po.getSeoIndexedAt()))
                .seoExcludedAt(toInstant(po.getSeoExcludedAt()))
                .storyId(po.getStoryId())
                .factId(po.getFactId())
                .searchText(po.getSearchText())
                .updatedAt(toInstant(po.getUpdatedAt()))
                .build();
    }

    private HotspotPublicationPO toPublicationPO(Publication p) {
        HotspotPublicationPO po = new HotspotPublicationPO();
        po.setArticleId(p.getArticleId());
        po.setAnalysisId(p.getAnalysisId());
        po.setRevision(p.getRevision());
        po.setVisibility(p.getVisibility() == null ? null : p.getVisibility().value());
        po.setEligible(p.isEligible());
        po.setSelected(p.isSelected());
        po.setSeat(p.isSeat());
        po.setSelectionCandidate(p.isSelectionCandidate());
        po.setTitle(p.getTitle());
        po.setOriginalTitle(p.getOriginalTitle());
        po.setSummary(p.getSummary());
        po.setReason(p.getReason());
        po.setCategory(p.getCategory());
        po.setTags(p.getTags());
        po.setScore(p.getScore());
        po.setSourceId(p.getSourceId());
        po.setChannel(p.getChannel() == null ? null : p.getChannel().value());
        po.setFirstParty(p.isFirstParty());
        po.setUrl(p.getUrl());
        po.setPublishedAt(utc(p.getPublishedAt()));
        po.setDiscoveredAt(utc(p.getDiscoveredAt()));
        po.setTimelineAt(utc(p.getTimelineAt()));
        po.setSortAt(utc(p.getSortAt()));
        po.setBackfill(p.isBackfill());
        po.setSelectedReadyAt(utc(p.getSelectedReadyAt()));
        po.setVisibleAfter(utc(p.getVisibleAfter()));
        po.setBodyMode(p.getBodyMode() == null ? null : p.getBodyMode().value());
        po.setSuppressOriginal(p.isSuppressOriginal());
        po.setStrippedImages(p.getStrippedImages());
        po.setSyndicate(p.isSyndicate());
        po.setIndexable(p.isIndexable());
        po.setSeoIndexedAt(utc(p.getSeoIndexedAt()));
        po.setSeoExcludedAt(utc(p.getSeoExcludedAt()));
        po.setStoryId(p.getStoryId());
        po.setFactId(p.getFactId());
        po.setSearchText(p.getSearchText() == null ? "" : p.getSearchText());
        po.setUpdatedAt(utc(p.getUpdatedAt()));
        return po;
    }

    private static LocalDateTime utc(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant toInstant(LocalDateTime time) {
        return time == null ? null : time.toInstant(ZoneOffset.UTC);
    }

    private static Long asLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        return Long.parseLong(String.valueOf(value));
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static BigDecimal asDecimal(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        return new BigDecimal(String.valueOf(value));
    }

    private static boolean asBoolean(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof Boolean flag) {
            return flag;
        }
        if (value instanceof Number number) {
            return number.intValue() != 0;
        }
        return Boolean.parseBoolean(String.valueOf(value)) || "1".equals(String.valueOf(value));
    }

    private static LocalDateTime asLocalDateTime(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LocalDateTime time) {
            return time;
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toLocalDateTime();
        }
        return LocalDateTime.parse(String.valueOf(value).replace(' ', 'T'));
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String value) {
        if (value == null) {
            return null;
        }
        for (E constant : type.getEnumConstants()) {
            try {
                Object wire = constant.getClass().getMethod("value").invoke(constant);
                if (value.equals(wire)) {
                    return constant;
                }
            } catch (ReflectiveOperationException ignored) {
                // fall through
            }
            if (constant.name().equalsIgnoreCase(value)) {
                return constant;
            }
        }
        throw new IllegalArgumentException("unknown " + type.getSimpleName() + ": " + value);
    }

    private static String sha256Hex(String text) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest((text == null ? "" : text).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
