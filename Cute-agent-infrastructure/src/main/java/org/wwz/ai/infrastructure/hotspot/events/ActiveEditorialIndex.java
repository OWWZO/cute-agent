package org.wwz.ai.infrastructure.hotspot.events;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.content.HotspotContentRepository;
import org.wwz.ai.domain.hotspot.events.GroupingPack;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy;
import org.wwz.ai.domain.hotspot.events.CanonicalSignature;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.IndexedFact;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.StoryCandidate;
import org.wwz.ai.domain.hotspot.events.HotspotEditorialIndexPort;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.EmbeddingRecord;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.FactArticleRecord;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.FactRecord;
import org.wwz.ai.domain.hotspot.events.Int8Vector;
import org.wwz.ai.domain.hotspot.events.Int8VectorCodec;
import org.wwz.ai.domain.hotspot.events.SignatureInput;
import org.wwz.ai.domain.hotspot.events.TextSignature;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.model.Analysis;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.model.Publication;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.model.Story;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;
import org.wwz.ai.types.hotspot.enums.Visibility;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 60 天活跃窗口 + 5 天缓冲的内存事件索引；冷启动从数据库和 int8 embedding 解码。
 */
@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class ActiveEditorialIndex implements HotspotEditorialIndexPort {

    public static final int ACTIVE_DAYS = 60;
    public static final int BUFFER_DAYS = 5;
    private static final Duration REFRESH_INTERVAL = Duration.ofMinutes(5);

    private final HotspotEventRepository events;
    private final HotspotContentRepository content;
    private final HotspotPublicationRepository publications;
    private final HotspotIndustryPack industry;
    private final Map<Long, IndexedFact> facts = new ConcurrentHashMap<>();
    private final Map<Long, StoryCandidate> stories = new ConcurrentHashMap<>();
    private volatile Instant loadedAt;
    private volatile boolean loaded;

    public ActiveEditorialIndex(HotspotEventRepository events,
                                HotspotContentRepository content,
                                HotspotPublicationRepository publications,
                                HotspotIndustryPack industry) {
        this.events = events;
        this.content = content;
        this.publications = publications;
        this.industry = industry;
    }

    @Override
    public List<IndexedFact> activeFacts(Instant now) {
        ensureFresh(now);
        long cutoff = now.minus(Duration.ofDays(ACTIVE_DAYS + BUFFER_DAYS)).toEpochMilli();
        return facts.values().stream()
                .filter(fact -> fact.getMaxMs() == null || fact.getMaxMs() >= cutoff)
                .sorted(Comparator.comparingLong(IndexedFact::getFactId))
                .toList();
    }

    @Override
    public List<StoryCandidate> activeStories(Instant now) {
        ensureFresh(now);
        long cutoff = now.minus(Duration.ofDays(ACTIVE_DAYS + BUFFER_DAYS)).toEpochMilli();
        return stories.values().stream()
                .filter(story -> story.getMaxMs() == null || story.getMaxMs() >= cutoff)
                .sorted(Comparator.comparingLong(StoryCandidate::getStoryId))
                .toList();
    }

    @Override
    public void upsert(IndexedFact fact) {
        if (fact != null) {
            facts.put(fact.getFactId(), fact);
        }
    }

    @Override
    public void removeFact(long factId) {
        facts.remove(factId);
        stories.entrySet().removeIf(entry -> entry.getValue().getCoreFactId() == factId);
    }

    public synchronized void refresh(Instant now) {
        Instant cutoff = now.minus(Duration.ofDays(ACTIVE_DAYS + BUFFER_DAYS));
        Map<String, Int8Vector> articleVectors = vectors("article", cutoff);
        Map<String, Int8Vector> factVectors = vectors("fact", cutoff);
        Map<String, Int8Vector> storyVectors = vectors("story", cutoff);
        Map<Long, IndexedFact> nextFacts = new LinkedHashMap<>();
        for (FactRecord fact : events.listFactsSince(cutoff)) {
            IndexedFact indexed = indexFact(fact, articleVectors, factVectors.get(String.valueOf(fact.id())));
            if (indexed != null) {
                nextFacts.put(indexed.getFactId(), indexed);
            }
        }
        Map<Long, StoryCandidate> nextStories = new LinkedHashMap<>();
        for (Story story : events.listActiveStories()) {
            List<IndexedFact> members = new ArrayList<>();
            for (Long factId : events.listFactIdsByStory(story.getId())) {
                IndexedFact fact = nextFacts.get(factId);
                if (fact != null) {
                    members.add(fact);
                }
            }
            if (members.isEmpty()) {
                continue;
            }
            IndexedFact core = pickCore(members);
            List<Int8Vector> vectors = members.stream()
                    .map(IndexedFact::getCentroid)
                    .filter(java.util.Objects::nonNull)
                    .toList();
            Int8Vector storyVec = storyVectors.get(String.valueOf(story.getId()));
            if (storyVec == null && !vectors.isEmpty()) {
                storyVec = Int8VectorCodec.average(vectors);
            }
            nextStories.put(story.getId(), StoryCandidate.builder()
                    .storyId(story.getId())
                    .coreFactId(core.getFactId())
                    .coreSignature(core.getSignature())
                    .centroid(storyVec)
                    .repVecs(mergeVectors(members, 5))
                    .minMs(members.stream().map(IndexedFact::getMinMs)
                            .filter(java.util.Objects::nonNull).min(Long::compare).orElse(null))
                    .maxMs(members.stream().map(IndexedFact::getMaxMs)
                            .filter(java.util.Objects::nonNull).max(Long::compare).orElse(null))
                    .sourceCount(members.stream().mapToInt(IndexedFact::getSourceCount).max().orElse(1))
                    .firstParty(members.stream().anyMatch(IndexedFact::isFirstParty))
                    .launch(members.stream().anyMatch(IndexedFact::isLaunch))
                    .dateOnly(members.stream().allMatch(IndexedFact::isDateOnly))
                    .selected(members.stream().anyMatch(IndexedFact::isSelected))
                    .build());
        }
        facts.clear();
        facts.putAll(nextFacts);
        stories.clear();
        stories.putAll(nextStories);
        loadedAt = now;
        loaded = true;
    }

    private synchronized void ensureFresh(Instant now) {
        if (!loaded || loadedAt == null || loadedAt.isBefore(now.minus(REFRESH_INTERVAL))
                || loadedAt.isAfter(now.plusSeconds(5))) {
            refresh(now);
        }
    }

    private IndexedFact indexFact(FactRecord fact, Map<String, Int8Vector> articleVectors,
                                  Int8Vector factVector) {
        List<FactArticleRecord> memberships = events.listFactArticlesForFacts(List.of(fact.id()));
        List<Int8Vector> vectors = new ArrayList<>();
        List<CanonicalSignature> signatures = new ArrayList<>();
        Set<String> sources = new LinkedHashSet<>();
        List<Long> times = new ArrayList<>();
        boolean firstParty = false;
        boolean selected = false;
        boolean dateOnly = true;
        for (FactArticleRecord membership : memberships) {
            Optional<Article> articleOpt = content.findArticleById(membership.articleId());
            if (articleOpt.isEmpty()) {
                continue;
            }
            Article article = articleOpt.get();
            if (article.isBackfill()) {
                continue;
            }
            Optional<Publication> publication = publications.findPublication(article.getId());
            if (publication.isPresent() && publication.get().getVisibility() == Visibility.WITHDRAWN) {
                continue;
            }
            CanonicalSignature signature = signatureOf(article, fact, membership.role());
            if (signature == null) {
                continue;
            }
            signatures.add(signature);
            Int8Vector vector = articleVectors.get(article.getId());
            if (vector != null) {
                vectors.add(vector);
            }
            sources.add(article.getSourceId());
            if (article.getTimelineAt() != null) {
                times.add(article.getTimelineAt().toEpochMilli());
            }
            boolean articleFirstParty = publication.isPresent() && publication.get().isFirstParty();
            firstParty |= articleFirstParty;
            selected |= publication.isPresent() && publication.get().isSelected();
            dateOnly &= article.getPublishedAt() != null && article.getPublicationTime() == null;
        }
        if (signatures.isEmpty()) {
            return null;
        }
        signatures.sort(Comparator.comparing(CanonicalSignature::getId,
                Comparator.nullsLast(String::compareTo)));
        CanonicalSignature primary = signatures.get(0);
        Int8Vector centroid = factVector != null ? factVector : Int8VectorCodec.average(vectors);
        return IndexedFact.builder()
                .factId(fact.id())
                .storyId(fact.storyId() == null ? 0L : fact.storyId())
                .factTitle(fact.title())
                .signature(primary)
                .centroid(centroid)
                .repVecs(List.copyOf(vectors.subList(0, Math.min(5, vectors.size()))))
                .minMs(times.isEmpty() ? null : times.stream().min(Long::compare).orElse(null))
                .maxMs(times.isEmpty() ? null : times.stream().max(Long::compare).orElse(null))
                .sourceCount(sources.size())
                .firstParty(firstParty)
                .launch(primary.getAction() == org.wwz.ai.domain.hotspot.events.ActionClass.LAUNCH)
                .dateOnly(dateOnly)
                .selected(selected)
                .build();
    }

    private CanonicalSignature signatureOf(Article article, FactRecord fact, String role) {
        Analysis analysis = content.findLatestAnalysis(article.getId()).orElse(null);
        Source source = publications.findSource(article.getSourceId()).orElse(null);
        SignatureInput input = SignatureInput.builder()
                .id(article.getId())
                .title(article.getTitle())
                .titleZh(analysis == null ? null : analysis.getTitleZh())
                .summaryZh(analysis == null ? null : analysis.getSummaryZh())
                .bodyHead(head(article.getBodyText(), 600))
                .url(article.getUrl())
                .sourceId(article.getSourceId())
                .sourceName(source == null ? null : source.getName())
                .firstParty(source != null && source.getOwnerEntityId() != null)
                .scope("single")
                .subjects(analysis == null || analysis.getSubjects() == null ? List.of()
                        : strings(analysis.getSubjects()))
                .factFrame(SignatureInput.FactFrame.builder()
                        .subject(fact.subject())
                        .action(fact.action())
                        .object(fact.object())
                        .occurredAt(fact.occurredAt() == null ? null : fact.occurredAt().toString())
                        .build())
                .publishedAt(article.getPublishedAt())
                .discoveredAt(article.getDiscoveredAt())
                .publicationTime(article.getPublicationTime() == null ? null
                        : article.getPublicationTime().toString())
                .build();
        GroupingPack pack = industry == null ? GroupingPack.empty() : industry.getGroupingPack();
        return TextSignature.extract(input, pack);
    }

    private Map<String, Int8Vector> vectors(String kind, Instant since) {
        Map<String, Int8Vector> out = new HashMap<>();
        for (EmbeddingRecord record : events.listEmbeddingsSince(kind, since)) {
            Int8Vector vector = Int8VectorCodec.decode(record.vecI8());
            if (vector != null) {
                out.putIfAbsent(record.refId(), vector);
            }
        }
        return out;
    }

    private static IndexedFact pickCore(List<IndexedFact> members) {
        return members.stream()
                .min(Comparator.comparing((IndexedFact f) -> !f.isLaunch())
                        .thenComparing(f -> !f.isFirstParty())
                        .thenComparing(Comparator.comparingInt(IndexedFact::getSourceCount).reversed())
                        .thenComparing(IndexedFact::isDateOnly)
                        .thenComparingLong(IndexedFact::getFactId))
                .orElseThrow();
    }

    private static List<Int8Vector> mergeVectors(List<IndexedFact> members, int limit) {
        List<Int8Vector> out = new ArrayList<>();
        for (IndexedFact fact : members) {
            if (out.size() >= limit) {
                break;
            }
            if (fact.getCentroid() != null) {
                out.add(fact.getCentroid());
            }
            if (fact.getRepVecs() != null) {
                for (Int8Vector vector : fact.getRepVecs()) {
                    if (out.size() >= limit) {
                        break;
                    }
                    out.add(vector);
                }
            }
        }
        return List.copyOf(out);
    }

    private static String head(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static List<String> strings(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        return List.of();
    }
}
