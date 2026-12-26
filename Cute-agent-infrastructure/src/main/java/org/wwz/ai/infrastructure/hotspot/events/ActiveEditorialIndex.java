package org.wwz.ai.infrastructure.hotspot.events;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Autowired;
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
import org.wwz.ai.types.hotspot.enums.Tier;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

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
    private static final Duration REFRESH_INTERVAL = Duration.ofMinutes(1);

    private final HotspotEventRepository events;
    private final HotspotContentRepository content;
    private final HotspotPublicationRepository publications;
    private final HotspotIndustryPack industry;
    private final HotspotProperties properties;
    private final Map<Long, IndexedFact> facts = new ConcurrentHashMap<>();
    private final Map<Long, StoryCandidate> stories = new ConcurrentHashMap<>();
    private volatile Instant loadedAt;
    private volatile boolean loaded;

    public ActiveEditorialIndex(HotspotEventRepository events,
                                HotspotContentRepository content,
                                HotspotPublicationRepository publications,
                                HotspotIndustryPack industry) {
        this(events, content, publications, industry, new HotspotProperties());
    }

    @Autowired
    public ActiveEditorialIndex(HotspotEventRepository events,
                                HotspotContentRepository content,
                                HotspotPublicationRepository publications,
                                HotspotIndustryPack industry,
                                HotspotProperties properties) {
        this.events = events;
        this.content = content;
        this.publications = publications;
        this.industry = industry;
        this.properties = properties;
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
        if (fact == null) {
            return;
        }
        IndexedFact previous = facts.put(fact.getFactId(), fact);
        if (previous != null && previous.getStoryId() != fact.getStoryId()) {
            recomputeStory(previous.getStoryId());
        }
        recomputeStory(fact.getStoryId());
    }

    @Override
    public void removeFact(long factId) {
        IndexedFact removed = facts.remove(factId);
        if (removed != null) {
            recomputeStory(removed.getStoryId());
        } else {
            stories.entrySet().removeIf(entry -> entry.getValue().getCoreFactId() == factId);
        }
    }

    @Override
    public void invalidateFact(long factId) {
        facts.remove(factId);
        stories.entrySet().removeIf(entry -> entry.getValue().getCoreFactId() == factId);
        loaded = false;
    }

    @Override
    public void invalidateStory(long storyId) {
        stories.remove(storyId);
        loaded = false;
    }

    private void recomputeStory(long storyId) {
        if (storyId <= 0) {
            return;
        }
        List<IndexedFact> members = facts.values().stream()
                .filter(fact -> fact.getStoryId() == storyId)
                .sorted(Comparator.comparingLong(IndexedFact::getFactId))
                .toList();
        if (members.isEmpty()) {
            stories.remove(storyId);
            return;
        }
        IndexedFact core = pickCore(members);
        stories.put(storyId, StoryCandidate.builder()
                .storyId(storyId)
                .coreFactId(core.getFactId())
                .evidenceVersion(core.getEvidenceVersion())
                .coreSignature(core.getSignature())
                .repSigs(core.getRepSigs())
                .centroid(core.getCentroid())
                .repVecs(core.getRepVecs())
                .minMs(core.getMinMs())
                .maxMs(core.getMaxMs())
                .sourceCount(core.getSourceCount())
                .firstParty(core.isFirstParty())
                .launch(core.isLaunch())
                .dateOnly(core.isDateOnly())
                .selected(core.isSelected())
                .build());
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
            nextStories.put(story.getId(), StoryCandidate.builder()
                    .storyId(story.getId())
                    .coreFactId(core.getFactId())
                    .evidenceVersion(core.getEvidenceVersion())
                    .coreSignature(core.getSignature())
                    .repSigs(core.getRepSigs())
                    .centroid(core.getCentroid())
                    .repVecs(core.getRepVecs())
                    .minMs(core.getMinMs())
                    .maxMs(core.getMaxMs())
                    .sourceCount(core.getSourceCount())
                    .firstParty(core.isFirstParty())
                    .launch(core.isLaunch())
                    .dateOnly(core.isDateOnly())
                    .selected(core.isSelected())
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
            if ("mention".equalsIgnoreCase(membership.role())) {
                continue;
            }
            Optional<Article> articleOpt = content.findArticleById(membership.articleId());
            if (articleOpt.isEmpty()) {
                continue;
            }
            Article article = articleOpt.get();
            if (article.isBackfill() && (article.getPublishedAt() == null
                    || (article.getDiscoveredAt() != null
                    && article.getDiscoveredAt().isAfter(article.getPublishedAt().plus(Duration.ofHours(48)))))) {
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
            if (article.getPublishedAt() != null || article.getDiscoveredAt() != null) {
                times.add((article.getPublishedAt() != null
                        ? article.getPublishedAt() : article.getDiscoveredAt()).toEpochMilli());
            }
            Source memberSource = publications.findSource(article.getSourceId()).orElse(null);
            firstParty |= memberSource != null && memberSource.getTier() == Tier.T1;
            selected |= publication.isPresent() && publication.get().isSelected();
            dateOnly &= article.getPublishedAt() != null
                    && article.getPublicationTime() != null
                    && !article.getPublicationTime().contains("T");
        }
        if (signatures.isEmpty()) {
            return null;
        }
        signatures.sort(Comparator.comparing(CanonicalSignature::getId,
                Comparator.nullsLast(String::compareTo)));
        List<CanonicalSignature> repSigs = List.copyOf(
                signatures.subList(0, Math.min(8, signatures.size())));
        CanonicalSignature primary = GroupingPolicy.primaryRepSignature(repSigs);
        if (primary == null) {
            return null;
        }
        Int8Vector centroid = factVector != null ? factVector : Int8VectorCodec.average(vectors);
        return IndexedFact.builder()
                .factId(fact.id())
                .storyId(fact.storyId() == null ? 0L : fact.storyId())
                .evidenceVersion(1 + sources.size() + (firstParty ? 1 : 0))
                .factTitle(fact.title())
                .signature(primary)
                .repSigs(repSigs)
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

    @Override
    public GroupingPolicy.PreFilterSets preFilterSets(Instant now) {
        long cutoff7d = now.minus(Duration.ofDays(7)).toEpochMilli();
        long cutoff14d = now.minus(Duration.ofDays(14)).toEpochMilli();
        Set<String> entities = new LinkedHashSet<>();
        Set<String> proper = new LinkedHashSet<>();
        Set<String> slots = new LinkedHashSet<>();
        Map<String, Integer> zhCounts = new HashMap<>();
        for (IndexedFact fact : facts.values()) {
            if (fact.getMaxMs() != null && fact.getMaxMs() < cutoff14d) {
                continue;
            }
            boolean in7d = fact.getMaxMs() == null || fact.getMaxMs() >= cutoff7d;
            for (CanonicalSignature sig : GroupingPolicy.repSignatures(fact)) {
                if (sig == null) {
                    continue;
                }
                if (sig.getEntities() != null) {
                    entities.addAll(sig.getEntities());
                }
                if (sig.getSlotTokens() != null) {
                    for (String token : sig.getSlotTokens()) {
                        if (token.startsWith("PV:") || token.startsWith("P:")
                                || token.startsWith("A:") || token.startsWith("B:")) {
                            slots.add(token);
                        }
                    }
                }
                if (!in7d) {
                    continue;
                }
                if (sig.getRawProper() != null) {
                    proper.addAll(sig.getRawProper());
                }
                if (sig.getTitleZh() != null) {
                    for (String bigram : sig.getTitleZh()) {
                        zhCounts.merge(bigram, 1, Integer::sum);
                    }
                }
            }
        }
        Set<String> discZh = new LinkedHashSet<>();
        for (Map.Entry<String, Integer> entry : zhCounts.entrySet()) {
            if (entry.getValue() <= 25) {
                discZh.add(entry.getKey());
            }
        }
        return new GroupingPolicy.PreFilterSets(Set.copyOf(entities), Set.copyOf(proper),
                Set.copyOf(slots), Set.copyOf(discZh));
    }

    private CanonicalSignature signatureOf(Article article, FactRecord fact, String role) {
        Analysis analysis = content.findLatestAnalysis(article.getId()).orElse(null);
        if (analysis != null && isComposite(analysis)) {
            return null;
        }
        Source source = publications.findSource(article.getSourceId()).orElse(null);
        JSONObject output = analysis == null || analysis.getOutput() == null
                ? null : JSON.parseObject(JSON.toJSONString(analysis.getOutput()));
        JSONObject post = article.getXPost() == null
                ? null : JSON.parseObject(JSON.toJSONString(article.getXPost()));
        SignatureInput.XPostRef xPost = post == null ? null : SignatureInput.XPostRef.builder()
                .tweetId(post.getString("tweetId"))
                .replyTo(post.getString("replyTo"))
                .quotedTweetId(post.getJSONObject("quoted") == null ? null
                        : post.getJSONObject("quoted").getString("tweetId"))
                .build();
        String scope = output == null || Analysis.analysisScope(output) == null
                ? "single" : Analysis.analysisScope(output);
        SignatureInput input = SignatureInput.builder()
                .id(article.getId())
                .title(article.getTitle())
                .titleZh(analysis == null ? null : analysis.getTitleZh())
                .summaryZh(analysis == null ? null : analysis.getSummaryZh())
                .bodyHead(head(firstNonBlank(article.getBodyText(), article.getExcerpt()), 300))
                .url(article.getUrl())
                .sourceId(article.getSourceId())
                .sourceName(source == null ? null : source.getName())
                .firstParty(source != null && source.getTier() == Tier.T1)
                .scope(scope)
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
                .publicationTime(article.getPublicationTime())
                .xPost(xPost)
                .build();
        GroupingPack pack = industry == null ? GroupingPack.empty() : industry.getGroupingPack();
        return TextSignature.extract(input, pack);
    }

    private Map<String, Int8Vector> vectors(String kind, Instant since) {
        Map<String, Int8Vector> out = new HashMap<>();
        String model = properties.getEmbedding().getModel();
        for (EmbeddingRecord record : events.listEmbeddingsSince(kind, since)) {
            if (record.model() != null && !record.model().isBlank()
                    && !record.model().equals(model)) {
                continue;
            }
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

    private static boolean isComposite(Analysis analysis) {
        if (analysis.getOutput() == null) {
            return false;
        }
        JSONObject output = JSON.parseObject(JSON.toJSONString(analysis.getOutput()));
        return output != null && "composite".equalsIgnoreCase(Analysis.analysisScope(output));
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    private static List<String> strings(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        return List.of();
    }
}
