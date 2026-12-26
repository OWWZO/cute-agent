package org.wwz.ai.application.hotspot.events;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.application.hotspot.publication.HotspotPublicationService;
import org.wwz.ai.application.hotspot.job.HotspotQueues;
import org.wwz.ai.domain.hotspot.content.HotspotContentRepository;
import org.wwz.ai.domain.hotspot.events.ActionClass;
import org.wwz.ai.domain.hotspot.events.CanonicalSignature;
import org.wwz.ai.domain.hotspot.events.ConflictLevel;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.GrayDecision;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.GrayMode;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.GrayVerdict;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.IndexedFact;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.PreFilterSets;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.ScoredCandidate;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.StoryCandidate;
import org.wwz.ai.domain.hotspot.events.HotspotEditorialIndexPort;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.FactArticleRecord;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.FactRecord;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.GroupingDecisionRecord;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.RelatedFact;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.SignalAttemptCount;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.SignalFactUpgrade;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.SignalJudgement;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.StorySignalRecord;
import org.wwz.ai.domain.hotspot.events.Int8Vector;
import org.wwz.ai.domain.hotspot.events.Int8VectorCodec;
import org.wwz.ai.domain.hotspot.events.SignatureInput;
import org.wwz.ai.domain.hotspot.events.TextSignature;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;
import org.wwz.ai.domain.hotspot.model.Analysis;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.model.Publication;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.model.Story;
import org.wwz.ai.domain.hotspot.provider.HotspotEmbeddingPort;
import org.wwz.ai.domain.hotspot.provider.HotspotModelPort;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;
import org.wwz.ai.types.hotspot.enums.FactRole;
import org.wwz.ai.types.hotspot.enums.GroupingStatus;
import org.wwz.ai.types.hotspot.enums.ParticipationMode;
import org.wwz.ai.types.hotspot.enums.ProcessingState;
import org.wwz.ai.types.hotspot.enums.Relevance;
import org.wwz.ai.types.hotspot.enums.StoryOrigin;
import org.wwz.ai.types.hotspot.enums.Tier;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import java.time.Instant;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 事实/事件归组：人工覆盖优先、冲突保护合并、灰区四分类、事件合并与旧公开 ID 别名。
 */
@Service
public class HotspotGroupingService {

    private static final String DEFAULT_EMBEDDING_MODEL = "default";
    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    /** 分析未通过的资料不会成为读者可见的精选。 */
    private static final HotspotSelectionValueService.Selection NOT_PASSED =
            new HotspotSelectionValueService.Selection(false, "未通过内容分析", null);
    private static final int SIGNAL_WAIT_HOURS = 48;
    private static final int SIGNAL_MAX_ENTRIES = 6000;
    private static final int SIGNAL_MAX_ATTEMPTS = 3;
    private static final int SIGNAL_MAX_LLM_BATCH = 10;
    private static final int SLOT_DF_CAP = 80;

    private final HotspotEventRepository events;
    private final HotspotContentRepository content;
    private final HotspotPublicationRepository publications;
    private final HotspotEditorialIndexPort index;
    private final HotspotModelPort modelPort;
    private final HotspotEmbeddingPort embeddingPort;
    private final HotspotIndustryPack industry;
    private final HotspotSelectionValueService selectionValue;
    private final HotspotPublicationService publicationService;
    private HotspotJobQueuePort queue;
    private final Map<String, ReentrantLock> articleLocks = new ConcurrentHashMap<>();
    private final SignalWaitingRing waitingRing =
            new SignalWaitingRing(SIGNAL_WAIT_HOURS, SIGNAL_MAX_ENTRIES, SIGNAL_MAX_ATTEMPTS);
    private final Object ringHydrateLock = new Object();
    private volatile boolean ringHydrated;
    private final ConcurrentLinkedQueue<SignalBatchRequest> pendingSignalBatches =
            new ConcurrentLinkedQueue<>();
    private final Object signalBatchLock = new Object();
    private ScheduledFuture<?> signalBatchFlush;
    private final ScheduledExecutorService signalBatchExecutor =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "hotspot-signal-batch");
                thread.setDaemon(true);
                return thread;
            });

    public HotspotGroupingService(HotspotEventRepository events,
                                  HotspotContentRepository content,
                                  HotspotPublicationRepository publications,
                                  HotspotEditorialIndexPort index,
                                  HotspotModelPort modelPort,
                                  HotspotEmbeddingPort embeddingPort,
                                  HotspotIndustryPack industry,
                                  HotspotSelectionValueService selectionValue,
                                  HotspotPublicationService publicationService) {
        this.events = events;
        this.content = content;
        this.publications = publications;
        this.index = index;
        this.modelPort = modelPort;
        this.embeddingPort = embeddingPort;
        this.industry = industry;
        this.selectionValue = selectionValue;
        this.publicationService = publicationService;
    }

    @Autowired(required = false)
    public void setQueue(HotspotJobQueuePort queue) {
        this.queue = queue;
    }

    @PreDestroy
    public void shutdownSignalBatches() {
        signalBatchExecutor.shutdownNow();
    }

    public void forgetWaiting(String articleId) {
        if (articleId != null) {
            waitingRing.remove(articleId);
        }
    }

    /**
     * 新事实或证据升级后，把 48 小时内仍未挂接、文字签名相近的讨论帖重新入队。
     */
    public int rematchSignals(long factId, String excludeArticleId) {
        if (queue == null || index == null) {
            return 0;
        }
        ensureWaitingRingHydrated();
        Instant now = Instant.now();
        IndexedFact fact = index.activeFacts(now).stream()
                .filter(candidate -> candidate.getFactId() == factId)
                .findFirst().orElse(null);
        if (fact == null) {
            return 0;
        }
        CanonicalSignature factSig = GroupingPolicy.primaryRepSignature(fact);
        if (factSig == null) {
            return 0;
        }
        Int8Vector factVec = fact.getCentroid() != null ? fact.getCentroid()
                : (fact.getRepVecs() != null && !fact.getRepVecs().isEmpty()
                ? fact.getRepVecs().get(0) : null);
        int evidenceVersion = fact.getEvidenceVersion() <= 0 ? 1 : fact.getEvidenceVersion();
        List<SignalWaitingRing.Entry> matched = waitingRing.findMatchesForFact(
                factId, evidenceVersion, factSig, factVec,
                GroupingPolicy.SIGNAL_MIN_COS, now.toEpochMilli());
        if (matched.isEmpty()) {
            return 0;
        }
        Set<String> stillWaiting = new LinkedHashSet<>(events.listUnattachedSignalArticleIds(
                now.minus(Duration.ofHours(SIGNAL_WAIT_HOURS)), SIGNAL_MAX_ENTRIES));
        int enqueued = 0;
        for (SignalWaitingRing.Entry entry : matched) {
            if (entry.articleId.equals(excludeArticleId)
                    || !stillWaiting.contains(entry.articleId)) {
                continue;
            }
            enqueueSignal(entry.articleId, "rematch:" + entry.articleId + ":" + factId);
            enqueued++;
        }
        return enqueued;
    }

    /**
     * 新挂接的 X 帖被回复或引用时，唤醒 48 小时内尚未挂接的讨论帖。
     */
    public int reclaimSignalReplies(String tweetId, String excludeArticleId) {
        if (queue == null || tweetId == null || tweetId.isBlank()) {
            return 0;
        }
        int enqueued = 0;
        for (String id : events.listUnattachedSignalReplies(
                tweetId, Instant.now().minus(Duration.ofHours(48)))) {
            if (id.equals(excludeArticleId)) {
                continue;
            }
            enqueueSignal(id, "reclaim:" + id + ":" + tweetId);
            enqueued++;
        }
        return enqueued;
    }

    private void enqueueSignal(String articleId, String dedupeKey) {
        queue.enqueue(HotspotQueues.EVENTS_GROUP_SIGNAL, dedupeKey,
                Map.of("articleId", articleId, "signalOnly", true), 1, 3, Instant.now());
    }

    public ProcessResult process(String articleId) {
        ReentrantLock lock = articleLocks.computeIfAbsent(articleId, key -> new ReentrantLock());
        lock.lock();
        try {
            Article article = content.findArticleById(articleId).orElse(null);
            if (article == null) {
                return ProcessResult.empty();
            }
            Source source = publications.findSource(article.getSourceId()).orElse(null);
            if (source == null || source.getParticipationMode() != ParticipationMode.EDITORIAL) {
                ProcessResult result = processSignal(article, source);
                publicationService.rebuild(articleId);
                return result;
            }
            ProcessResult result;
            try {
                result = processEditorial(article, source);
            } catch (SupersededException e) {
                return ProcessResult.empty();
            } catch (RuntimeException e) {
                if (retryable(e)) {
                    markArticle(article, GroupingStatus.PENDING, e.getMessage(), Instant.now(), null);
                } else {
                    markArticle(article, GroupingStatus.FAILED, e.getMessage(), Instant.now(), null);
                }
                publicationService.rebuild(articleId);
                throw e;
            }
            publicationService.rebuild(articleId);
            return result;
        } finally {
            lock.unlock();
        }
    }

    private ProcessResult processEditorial(Article article, Source source) {
        String articleId = article.getId();
        Article current = content.findArticleById(articleId).orElse(null);
        if (current == null || current.getRevision() != article.getRevision()) {
            throw new SupersededException();
        }
        Analysis analysis = content.findLatestAnalysis(articleId).orElse(null);
        Instant now = Instant.now();
        var override = events.findGroupingOverride(articleId);
        if (override.isPresent() && "standalone".equalsIgnoreCase(override.get().mode())) {
            events.deleteAutomaticMembership(articleId);
            events.deleteStorySignalsByArticle(articleId);
            events.updatePublicationGrouping(articleId, null, null);
            markArticle(article, GroupingStatus.COMPLETE, null, now,
                    HotspotSelectionValueService.MANUAL_SELECTION);
            return new ProcessResult(null, null, "standalone");
        }
        var manual = events.findManualMembership(articleId);
        if (manual.isPresent()) {
            return applyManual(article, manual.get(), now);
        }
        // 只有通过内容分析的资料才可能进入精选，其余一律记为“无新增价值”。
        if (analysis == null || analysis.getRelevance() != Relevance.PASS) {
            events.deleteAutomaticMembership(articleId);
            events.deleteStorySignalsByArticle(articleId);
            events.updatePublicationGrouping(articleId, null, null);
            markArticle(article, GroupingStatus.COMPLETE, null, now, NOT_PASSED);
            return new ProcessResult(null, null, "skipped");
        }
        JSONObject output = HotspotJson.payload(analysis.getOutput());
        String scope = Analysis.analysisScope(output);
        if (HotspotSelectionValueService.isHistorical(article)) {
            events.deleteAutomaticMembership(articleId);
            events.deleteStorySignalsByArticle(articleId);
            events.updatePublicationGrouping(articleId, null, null);
            HotspotSelectionValueService.Selection selection = selectionValue.evaluate(article, analysis,
                    source, publications.findOverride(articleId).orElse(null), null);
            markArticle(article, GroupingStatus.COMPLETE, null, now, selection);
            return new ProcessResult(null, null, "historical");
        }
        if ("unknown".equalsIgnoreCase(scope) && output.getJSONObject("fact") == null) {
            events.deleteAutomaticMembership(articleId);
            events.deleteStorySignalsByArticle(articleId);
            events.updatePublicationGrouping(articleId, null, null);
            markArticle(article, GroupingStatus.COMPLETE, null, now, NOT_PASSED);
            return new ProcessResult(null, null, "standalone");
        }
        if ("composite".equalsIgnoreCase(scope)) {
            events.deleteAutomaticMembership(articleId);
            events.deleteStorySignalsByArticle(articleId);
            events.updatePublicationGrouping(articleId, null, null);
            CanonicalSignature signature = signature(article, analysis, source, null);
            Embedding embedding = embed(article, analysis, false);
            if (embedding.vector() != null) {
                events.saveEmbedding("article", articleId, embedding.model(),
                        HotspotJson.sha256(embedding.text()), embedding.encoded(), now);
            }
            List<IndexedFact> recalled = recallFacts(signature, embedding.vector(), now, 8);
            List<ScoredCandidate> grayScored = recalled.stream().limit(5)
                    .map(fact -> new ScoredCandidate(fact.getFactId(), fact.getStoryId(),
                            0.8d, 0d, null, null))
                    .toList();
            GrayCall call = grayScored.isEmpty() ? null : callGray("FACT", article, analysis, grayScored,
                    grayScored.stream().map(candidate -> titleOfFact(recalled, candidate.factId())).toList());
            if (call != null && call.decisions() != null) {
                for (GrayCandidateDecision decision : call.decisions()) {
                    if (decision.factId() == null || decision.relation() == null
                            || "UNRELATED".equalsIgnoreCase(decision.relation())
                            || decision.confidence() < 0.8d) {
                        continue;
                    }
                    events.insertFactArticle(new FactArticleRecord(decision.factId(), articleId,
                            "mention", null, false, now));
                }
            }
            List<Map<String, Object>> candidates = candidateMaps(grayScored);
            if (call != null) {
                enrichCandidates(candidates, call, true);
            }
            var lateManual = events.findManualMembership(articleId);
            if (lateManual.isPresent()) {
                events.deleteAutomaticMembership(articleId);
                return applyManual(article, lateManual.get(), now);
            }
            events.saveGroupingDecision(new GroupingDecisionRecord(articleId, null, null,
                    "roundup", candidates, call == null ? null : call.receiptId(), now));
            HotspotSelectionValueService.Selection selection = selectionValue.evaluate(article, analysis,
                    source, publications.findOverride(articleId).orElse(null), null);
            markArticle(article, GroupingStatus.COMPLETE, null, now, selection);
            return new ProcessResult(null, null, "roundup");
        }

        KeptMembership kept = existingMembership(articleId);
        if (kept != null) {
            events.updatePublicationGrouping(articleId, kept.factId(), kept.storyId());
            boolean recheckSelection = article.getGroupingStatus() != GroupingStatus.COMPLETE
                    && article.getSelectionAddsValue() == null;
            if (!recheckSelection) {
                markArticle(article, GroupingStatus.COMPLETE, null, now, null);
                return new ProcessResult(kept.factId(), kept.storyId(), "kept");
            }
            HotspotSelectionValueService.Selection selection = selectionValue.evaluate(
                    article, analysis, source, publications.findOverride(articleId).orElse(null),
                    kept.factId());
            if (selection == null) {
                selection = new HotspotSelectionValueService.Selection(
                        true, HotspotSelectionValueService.NO_COVERAGE_REASON, null);
            } else {
                events.saveGroupingDecision(new GroupingDecisionRecord(articleId, kept.factId(),
                        kept.storyId(), "kept", List.of(), selection.receiptId(), now));
            }
            markArticle(article, GroupingStatus.COMPLETE, null, now, selection);
            return new ProcessResult(kept.factId(), kept.storyId(), "kept");
        }

        List<Long> previousStories = events.listDecisionStoryIds(articleId);
        events.deleteAutomaticMembership(articleId);
        events.deleteStorySignalsByArticle(articleId);
        CanonicalSignature signature = signature(article, analysis, source, null);
        Embedding embedding = embed(article, analysis, false);
        if (embedding.vector() != null) {
            events.saveEmbedding("article", articleId, embedding.model(),
                    HotspotJson.sha256(embedding.text()), embedding.encoded(), now);
        }
        List<String> identityKeys = xIdentityKeys(article);
        List<RelatedFact> referenced = identityKeys.isEmpty() ? List.of()
                : events.findRelatedByIdentityKeys(identityKeys, articleId);
        RelatedFact sameUrl = isRollingUrl(article.getUrl()) ? null
                : events.findRelatedByUrl(article.getUrl(), articleId).orElse(null);
        FactAttachOutcome factOutcome = attachFact(article, analysis, signature,
                embedding.vector(), now, sameUrl, referenced);
        if (factOutcome.attachedFactId() == null) {
            events.updatePublicationGrouping(articleId, null, null);
            markArticle(article, GroupingStatus.COMPLETE, null, now, null);
            return new ProcessResult(null, null, "standalone");
        }
        recordMembership(article, analysis, source, factOutcome.attachedFactId(), now);
        StoryAttachOutcome storyOutcome = attachStory(article, analysis, signature,
                embedding.vector(), factOutcome, now, referenced);
        events.saveGroupingDecision(new GroupingDecisionRecord(articleId,
                factOutcome.attachedFactId(), storyOutcome.storyId(), storyOutcome.verdict(),
                storyOutcome.candidates(), storyOutcome.receiptId(), now));
        events.updatePublicationGrouping(articleId, factOutcome.attachedFactId(),
                storyOutcome.storyId());
        recordEditorialSignal(storyOutcome.storyId(), article, source, now);
        IndexedFact indexed = indexFact(factOutcome.attachedFactId(), storyOutcome.storyId(),
                analysis, signature, embedding.vector(), embedding.model(), article, now);
        if (indexed != null) {
            index.upsert(indexed);
            refreshFactMembers(factOutcome.attachedFactId(), storyOutcome.storyId(), now);
        }
        mergeEmptiedStories(previousStories, storyOutcome.storyId(), articleId, now);
        var lateManual = events.findManualMembership(articleId);
        if (lateManual.isPresent()) {
            events.deleteAutomaticMembership(articleId);
            return applyManual(article, lateManual.get(), now);
        }
        Long ownFactId = factOutcome.attachedFactId();
        HotspotSelectionValueService.Selection selection = selectionValue.evaluate(article, analysis,
                source, publications.findOverride(articleId).orElse(null), ownFactId);
        markArticle(article, GroupingStatus.COMPLETE, null, now, selection);
        return new ProcessResult(factOutcome.attachedFactId(), storyOutcome.storyId(),
                storyOutcome.verdict());
    }

    private ProcessResult processSignal(Article article, Source source) {
        Instant now = Instant.now();
        try {
            Analysis analysis = content.findLatestAnalysis(article.getId()).orElse(null);
            if (source == null || source.getParticipationMode() == ParticipationMode.ISOLATED
                    || (analysis != null && analysis.getRelevance() == Relevance.BLOCK)) {
                events.deleteStorySignalsByArticle(article.getId());
                waitingRing.remove(article.getId());
                markArticle(article, GroupingStatus.COMPLETE, null, now, null);
                return new ProcessResult(null, null, "signal-skipped");
            }
            ProcessResult manual = manualOverride(article, now);
            if (manual != null) {
                return manual;
            }
            if (HotspotSelectionValueService.isHistorical(article)) {
                events.deleteStorySignalsByArticle(article.getId());
                waitingRing.remove(article.getId());
                markArticle(article, GroupingStatus.COMPLETE, null, now, null);
                return new ProcessResult(null, null, "historical");
            }
            // Tier 0：X 回复/引用或相同非滚动 URL 直接挂接，不花向量与模型调用。
            List<String> identityKeys = xIdentityKeys(article);
            List<RelatedFact> referenced = identityKeys.isEmpty() ? List.of()
                    : events.findRelatedByIdentityKeys(identityKeys, article.getId());
            if (referenced != null && !referenced.isEmpty()) {
                return nativeSignal(article, source, referenced.get(0), "SAME_STORY", now);
            }
            if (!isRollingUrl(article.getUrl())) {
                RelatedFact sameUrl = events.findRelatedByUrl(article.getUrl(), article.getId())
                        .orElse(null);
                if (sameUrl != null) {
                    return nativeSignal(article, source, sameUrl, "SAME_OCCURRENCE", now);
                }
            }
            CanonicalSignature signature = signature(article, analysis, source, null);
            if (signature.isRoundup()) {
                waitingRing.remove(article.getId());
                return writeSignalOutcome(article, source, null, "signal-unmatched",
                        List.of(), null, now);
            }
            ensureWaitingRingHydrated();
            SignalWaitingRing.Entry prior = waitingRing.get(article.getId());
            Map<Long, Integer> evaluatedVersions = new LinkedHashMap<>(
                    prior == null ? Map.of() : prior.evaluatedVersions);
            int priorAttempts = prior == null ? 0 : prior.attempts;
            PreFilterSets sets = index.preFilterSets(now);
            if (index.activeFacts(now).isEmpty()
                    || !GroupingPolicy.passesSignalPreFilter(signature, sets)) {
                ProcessResult result = writeSignalOutcome(article, source, null,
                        "signal-unmatched", List.of(), null, now);
                if ("signal-unmatched".equals(result.verdict())) {
                    recordWaiting(article, source, signature, null, evaluatedVersions,
                            priorAttempts, now);
                } else {
                    waitingRing.remove(article.getId());
                }
                return result;
            }
            Embedding embedding = embed(article, analysis, true);
            Set<Long> attachedStories = new LinkedHashSet<>(events.listStorySignalIds(article.getId()));
            List<StoryCandidate> recalled = recallStories(signature, embedding.vector(), now, 16);
            List<StoryCandidate> eligible = new ArrayList<>();
            for (StoryCandidate core : recalled) {
                int version = core.getEvidenceVersion() <= 0 ? 1 : core.getEvidenceVersion();
                if (attachedStories.contains(core.getStoryId())
                        || evaluatedVersions.getOrDefault(core.getCoreFactId(), 0) < version) {
                    eligible.add(core);
                }
            }
            GroupingPolicy.SignalAttachPlan plan = GroupingPolicy.evaluateSignalAttach(
                    signature, embedding.vector(), eligible);
            if (plan.kind() == GroupingPolicy.SignalAttachKind.REJECT) {
                ProcessResult result = writeSignalOutcome(article, source, null,
                        "signal-unmatched", List.of(), null, now);
                if ("signal-unmatched".equals(result.verdict())) {
                    recordWaiting(article, source, signature, embedding.vector(),
                            evaluatedVersions, priorAttempts, now);
                }
                return result;
            }
            if (plan.kind() == GroupingPolicy.SignalAttachKind.AUTO_ATTACH && plan.target() != null) {
                GroupingPolicy.SignalTarget target = plan.target();
                return finishSignal(article, source, target, "signal",
                        signalCandidateMaps(plan.topCandidates(), target, "SAME_OCCURRENCE", 1.0d, false),
                        null, now);
            }
            Map<Long, StoryCandidate> coreByFact = new LinkedHashMap<>();
            for (StoryCandidate core : eligible) {
                coreByFact.put(core.getCoreFactId(), core);
            }
            List<StoryCandidate> grayCores = new ArrayList<>();
            for (GroupingPolicy.SignalTarget target : plan.topCandidates()) {
                StoryCandidate core = coreByFact.get(target.factId());
                if (core != null) {
                    grayCores.add(core);
                }
            }
            if (grayCores.isEmpty()) {
                ProcessResult result = writeSignalOutcome(article, source, null,
                        "signal-unmatched", List.of(), null, now);
                if ("signal-unmatched".equals(result.verdict())) {
                    recordWaiting(article, source, signature, embedding.vector(),
                            evaluatedVersions, priorAttempts, now);
                }
                return result;
            }
            SignalGrayOutcome outcome = arbitrateSignal(article, analysis, source,
                    plan.topCandidates(), grayCores);
            List<Map<String, Object>> candidates = signalCandidateMaps(plan.topCandidates(),
                    outcome.accepted(), outcome.relation(), outcome.confidence(), true);
            if (outcome.accepted() != null) {
                return finishSignal(article, source, outcome.accepted(), "signal",
                        candidates, outcome.receiptId(), now);
            }
            for (StoryCandidate core : grayCores) {
                int version = core.getEvidenceVersion() <= 0 ? 1 : core.getEvidenceVersion();
                evaluatedVersions.put(core.getCoreFactId(), version);
            }
            ProcessResult result = writeSignalOutcome(article, source, null,
                    "signal-unmatched", candidates, outcome.receiptId(), now);
            if ("signal-unmatched".equals(result.verdict())
                    && !"ROUNDUP".equalsIgnoreCase(outcome.relation())) {
                recordWaiting(article, source, signature, embedding.vector(),
                        evaluatedVersions, priorAttempts + 1, now);
            } else {
                waitingRing.remove(article.getId());
            }
            return result;
        } catch (RuntimeException e) {
            if (retryable(e)) {
                markArticle(article, GroupingStatus.PENDING, e.getMessage(), Instant.now(), null);
            } else {
                markArticle(article, GroupingStatus.FAILED, e.getMessage(), Instant.now(), null);
            }
            throw e;
        }
    }

    private ProcessResult nativeSignal(Article article, Source source, RelatedFact target,
                                       String relation, Instant now) {
        List<Map<String, Object>> candidates = new ArrayList<>();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", target.factId());
        row.put("score", 1);
        row.put("relation", relation);
        row.put("confidence", 1);
        candidates.add(row);
        return finishSignal(article, source,
                new GroupingPolicy.SignalTarget(target.storyId(), target.factId(), 1d),
                "signal-native", candidates, null, now);
    }

    private ProcessResult writeSignalOutcome(Article article, Source source,
                                             GroupingPolicy.SignalTarget target, String verdict,
                                             List<Map<String, Object>> candidates,
                                             Long receiptId, Instant now) {
        return finishSignal(article, source, target, verdict, candidates, receiptId, now);
    }

    private ProcessResult finishSignal(Article article, Source source,
                                       GroupingPolicy.SignalTarget target, String verdict,
                                       List<Map<String, Object>> candidates,
                                       Long receiptId, Instant now) {
        ProcessResult manual = manualOverride(article, now);
        if (manual != null) {
            return manual;
        }
        events.saveGroupingDecision(new GroupingDecisionRecord(article.getId(),
                target == null ? null : target.factId(),
                target == null ? null : target.storyId(),
                verdict, candidates, receiptId, now));
        if (target != null) {
            waitingRing.remove(article.getId());
            return attachSignal(article, source, target, verdict, now);
        }
        events.deleteStorySignalsByArticle(article.getId());
        markArticle(article, GroupingStatus.COMPLETE, null, now, null);
        return new ProcessResult(null, null, verdict);
    }

    private ProcessResult manualOverride(Article article, Instant now) {
        var override = events.findGroupingOverride(article.getId());
        if (override.isPresent() && "standalone".equalsIgnoreCase(override.get().mode())) {
            events.deleteAutomaticMembership(article.getId());
            events.deleteStorySignalsByArticle(article.getId());
            events.updatePublicationGrouping(article.getId(), null, null);
            waitingRing.remove(article.getId());
            markArticle(article, GroupingStatus.COMPLETE, null, now,
                    HotspotSelectionValueService.MANUAL_SELECTION);
            return new ProcessResult(null, null, "manual");
        }
        var manual = events.findManualMembership(article.getId());
        if (manual.isPresent()) {
            waitingRing.remove(article.getId());
            return applyManual(article, manual.get(), now);
        }
        return null;
    }

    private void recordWaiting(Article article, Source source, CanonicalSignature signature,
                               Int8Vector vector, Map<Long, Integer> evaluatedVersions,
                               int attempts, Instant now) {
        if (source == null || source.getParticipationMode() != ParticipationMode.HOT_SIGNAL
                || article.getProcessingState() != ProcessingState.SKIPPED) {
            waitingRing.remove(article.getId());
            return;
        }
        Instant observed = observedAt(article, now);
        long cutoff = now.minus(Duration.ofHours(SIGNAL_WAIT_HOURS)).toEpochMilli();
        if (article.getDiscoveredAt() == null || article.getDiscoveredAt().toEpochMilli() <= cutoff
                || observed == null || observed.toEpochMilli() <= cutoff) {
            waitingRing.remove(article.getId());
            return;
        }
        waitingRing.put(new SignalWaitingRing.Entry(article.getId(), article.getRevision(),
                article.getSourceId(), observed.toEpochMilli(), vector, signature,
                new LinkedHashMap<>(evaluatedVersions), attempts));
    }

    private void ensureWaitingRingHydrated() {
        if (ringHydrated) {
            return;
        }
        synchronized (ringHydrateLock) {
            if (ringHydrated) {
                return;
            }
            Instant now = Instant.now();
            Instant since = now.minus(Duration.ofHours(SIGNAL_WAIT_HOURS));
            Map<String, Integer> attempts = new LinkedHashMap<>();
            List<SignalAttemptCount> counts = events.listSignalAttemptCounts();
            if (counts != null) {
                for (SignalAttemptCount row : counts) {
                    attempts.put(row.articleId(), row.attempts());
                }
            }
            Map<Long, Integer> versions = new LinkedHashMap<>();
            if (index != null) {
                for (IndexedFact fact : index.activeFacts(now)) {
                    versions.put(fact.getFactId(),
                            fact.getEvidenceVersion() <= 0 ? 1 : fact.getEvidenceVersion());
                }
            }
            Map<String, Map<Long, Integer>> evaluated = new LinkedHashMap<>();
            List<SignalJudgement> judgements = events.listSignalJudgements(since);
            if (judgements != null && !judgements.isEmpty()) {
                Set<Long> factIds = new LinkedHashSet<>();
                for (SignalJudgement judgement : judgements) {
                    if (versions.containsKey(judgement.factId())) {
                        factIds.add(judgement.factId());
                    }
                }
                Map<Long, Instant> upgrades = new LinkedHashMap<>();
                if (!factIds.isEmpty()) {
                    List<SignalFactUpgrade> rows = events.listSignalFactUpgrades(
                            new ArrayList<>(factIds));
                    if (rows != null) {
                        for (SignalFactUpgrade row : rows) {
                            if (row.upgradedAt() != null) {
                                upgrades.put(row.factId(), row.upgradedAt());
                            }
                        }
                    }
                }
                for (SignalJudgement judgement : judgements) {
                    Integer version = versions.get(judgement.factId());
                    Instant upgradedAt = upgrades.get(judgement.factId());
                    if (version == null || upgradedAt == null
                            || judgement.judgedAt() == null
                            || !upgradedAt.isBefore(judgement.judgedAt())) {
                        continue;
                    }
                    evaluated.computeIfAbsent(judgement.articleId(),
                            ignored -> new LinkedHashMap<>()).put(judgement.factId(), version);
                }
            }
            List<String> ids = events.listUnattachedSignalArticleIds(since, SIGNAL_MAX_ENTRIES);
            if (ids != null) {
                for (String id : ids) {
                    if (waitingRing.get(id) != null) {
                        continue;
                    }
                    Article article = content.findArticleById(id).orElse(null);
                    if (article == null) {
                        continue;
                    }
                    Source source = publications.findSource(article.getSourceId()).orElse(null);
                    if (source == null) {
                        continue;
                    }
                    Analysis analysis = content.findLatestAnalysis(id).orElse(null);
                    CanonicalSignature sig = signature(article, analysis, source, null);
                    if (sig == null || sig.isRoundup()) {
                        continue;
                    }
                    Instant observed = observedAt(article, now);
                    waitingRing.put(new SignalWaitingRing.Entry(id, article.getRevision(),
                            article.getSourceId(),
                            observed == null ? now.toEpochMilli() : observed.toEpochMilli(),
                            null, sig,
                            new LinkedHashMap<>(evaluated.getOrDefault(id, Map.of())),
                            attempts.getOrDefault(id, 0)));
                }
            }
            ringHydrated = true;
        }
    }

    private ProcessResult attachSignal(Article article, Source source,
                                       GroupingPolicy.SignalTarget target, String verdict, Instant now) {
        events.saveStorySignal(new StorySignalRecord(target.storyId(), article.getId(),
                source.participantKey(), source.getId(), "signal",
                observedAt(article, now), source.getCreatedAt()));
        events.deleteStorySignalsByArticleExceptStory(article.getId(), target.storyId());
        markArticle(article, GroupingStatus.COMPLETE, null, now, null);
        return new ProcessResult(target.factId(), target.storyId(), verdict);
    }

    private SignalGrayOutcome arbitrateSignal(Article article, Analysis analysis, Source source,
                                              List<GroupingPolicy.SignalTarget> targets,
                                              List<StoryCandidate> cores) {
        SignalBatchRequest request = new SignalBatchRequest(article, analysis, source,
                targets, cores, new CompletableFuture<>());
        pendingSignalBatches.add(request);
        synchronized (signalBatchLock) {
            if (pendingSignalBatches.size() >= SIGNAL_MAX_LLM_BATCH) {
                if (signalBatchFlush != null) {
                    signalBatchFlush.cancel(false);
                    signalBatchFlush = null;
                }
                signalBatchExecutor.execute(this::flushSignalBatch);
            } else if (signalBatchFlush == null) {
                signalBatchFlush = signalBatchExecutor.schedule(
                        this::flushSignalBatch, 120, TimeUnit.MILLISECONDS);
            }
        }
        try {
            return request.future.get(60, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("signal arbitration interrupted", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException("signal arbitration failed", cause);
        } catch (TimeoutException e) {
            throw new IllegalStateException("signal arbitration timed out", e);
        }
    }

    private void flushSignalBatch() {
        synchronized (signalBatchLock) {
            signalBatchFlush = null;
        }
        while (true) {
            List<SignalBatchRequest> batch = new ArrayList<>();
            while (batch.size() < SIGNAL_MAX_LLM_BATCH) {
                SignalBatchRequest next = pendingSignalBatches.poll();
                if (next == null) {
                    break;
                }
                batch.add(next);
            }
            if (batch.isEmpty()) {
                return;
            }
            runSignalBatch(batch);
            if (pendingSignalBatches.isEmpty()) {
                return;
            }
        }
    }

    private void runSignalBatch(List<SignalBatchRequest> batch) {
        batch.sort(Comparator.comparing(request -> request.article.getId()));
        try {
            Map<Long, StoryCandidate> coresByFact = new LinkedHashMap<>();
            Map<Long, GroupingPolicy.SignalTarget> targetByFact = new LinkedHashMap<>();
            for (SignalBatchRequest request : batch) {
                Map<Long, StoryCandidate> requestCores = new LinkedHashMap<>();
                for (StoryCandidate core : request.cores) {
                    requestCores.put(core.getCoreFactId(), core);
                }
                for (GroupingPolicy.SignalTarget target : request.targets) {
                    StoryCandidate core = requestCores.get(target.factId());
                    if (core != null) {
                        coresByFact.putIfAbsent(target.factId(), core);
                        targetByFact.putIfAbsent(target.factId(), target);
                    }
                }
            }
            List<Long> factIds = new ArrayList<>(coresByFact.keySet());
            factIds.sort(Long::compare);
            if (factIds.isEmpty()) {
                for (SignalBatchRequest request : batch) {
                    request.future.complete(new SignalGrayOutcome(null, null, "UNRELATED", 0d));
                }
                return;
            }
            Map<Long, String> keyByFact = new LinkedHashMap<>();
            List<String> candidateLines = new ArrayList<>();
            for (int i = 0; i < factIds.size(); i++) {
                long factId = factIds.get(i);
                keyByFact.put(factId, "C" + (i + 1));
                candidateLines.add(signalCandidateLine(i + 1, coresByFact.get(factId),
                        targetByFact.get(factId)));
            }
            List<String> postLines = new ArrayList<>();
            for (int i = 0; i < batch.size(); i++) {
                SignalBatchRequest request = batch.get(i);
                List<String> refs = new ArrayList<>();
                for (GroupingPolicy.SignalTarget target : request.targets) {
                    String key = keyByFact.get(target.factId());
                    if (key != null) {
                        refs.add(key);
                    }
                }
                Article article = request.article;
                String sourceName = request.source == null ? "" : request.source.getName();
                String body = HotspotJson.truncate(HotspotJson.collapse(
                        firstNonBlank(request.analysis == null ? null
                                        : request.analysis.getSummaryZh(),
                                article.getExcerpt(), article.getBodyText())), 160);
                postLines.add("P" + (i + 1) + " [候选:"
                        + (refs.isEmpty() ? "无" : String.join(",", refs)) + "] "
                        + sourceName + "｜" + timeOf(article) + "｜"
                        + HotspotJson.truncate(article.getTitle(), 180)
                        + (body.isEmpty() ? "" : "｜" + body));
            }
            String user = "【候选事件表】\n" + String.join("\n", candidateLines)
                    + "\n\n【待判断讨论帖】\n" + String.join("\n", postLines)
                    + "\n\n请逐条判断每条讨论帖对应的候选事件编号与关系。";
            List<String> articleIds = new ArrayList<>();
            for (SignalBatchRequest request : batch) {
                articleIds.add(request.article.getId());
            }
            String ids = String.join(",", articleIds);
            String subject = batch.size() == 1
                    ? "article:" + batch.get(0).article.getId()
                    : "signal-batch:" + batch.get(0).article.getId() + "x" + batch.size();
            HotspotModelPort.ModelCompletion completion = modelPort.complete(
                    HotspotModelPort.ModelRequest.builder()
                            .logicalKey("group-signal-batch:" + HotspotJson.sha256(ids + ":" + user))
                            .purpose("signal_gray")
                            .subject(subject)
                            .promptVersion(industry.promptVersion("group-signal"))
                            .systemPrompt(industry.renderPrompt("group-signal", Map.of()))
                            .userPrompt(user)
                            .temperature(0.0d)
                            .build());
            JSONObject parsed = HotspotJson.parseObject(completion.getContent());
            JSONArray items = parsed == null ? null : parsed.getJSONArray("items");
            Map<String, JSONObject> byPost = new LinkedHashMap<>();
            if (items != null) {
                for (int i = 0; i < items.size(); i++) {
                    JSONObject item = items.getJSONObject(i);
                    if (item != null && item.getString("post") != null) {
                        byPost.put(item.getString("post").trim().toUpperCase(), item);
                    }
                }
            }
            boolean complete = items != null && items.size() == batch.size()
                    && byPost.size() == batch.size();
            if (complete) {
                for (int i = 1; i <= batch.size(); i++) {
                    if (!byPost.containsKey("P" + i)) {
                        complete = false;
                        break;
                    }
                }
            }
            for (int i = 0; i < batch.size(); i++) {
                SignalBatchRequest request = batch.get(i);
                JSONObject item = complete ? byPost.get("P" + (i + 1)) : null;
                if (item == null) {
                    request.future.complete(new SignalGrayOutcome(
                            completion.getReceiptId(), null, "UNRELATED", 0d));
                    continue;
                }
                String relation = item.getString("relation");
                double confidence = item.getDoubleValue("confidence");
                String targetKey = item.getString("target");
                GroupingPolicy.SignalTarget matched = null;
                if (targetKey != null && targetKey.startsWith("C")) {
                    try {
                        int index = Integer.parseInt(targetKey.substring(1)) - 1;
                        if (index >= 0 && index < factIds.size()) {
                            long factId = factIds.get(index);
                            boolean allowed = request.targets.stream()
                                    .anyMatch(target -> target.factId() == factId);
                            if (allowed) {
                                matched = targetByFact.get(factId);
                            }
                        }
                    } catch (NumberFormatException ignored) {
                        matched = null;
                    }
                }
                String upper = relation == null ? "" : relation.trim().toUpperCase();
                boolean sameOccurrence = "SAME_OCCURRENCE".equals(upper);
                boolean sameStory = "SAME_STORY".equals(upper);
                double minConfidence = sameOccurrence
                        ? GroupingPolicy.GRAY_SAME_OCC_MIN_CONF
                        : GroupingPolicy.GRAY_SAME_STORY_MIN_CONF;
                boolean accepted = matched != null && (sameOccurrence || sameStory)
                        && confidence >= minConfidence;
                request.future.complete(new SignalGrayOutcome(completion.getReceiptId(),
                        accepted ? matched : null, relation, confidence));
            }
        } catch (RuntimeException e) {
            for (SignalBatchRequest request : batch) {
                request.future.completeExceptionally(e);
            }
        }
    }

    private String signalCandidateLine(int index, StoryCandidate core,
                                       GroupingPolicy.SignalTarget target) {
        FactRecord fact = events.findFact(target.factId()).orElse(null);
        String title = fact == null ? "" : firstNonBlank(fact.title());
        Article member = null;
        String memberRole = null;
        for (FactArticleRecord membership : events.listFactArticlesForFacts(List.of(target.factId()))) {
            if ("mention".equalsIgnoreCase(membership.role())) {
                continue;
            }
            Article candidate = content.findArticleById(membership.articleId()).orElse(null);
            if (candidate == null) {
                continue;
            }
            boolean better = member == null
                    || "primary".equalsIgnoreCase(membership.role())
                    && !"primary".equalsIgnoreCase(memberRole)
                    || !"primary".equalsIgnoreCase(memberRole)
                    && !"primary".equalsIgnoreCase(membership.role())
                    && earlier(candidate, member);
            if (better) {
                member = candidate;
                memberRole = membership.role();
            }
        }
        Analysis memberAnalysis = member == null ? null
                : content.findLatestAnalysis(member.getId()).orElse(null);
        Source memberSource = member == null ? null
                : publications.findSource(member.getSourceId()).orElse(null);
        String summary = memberAnalysis == null ? "" : firstNonBlank(memberAnalysis.getSummaryZh());
        String sourceName = memberSource == null ? "" : memberSource.getName();
        boolean firstParty = memberSource != null && memberSource.getTier() == Tier.T1;
        String kind = core.isLaunch() ? "官宣/发布" : "进展/上架";
        StringBuilder line = new StringBuilder();
        line.append("C").append(index).append(" [").append(kind).append("] ")
                .append(HotspotJson.truncate(title, 120))
                .append("｜").append(sourceName).append(firstParty ? "(官方)" : "")
                .append("｜").append(member == null ? "未知" : timeOf(member));
        if (!summary.isBlank()) {
            line.append("｜").append(HotspotJson.truncate(summary, 110));
        }
        return line.toString();
    }

    private FactAttachOutcome attachFact(Article article, Analysis analysis, CanonicalSignature signature,
                                         Int8Vector vector, Instant now, RelatedFact sameUrl,
                                         List<RelatedFact> referenced) {
        if (sameUrl != null) {
            List<Map<String, Object>> candidates = new ArrayList<>();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", sameUrl.factId());
            row.put("score", 1);
            row.put("relation", "SAME_OCCURRENCE");
            row.put("confidence", 1);
            candidates.add(row);
            return new FactAttachOutcome(sameUrl.factId(), null, false, sameUrl.storyId(),
                    "same-url", candidates, null);
        }
        List<IndexedFact> facts = new ArrayList<>(recallFacts(signature, vector, now, 24));
        if (referenced != null && !referenced.isEmpty()) {
            Map<Long, IndexedFact> known = new LinkedHashMap<>();
            for (IndexedFact fact : facts) {
                known.put(fact.getFactId(), fact);
            }
            List<IndexedFact> active = index.activeFacts(now);
            for (RelatedFact ref : referenced) {
                if (known.containsKey(ref.factId())) {
                    continue;
                }
                IndexedFact match = findFact(active, ref.factId());
                if (match != null) {
                    facts.add(match);
                    known.put(match.getFactId(), match);
                }
            }
        }
        GroupingPolicy.FactAttachPlan plan = GroupingPolicy.evaluateFactAttach(signature, vector, facts);
        List<Map<String, Object>> candidates = candidateMaps(plan.scored().stream().limit(6).toList());
        Long receiptId = null;
        if (plan.kind() == GroupingPolicy.FactAttachKind.AUTO_MERGE && !plan.mergeFactIds().isEmpty()) {
            IndexedFact primary = plan.mergeFactIds().stream()
                    .map(id -> findFact(facts, id))
                    .filter(java.util.Objects::nonNull)
                    .min(Comparator.comparing(IndexedFact::isSelected).reversed()
                            .thenComparingLong(IndexedFact::getFactId))
                    .orElse(null);
            long factId = primary == null ? plan.mergeFactIds().get(0) : primary.getFactId();
            Long storyId = primary == null ? null : primary.getStoryId();
            markCandidate(candidates, factId, "SAME_OCCURRENCE", 1.0d);
            return new FactAttachOutcome(factId, null, false, storyId,
                    "same-fact", candidates, null);
        }
        if (plan.kind() == GroupingPolicy.FactAttachKind.GRAY_FACT && !plan.grayCandidates().isEmpty()) {
            List<ScoredCandidate> gray = plan.grayCandidates();
            GrayCall call = callGray("FACT", article, analysis, gray,
                    gray.stream().map(g -> titleOfFact(facts, g.factId())).toList());
            enrichCandidates(candidates, call, true);
            receiptId = call.receiptId();
            if (call.accepted() != null) {
                ScoredCandidate chosen = call.accepted();
                GrayDecision decision = call.decision();
                if (decision.verdict() == GrayVerdict.SAME_OCCURRENCE) {
                    IndexedFact target = findFact(facts, chosen.factId());
                    if (target != null && GroupingPolicy.withinFactSpan(signature, target)) {
                        return new FactAttachOutcome(chosen.factId(), null, false,
                                chosen.storyId(), "same-fact", candidates, receiptId);
                    }
                    FactRecord fact = createFact(article, analysis, signature, now);
                    return new FactAttachOutcome(fact.id(), fact, true, chosen.storyId(),
                            "new-fact-in-story", candidates, receiptId);
                }
                if (decision.verdict() == GrayVerdict.SAME_STORY) {
                    FactRecord fact = createFact(article, analysis, signature, now);
                    return new FactAttachOutcome(fact.id(), fact, true, chosen.storyId(),
                            "new-fact-in-story", candidates, receiptId);
                }
            }
        }
        FactRecord fact = createFact(article, analysis, signature, now);
        return new FactAttachOutcome(fact.id(), fact, true, null,
                "new-story", candidates, receiptId);
    }

    private StoryAttachOutcome attachStory(Article article, Analysis analysis, CanonicalSignature signature,
                                           Int8Vector vector, FactAttachOutcome factOutcome, Instant now,
                                           List<RelatedFact> referenced) {
        List<Map<String, Object>> candidates = new ArrayList<>(factOutcome.candidates());
        Long receiptId = factOutcome.receiptId();
        Long storyId = null;
        boolean createdStory = false;
        if (factOutcome.storyHint() != null && factOutcome.storyHint() > 0) {
            Story hinted = events.findStoryById(factOutcome.storyHint()).orElse(null);
            if (hinted != null && hinted.getMergedInto() == null) {
                storyId = hinted.getId();
            }
        }
        if (storyId == null) {
            FactRecord fact = events.findFact(factOutcome.attachedFactId()).orElse(null);
            if (fact != null && fact.storyId() != null) {
                storyId = fact.storyId();
            }
        }
        if (storyId == null) {
            List<StoryCandidate> stories = new ArrayList<>(
                    recallStories(signature, vector, now, 16));
            if (referenced != null && !referenced.isEmpty()) {
                Set<Long> seen = new LinkedHashSet<>();
                for (StoryCandidate story : stories) {
                    seen.add(story.getStoryId());
                }
                Map<Long, StoryCandidate> active = new LinkedHashMap<>();
                for (StoryCandidate story : index.activeStories(now)) {
                    active.put(story.getStoryId(), story);
                }
                for (RelatedFact ref : referenced) {
                    StoryCandidate core = active.get(ref.storyId());
                    if (core != null && seen.add(core.getStoryId())) {
                        stories.add(core);
                    }
                }
            }
            GroupingPolicy.StoryAttachPlan plan = GroupingPolicy.evaluateStoryAttach(signature, vector, stories);
            if (plan.kind() == GroupingPolicy.StoryAttachKind.ATTACH_STORY && plan.storyId() != null) {
                storyId = plan.storyId();
                if (plan.coreFactId() != null) {
                    Map<String, Object> candidate = new LinkedHashMap<>();
                    candidate.put("id", plan.coreFactId());
                    candidate.put("score", 1);
                    candidate.put("relation", "SAME_STORY");
                    candidate.put("confidence", 1);
                    candidates.add(candidate);
                }
            } else {
                if (plan.kind() == GroupingPolicy.StoryAttachKind.GRAY_STORY && !plan.grayCandidates().isEmpty()) {
                    List<StoryCandidate> gray = plan.grayCandidates();
                    List<ScoredCandidate> grayScored = gray.stream()
                            .map(g -> new ScoredCandidate(g.getCoreFactId(), g.getStoryId(),
                                    bestCos(vector, g), 0d, null, null))
                            .toList();
                    GrayCall call = callGray("STORY", article, analysis,
                            grayScored,
                            gray.stream().map(g -> {
                                Story st = events.findStoryById(g.getStoryId()).orElse(null);
                                return st == null ? titleOfFact(index.activeFacts(now), g.getCoreFactId())
                                        : st.getTitle();
                            }).toList());
                    List<Map<String, Object>> storyCandidates = candidateMaps(grayScored);
                    enrichCandidates(storyCandidates, call, false);
                    candidates.addAll(storyCandidates);
                    receiptId = receiptId != null ? receiptId : call.receiptId();
                    if (call.accepted() != null) {
                        IndexedFact coreFact = index.activeFacts(now).stream()
                                .filter(fact -> fact.getFactId() == call.accepted().factId())
                                .findFirst().orElse(null);
                        boolean spanOk = coreFact == null
                                || GroupingPolicy.withinFactSpan(signature, coreFact);
                        if (call.decision() != null
                                && call.decision().verdict() == GrayVerdict.SAME_OCCURRENCE
                                && !spanOk) {
                            storyId = null;
                        } else {
                            storyId = call.accepted().storyId();
                        }
                    }
                }
                if (storyId == null) {
                    Story story = createStory(article, analysis, signature, now);
                    storyId = story.getId();
                    createdStory = true;
                }
            }
        }
        linkFactToStory(factOutcome.attachedFactId(), storyId, now);
        updateStoryTimes(storyId, article, now);
        return new StoryAttachOutcome(storyId,
                resolvedVerdict(factOutcome, createdStory), candidates, receiptId);
    }

    private static String resolvedVerdict(FactAttachOutcome factOutcome, boolean createdStory) {
        if (!factOutcome.created()) {
            return factOutcome.verdict();
        }
        return createdStory ? "new-story" : "new-fact-in-story";
    }

    private GrayCall callGray(String mode, Article article, Analysis analysis,
                              List<ScoredCandidate> candidates, List<String> titles) {
        List<HotspotReportFormat.GrayCandidate> views = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) {
            String fallback = titles != null && i < titles.size() ? titles.get(i) : "";
            views.add(grayCandidateView(candidates.get(i), fallback));
        }
        Source querySource = publications.findSource(article.getSourceId()).orElse(null);
        HotspotReportView query = reportView(article, analysis, querySource, null);
        String user = HotspotReportFormat.grayJudgeUser(query, views, "STORY".equals(mode));
        HotspotModelPort.ModelCompletion completion = modelPort.complete(
                HotspotModelPort.ModelRequest.builder()
                        .logicalKey("group-gray:" + mode + ":" + article.getId() + ":"
                                + article.getRevision() + ":" + HotspotJson.sha256(user))
                        .purpose("group_gray")
                        .subject("article:" + article.getId() + "@" + article.getRevision())
                        .promptVersion(industry.promptVersion("group-gray"))
                        .systemPrompt(industry.renderPrompt("group-gray", Map.of()))
                        .userPrompt(user)
                        .temperature(0.0)
                        .build());
        JSONObject parsed = HotspotJson.parseObject(completion.getContent());
        JSONArray decisions = parsed == null ? null : parsed.getJSONArray("decisions");
        ScoredCandidate best = null;
        GrayDecision bestDecision = null;
        List<GrayCandidateDecision> recorded = new ArrayList<>();
        if (decisions != null && completeCandidateDecisions(decisions, candidates.size())) {
            for (int i = 0; i < decisions.size(); i++) {
                JSONObject decision = decisions.getJSONObject(i);
                String id = decision.getString("id");
                int candidateIndex = parseCandidateIndex(id, candidates.size());
                if (candidateIndex < 0) {
                    continue;
                }
                GrayVerdict verdict = parseVerdict(decision.getString("relation"));
                double confidence = decision.getDoubleValue("confidence");
                GrayDecision gray = GrayDecision.of(verdict, confidence,
                        decision.getString("relation"));
                ScoredCandidate scoredCandidate = candidates.get(candidateIndex);
                if (gray.verdict() != null && gray.confidence() > 0d) {
                    recorded.add(new GrayCandidateDecision(
                            "FACT".equals(mode) ? scoredCandidate.factId() : null,
                            "FACT".equals(mode) ? null : scoredCandidate.storyId(),
                            decision.getString("relation"), gray.confidence()));
                }
                if (!GroupingPolicy.acceptGray(gray, "FACT".equals(mode)
                        ? GrayMode.FACT : GrayMode.STORY)) {
                    continue;
                }
                Modes conflict = conflictOf(mode, scoredCandidate);
                if (conflict.hard() && (mode.equals("FACT")
                        && gray.verdict() == GrayVerdict.SAME_OCCURRENCE
                        || gray.verdict() == GrayVerdict.SAME_STORY)) {
                    continue;
                }
                if (bestDecision == null || gray.confidence() > bestDecision.confidence()) {
                    best = candidates.get(candidateIndex);
                    bestDecision = gray;
                }
            }
        }
        return new GrayCall(completion.getReceiptId(), best, bestDecision, List.copyOf(recorded));
    }

    private HotspotReportFormat.GrayCandidate grayCandidateView(ScoredCandidate candidate,
                                                                 String fallbackTitle) {
        FactRecord fact = events.findFact(candidate.factId()).orElse(null);
        Article member = null;
        String memberRole = null;
        int members = 0;
        if (fact != null) {
            for (FactArticleRecord membership : events.listFactArticlesForFacts(List.of(fact.id()))) {
                if ("mention".equalsIgnoreCase(membership.role())
                        || !events.groupingEvidenceValid(membership.articleId())) {
                    continue;
                }
                members++;
                Article rowArticle = content.findArticleById(membership.articleId()).orElse(null);
                if (rowArticle == null) {
                    continue;
                }
                boolean better = member == null
                        || "primary".equalsIgnoreCase(membership.role())
                        && !"primary".equalsIgnoreCase(memberRole)
                        || !"primary".equalsIgnoreCase(memberRole)
                        && !"primary".equalsIgnoreCase(membership.role())
                        && earlier(rowArticle, member);
                if (better) {
                    member = rowArticle;
                    memberRole = membership.role();
                }
            }
        }
        Analysis memberAnalysis = member == null ? null
                : content.findLatestAnalysis(member.getId()).orElse(null);
        Publication memberPublication = member == null ? null
                : publications.findPublication(member.getId()).orElse(null);
        Source memberSource = member == null ? null
                : publications.findSource(member.getSourceId()).orElse(null);
        String factTitle = fact == null ? fallbackTitle : firstNonBlank(fact.title(), fallbackTitle);
        HotspotReportView report = member == null
                ? new HotspotReportView(factTitle == null ? "" : factTitle,
                        memberSource == null ? "" : memberSource.getName(),
                        memberSource != null && memberSource.getTier() == Tier.T1,
                        null, null, null, null, null, null, null)
                : reportView(member, memberAnalysis, memberSource,
                        memberPublication == null ? null : memberPublication.getTitle(),
                        memberPublication != null ? memberPublication.getSummary()
                                : memberAnalysis == null ? null : memberAnalysis.getSummaryZh(),
                        fact);
        if (member != null) {
            report = new HotspotReportView(report.title(), report.source(), report.firstParty(),
                    report.at(), report.publicationTime(), report.summary(), null,
                    report.conditions(), report.frame(), null);
        }
        return new HotspotReportFormat.GrayCandidate(
                factTitle == null ? "" : factTitle, members, report);
    }

    private static HotspotReportView reportView(Article article, Analysis analysis,
                                                Source source, String sourceText) {
        return reportView(article, analysis, source, null, null, null, sourceText);
    }

    private static HotspotReportView reportView(Article article, Analysis analysis,
                                                Source source, String titleOverride,
                                                String summaryOverride, FactRecord fact) {
        return reportView(article, analysis, source, titleOverride, summaryOverride, fact, null);
    }

    private static HotspotReportView reportView(Article article, Analysis analysis,
                                                Source source, String titleOverride,
                                                String summaryOverride, FactRecord fact,
                                                String sourceText) {
        JSONObject output = analysis == null ? null : HotspotJson.payload(analysis.getOutput());
        JSONObject frameJson = output == null ? null : output.getJSONObject("fact");
        String title = firstNonBlank(titleOverride,
                analysis == null ? null : analysis.getTitleZh(), article.getTitle());
        String summary = summaryOverride != null ? summaryOverride
                : analysis == null ? null : analysis.getSummaryZh();
        String scope = output == null || Analysis.analysisScope(output) == null
                ? "unknown" : Analysis.analysisScope(output);
        HotspotReportView.Frame frame = fact != null
                ? new HotspotReportView.Frame(fact.subject(), fact.action(), fact.object(),
                        fact.occurredAt() == null ? null
                                : fact.occurredAt().atZone(BEIJING).toLocalDate().toString())
                : frameJson == null ? null : new HotspotReportView.Frame(
                        frameJson.getString("subject"), frameJson.getString("action"),
                        frameJson.getString("object"), frameJson.getString("occurredAt"));
        String conditions = fact != null ? fact.conditions() : conditions(frameJson);
        return new HotspotReportView(
                title == null ? "" : title,
                source == null ? "" : source.getName(),
                source != null && source.getTier() == Tier.T1,
                article.getPublishedAt(),
                article.getPublicationTime(),
                summary,
                scope,
                conditions,
                frame,
                sourceText);
    }

    private static boolean completeCandidateDecisions(JSONArray decisions, int count) {
        if (decisions == null || decisions.size() != count) {
            return false;
        }
        Set<String> ids = new LinkedHashSet<>();
        for (int i = 0; i < decisions.size(); i++) {
            JSONObject decision = decisions.getJSONObject(i);
            if (decision == null || decision.getString("id") == null) {
                return false;
            }
            ids.add(decision.getString("id").trim().toUpperCase());
        }
        if (ids.size() != count) {
            return false;
        }
        for (int i = 1; i <= count; i++) {
            if (!ids.contains("C" + i)) {
                return false;
            }
        }
        return true;
    }

    private static void enrichCandidates(List<Map<String, Object>> candidates, GrayCall call,
                                         boolean factMode) {
        if (call.decisions() == null || call.decisions().isEmpty()) {
            return;
        }
        for (Map<String, Object> candidate : candidates) {
            for (GrayCandidateDecision decision : call.decisions()) {
                Long key = factMode ? decision.factId() : decision.storyId();
                Object value = candidate.get("id");
                if (key == null || value == null || !key.equals(((Number) value).longValue())) {
                    continue;
                }
                if (decision.relation() != null) {
                    candidate.put("relation", decision.relation());
                }
                candidate.put("confidence", decision.confidence());
                break;
            }
        }
    }

    private Modes conflictOf(String mode, ScoredCandidate candidate) {
        return new Modes(candidate.conflict() == ConflictLevel.HARD_D
                || candidate.conflict() == ConflictLevel.HARD_M);
    }

    private FactRecord createFact(Article article, Analysis analysis, CanonicalSignature signature,
                                  Instant now) {
        JSONObject frame = factFrame(analysis);
        String title = firstNonBlank(frame.getString("title"), analysis.getTitleZh(),
                signature.getTitleBoth(), article.getTitle());
        String subject = firstNonBlank(frame.getString("subject"),
                firstString(analysis.getSubjects()), firstString(signature.getPrimarySubjects()));
        ActionClass actionClass = signature.getAction() == null ? ActionClass.OTHER : signature.getAction();
        String action = firstNonBlank(frame.getString("action"), actionClass.name());
        String object = firstNonBlank(frame.getString("object"),
                firstString(signature.getFactObjTokens()));
        String conditions = conditions(frame);
        Instant occurredAt = occurredAt(frame.getString("occurredAt"),
                article.getTimelineAt() == null ? now : article.getTimelineAt());
        FactRecord fact = new FactRecord(0L, UUID.randomUUID().toString(), null,
                HotspotJson.truncate(title, 1024),
                HotspotJson.truncate(subject, 512),
                HotspotJson.truncate(action, 512),
                HotspotJson.truncate(object, 512),
                conditions, occurredAt, false, now, now);
        long id = events.insertFact(fact);
        return new FactRecord(id, fact.publicId(), null, fact.title(), fact.subject(),
                fact.action(), fact.object(), fact.conditions(), fact.occurredAt(),
                false, now, now);
    }

    private Story createStory(Article article, Analysis analysis, CanonicalSignature signature,
                              Instant now) {
        String title = firstNonBlank(analysis.getTitleZh(), signature.getTitleBoth(), article.getTitle());
        Instant at = article.getTimelineAt() == null ? now : article.getTimelineAt();
        Story story = Story.builder()
                .publicId(UUID.randomUUID().toString())
                .title(HotspotJson.truncate(title, 1024))
                .firstReportAt(at)
                .latestAt(at)
                .summary(analysis.getSummaryZh())
                .digestVersion(0)
                .version(1)
                .origin(StoryOrigin.MODEL)
                .createdAt(now)
                .updatedAt(now)
                .build();
        long id = events.insertStory(story);
        return Story.builder().id(id).publicId(story.getPublicId()).title(story.getTitle())
                .firstReportAt(story.getFirstReportAt()).latestAt(story.getLatestAt())
                .summary(story.getSummary())
                .digestVersion(0).version(1).origin(story.getOrigin())
                .createdAt(now).updatedAt(now).build();
    }

    private void linkFactToStory(long factId, long storyId, Instant now) {
        FactRecord fact = events.findFact(factId).orElse(null);
        if (fact == null) {
            return;
        }
        events.updateFact(new FactRecord(fact.id(), fact.publicId(), storyId, fact.title(),
                fact.subject(), fact.action(), fact.object(), fact.conditions(),
                fact.occurredAt(), fact.manual(), fact.createdAt(), now));
        events.listFactArticlesForFacts(List.of(factId)).forEach(membership ->
                events.updatePublicationGrouping(membership.articleId(), factId, storyId));
    }

    private void recordMembership(Article article, Analysis analysis, Source source,
                                  long factId, Instant now) {
        String role = "report";
        boolean firstParty = source != null && source.getTier() == Tier.T1;
        if (firstParty) {
            boolean hasPrimary = events.listFactArticlesForFacts(List.of(factId)).stream()
                    .anyMatch(membership -> "primary".equalsIgnoreCase(membership.role()));
            if (!hasPrimary) {
                role = "primary";
            }
        }
        events.insertFactArticle(new FactArticleRecord(factId, article.getId(), role,
                evidenceOf(analysis), false, now));
    }

    private static String evidenceOf(Analysis analysis) {
        if (analysis == null || analysis.getOutput() == null) {
            return null;
        }
        JSONObject output = HotspotJson.payload(analysis.getOutput());
        if (output.getBooleanValue("suppressOriginal")) {
            return null;
        }
        JSONObject fact = output.getJSONObject("fact");
        if (fact == null) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        String evidence = fact.getString("evidence");
        if (evidence != null && !evidence.isBlank()) {
            parts.add(evidence.trim());
        }
        Object conditions = fact.get("conditions");
        if (conditions instanceof JSONArray array) {
            for (Object row : array) {
                if (row instanceof JSONObject condition) {
                    String quote = condition.getString("quote");
                    if (quote != null && !quote.isBlank()) {
                        parts.add(quote.trim());
                    }
                }
            }
        }
        return parts.isEmpty() ? null : String.join("\n", parts);
    }

    private void updateStoryTimes(long storyId, Article article, Instant now) {
        Story story = events.findStoryById(storyId).orElse(null);
        if (story == null || story.getMergedInto() != null) {
            return;
        }
        Instant at = article.getTimelineAt() == null ? now : article.getTimelineAt();
        Instant first = story.getFirstReportAt() == null || at.isBefore(story.getFirstReportAt())
                ? at : story.getFirstReportAt();
        Instant latest = story.getLatestAt() == null || at.isAfter(story.getLatestAt())
                ? at : story.getLatestAt();
        if (first.equals(story.getFirstReportAt()) && latest.equals(story.getLatestAt())) {
            return;
        }
        events.updateStory(Story.builder()
                .id(story.getId())
                .publicId(story.getPublicId())
                .title(story.getTitle())
                .firstReportAt(first)
                .latestAt(latest)
                .digest(story.getDigest())
                .digestUpdatedAt(story.getDigestUpdatedAt())
                .digestVersion(story.getDigestVersion())
                .summary(story.getSummary())
                .mergedInto(story.getMergedInto())
                .version(story.getVersion())
                .origin(story.getOrigin())
                .createdAt(story.getCreatedAt())
                .updatedAt(now)
                .build());
    }

    private void mergeEmptiedStories(List<Long> previousStories, long currentStoryId,
                                     String articleId, Instant now) {
        if (previousStories == null || previousStories.isEmpty()) {
            return;
        }
        boolean merged = false;
        for (Long oldStoryId : previousStories) {
            if (oldStoryId == null || oldStoryId == currentStoryId) {
                continue;
            }
            Story old = events.findStoryById(oldStoryId).orElse(null);
            if (old == null || old.getMergedInto() != null) {
                continue;
            }
            Story current = events.findStoryById(currentStoryId).orElse(null);
            if (old.getOrigin() == StoryOrigin.MANUAL
                    || (current != null && current.getOrigin() == StoryOrigin.MANUAL)) {
                continue;
            }
            if (hasStoryReport(oldStoryId)) {
                continue;
            }
            if (events.mergeStory(oldStoryId, currentStoryId,
                    "报道已全部移走，旧地址跳到报道所在事件（最后一篇 " + articleId + "）", true)) {
                merged = true;
            }
        }
        if (merged) {
            for (String id : events.listStoryArticleIds(currentStoryId)) {
                publicationService.rebuild(id);
            }
            index.refresh(now);
        }
    }

    private boolean hasStoryReport(long storyId) {
        List<Long> factIds = events.listFactIdsByStory(storyId);
        for (FactArticleRecord member : events.listFactArticlesForFacts(factIds)) {
            if ("primary".equalsIgnoreCase(member.role()) || "report".equalsIgnoreCase(member.role())) {
                return true;
            }
        }
        return false;
    }

    private void recordEditorialSignal(long storyId, Article article, Source source, Instant now) {
        if (source == null) {
            return;
        }
        events.saveStorySignal(new StorySignalRecord(storyId, article.getId(),
                source.participantKey(), source.getId(), "editorial",
                observedAt(article, now), source.getCreatedAt()));
    }

    private Embedding embed(Article article, Analysis analysis, boolean signal) {
        String text;
        if (signal) {
            text = HotspotReportFormat.signalText(article.getTitle(), article.getBodyText());
        } else {
            String titleZh = analysis == null ? null : analysis.getTitleZh();
            String title = titleZh == null || titleZh.isEmpty() ? article.getTitle() : titleZh;
            text = HotspotReportFormat.reportText(
                    title, analysis == null ? null : analysis.getSummaryZh(), article.getTitle());
        }
        HotspotEmbeddingPort.EmbeddingBatch batch = embeddingPort.embed(
                DEFAULT_EMBEDDING_MODEL, List.of(text));
        if (batch == null || !batch.isAvailable() || batch.getVectors() == null
                || batch.getVectors().isEmpty() || batch.getVectors().get(0) == null) {
            return new Embedding(text, DEFAULT_EMBEDDING_MODEL, null, null);
        }
        byte[] encoded = Int8VectorCodec.encode(batch.getVectors().get(0));
        String model = batch.getModel() == null || batch.getModel().isBlank()
                ? DEFAULT_EMBEDDING_MODEL : batch.getModel();
        return new Embedding(text, model, encoded, Int8VectorCodec.decode(encoded));
    }

    private CanonicalSignature signature(Article article, Analysis analysis, Source source,
                                         FactRecord fact) {
        JSONObject post = article.getXPost() == null ? null : HotspotJson.payload(article.getXPost());
        SignatureInput.XPostRef ref = post == null ? null : SignatureInput.XPostRef.builder()
                .tweetId(post.getString("tweetId"))
                .replyTo(post.getString("replyTo"))
                .quotedTweetId(post.getJSONObject("quoted") == null ? null
                        : post.getJSONObject("quoted").getString("tweetId"))
                .build();
        JSONObject frame = factFrame(analysis);
        JSONObject output = analysis == null ? null : HotspotJson.payload(analysis.getOutput());
        String scope = output == null || Analysis.analysisScope(output) == null
                ? "single" : Analysis.analysisScope(output);
        SignatureInput input = SignatureInput.builder()
                .id(article.getId())
                .title(article.getTitle())
                .titleZh(analysis == null ? null : analysis.getTitleZh())
                .summaryZh(analysis == null ? null : analysis.getSummaryZh())
                .bodyHead(HotspotJson.truncate(firstNonBlank(article.getBodyText(),
                        article.getExcerpt()), 300))
                .url(article.getUrl())
                .sourceId(article.getSourceId())
                .sourceName(source == null ? null : source.getName())
                .firstParty(source != null && source.getTier() == Tier.T1)
                .scope(scope)
                .subjects(analysis == null || analysis.getSubjects() == null ? List.of()
                        : HotspotJson.stringList(analysis.getSubjects()))
                .factFrame(SignatureInput.FactFrame.builder()
                        .subject(frame.getString("subject"))
                        .action(frame.getString("action"))
                        .object(frame.getString("object"))
                        .occurredAt(fact == null || fact.occurredAt() == null ? null
                                : fact.occurredAt().toString())
                        .build())
                .publishedAt(article.getPublishedAt())
                .discoveredAt(article.getDiscoveredAt())
                .publicationTime(article.getPublicationTime())
                .xPost(ref)
                .build();
        return TextSignature.extract(input, industry.getGroupingPack());
    }

    private IndexedFact indexFact(long factId, long storyId, Analysis analysis,
                                  CanonicalSignature signature, Int8Vector vector,
                                  String embeddingModel, Article article, Instant now) {
        FactRecord fact = events.findFact(factId).orElse(null);
        if (fact == null) {
            return null;
        }
        int sourceCount = 0;
        Set<String> sources = new LinkedHashSet<>();
        List<CanonicalSignature> memberSignatures = new ArrayList<>();
        List<String> memberIds = new ArrayList<>();
        Long minMs = null;
        Long maxMs = null;
        boolean selected = Boolean.TRUE.equals(analysis.getSelected());
        boolean firstParty = signature.isFirstParty();
        for (FactArticleRecord membership : events.listFactArticlesForFacts(List.of(factId))) {
            if ("mention".equalsIgnoreCase(membership.role())) {
                continue;
            }
            Article member = content.findArticleById(membership.articleId()).orElse(null);
            if (member == null || (member.isBackfill() && (member.getPublishedAt() == null
                    || (member.getDiscoveredAt() != null
                    && member.getDiscoveredAt().isAfter(member.getPublishedAt().plus(Duration.ofHours(48))))))) {
                continue;
            }
            memberIds.add(member.getId());
            if (sources.add(member.getSourceId())) {
                sourceCount++;
            }
            if (member.getTimelineAt() != null) {
                long ms = observedAt(member, now).toEpochMilli();
                minMs = minMs == null ? ms : Math.min(minMs, ms);
                maxMs = maxMs == null ? ms : Math.max(maxMs, ms);
            }
            Analysis memberAnalysis = content.findLatestAnalysis(member.getId()).orElse(null);
            selected |= memberAnalysis != null && Boolean.TRUE.equals(memberAnalysis.getSelected());
            Source memberSource = publications.findSource(member.getSourceId()).orElse(null);
            firstParty |= memberSource != null && memberSource.getTier() == Tier.T1;
            CanonicalSignature memberSignature = signature(member, memberAnalysis, memberSource, fact);
            if (memberSignature != null) {
                memberSignatures.add(memberSignature);
            }
        }
        if (memberSignatures.isEmpty()) {
            memberSignatures.add(signature);
        }
        memberSignatures.sort(Comparator.comparing(CanonicalSignature::getId,
                Comparator.nullsLast(String::compareTo)));
        List<CanonicalSignature> repSigs = List.copyOf(
                memberSignatures.subList(0, Math.min(8, memberSignatures.size())));
        CanonicalSignature primary = GroupingPolicy.primaryRepSignature(repSigs);
        if (primary == null) {
            primary = signature;
        }
        Map<String, Int8Vector> articleVectors = memberVectors(memberIds, now, embeddingModel);
        List<Int8Vector> reps = new ArrayList<>();
        boolean currentAdded = false;
        for (String memberId : new LinkedHashSet<>(memberIds)) {
            Int8Vector memberVector = articleVectors.get(memberId);
            if (memberVector != null && reps.size() < 5) {
                reps.add(memberVector);
                currentAdded |= memberId.equals(article.getId());
            }
        }
        if (vector != null && !currentAdded && reps.size() < 5) {
            reps.add(0, vector);
        }
        if (reps.isEmpty() && vector != null) {
            reps.add(vector);
        }
        Int8Vector centroid = Int8VectorCodec.average(reps);
        return IndexedFact.builder()
                .factId(factId)
                .storyId(storyId)
                .evidenceVersion(1 + Math.max(1, sourceCount) + (firstParty ? 1 : 0))
                .factTitle(fact.title())
                .signature(primary)
                .repSigs(repSigs)
                .centroid(centroid)
                .repVecs(List.copyOf(reps))
                .minMs(minMs == null ? now.toEpochMilli() : minMs)
                .maxMs(maxMs == null ? now.toEpochMilli() : maxMs)
                .sourceCount(Math.max(1, sourceCount))
                .firstParty(firstParty)
                .launch(primary.getAction() == ActionClass.LAUNCH)
                .dateOnly(primary.isDateOnly())
                .selected(selected)
                .build();
    }

    private Map<String, Int8Vector> memberVectors(List<String> memberIds, Instant now, String model) {
        Map<String, Int8Vector> out = new LinkedHashMap<>();
        if (memberIds == null || memberIds.isEmpty()) {
            return out;
        }
        Set<String> wanted = new LinkedHashSet<>(memberIds);
        for (HotspotEventRepository.EmbeddingRecord record : events.listEmbeddingsSince(
                "article", now.minus(Duration.ofDays(65)))) {
            if (!wanted.contains(record.refId()) || out.containsKey(record.refId())) {
                continue;
            }
            if (model != null && !model.isBlank() && record.model() != null
                    && !record.model().isBlank() && !record.model().equals(model)) {
                continue;
            }
            Int8Vector decoded = Int8VectorCodec.decode(record.vecI8());
            if (decoded != null) {
                out.put(record.refId(), decoded);
            }
        }
        return out;
    }

    private void refreshFactMembers(long factId, long storyId, Instant now) {
        List<Long> factIds = events.listFactIdsByStory(storyId);
        for (Long otherFactId : factIds) {
            if (otherFactId.equals(factId)) {
                continue;
            }
            events.findFact(otherFactId).ifPresent(other -> {
                IndexedFact existing = index.activeFacts(now).stream()
                        .filter(f -> f.getFactId() == other.id())
                        .findFirst().orElse(null);
                if (existing != null) {
                    index.upsert(IndexedFact.builder()
                            .factId(existing.getFactId())
                            .storyId(storyId)
                            .evidenceVersion(existing.getEvidenceVersion())
                            .factTitle(existing.getFactTitle())
                            .signature(existing.getSignature())
                            .repSigs(existing.getRepSigs())
                            .centroid(existing.getCentroid())
                            .repVecs(existing.getRepVecs())
                            .minMs(existing.getMinMs())
                            .maxMs(existing.getMaxMs())
                            .sourceCount(existing.getSourceCount())
                            .firstParty(existing.isFirstParty())
                            .launch(existing.isLaunch())
                            .dateOnly(existing.isDateOnly())
                            .selected(existing.isSelected())
                            .build());
                }
            });
        }
    }

    private static JSONObject factFrame(Analysis analysis) {
        if (analysis == null || analysis.getOutput() == null) {
            return new JSONObject();
        }
        JSONObject output = HotspotJson.payload(analysis.getOutput());
        JSONObject fact = output.getJSONObject("fact");
        return fact == null ? new JSONObject() : fact;
    }

    private static String conditions(JSONObject frame) {
        if (frame == null) {
            return null;
        }
        Object raw = frame.get("conditions");
        if (raw instanceof JSONArray array) {
            List<String> parts = new ArrayList<>();
            for (Object item : array) {
                if (item instanceof JSONObject row) {
                    String text = row.getString("text");
                    if (text == null || text.isBlank()) {
                        text = row.getString("quote");
                    }
                    if (text != null && !text.isBlank()) {
                        parts.add(text.trim());
                    }
                } else if (item != null && !String.valueOf(item).isBlank()) {
                    parts.add(String.valueOf(item).trim());
                }
            }
            return parts.isEmpty() ? null : String.join("；", parts);
        }
        return raw == null ? null : String.valueOf(raw);
    }

    private static Instant occurredAt(String raw, Instant fallback) {
        if (raw != null && raw.matches("\\d{4}-\\d{2}-\\d{2}")) {
            try {
                return LocalDate.parse(raw).atStartOfDay(BEIJING).toInstant();
            } catch (RuntimeException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static List<Map<String, Object>> candidateMaps(List<ScoredCandidate> scored) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ScoredCandidate row : scored) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", row.factId());
            double score = row.cos() > 0 ? row.cos() : row.sim();
            map.put("score", Math.round(score * 1000d) / 1000d);
            out.add(map);
        }
        return out;
    }

    private static void markCandidate(List<Map<String, Object>> candidates, Long factId,
                                      String relation, double confidence) {
        if (factId == null) {
            return;
        }
        for (Map<String, Object> candidate : candidates) {
            Object value = candidate.get("id");
            if (value instanceof Number number && number.longValue() == factId) {
                candidate.put("relation", relation);
                candidate.put("confidence", confidence);
                return;
            }
        }
    }

    private static List<Map<String, Object>> signalCandidateMaps(
            List<GroupingPolicy.SignalTarget> targets, GroupingPolicy.SignalTarget accepted,
            String relation, double confidence, boolean includeAllRelations) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (GroupingPolicy.SignalTarget target : targets) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", target.factId());
            map.put("score", Math.round(target.score() * 1000d) / 1000d);
            boolean isAccepted = accepted != null && accepted.factId() == target.factId();
            if (isAccepted) {
                map.put("relation", relation == null ? "UNRELATED" : relation);
                map.put("confidence", confidence);
            } else if (includeAllRelations) {
                map.put("relation", "UNRELATED");
                map.put("confidence", confidence);
            }
            out.add(map);
        }
        return out;
    }

    private static String timeOf(Article article) {
        Instant at = article.getPublishedAt() != null
                ? article.getPublishedAt() : article.getTimelineAt();
        return HotspotReportFormat.describePublicationTime(at,
                article.getPublicationTime() == null ? null : article.getPublicationTime().toString());
    }

    private static Instant observedAt(Article article, Instant fallback) {
        if (article.getPublishedAt() != null) {
            return article.getPublishedAt();
        }
        return article.getDiscoveredAt() != null ? article.getDiscoveredAt() : fallback;
    }

    private static String xField(Article article, String key) {
        if (article.getXPost() == null) {
            return null;
        }
        JSONObject post = HotspotJson.object(article.getXPost());
        return post == null ? null : post.getString(key);
    }

    private static String quotedTweetId(Article article) {
        if (article.getXPost() == null) {
            return null;
        }
        JSONObject post = HotspotJson.object(article.getXPost());
        if (post == null) {
            return null;
        }
        JSONObject quoted = post.getJSONObject("quoted");
        if (quoted == null) {
            return null;
        }
        String id = quoted.getString("tweetId");
        if (id != null && !id.isBlank()) {
            return id;
        }
        String url = quoted.getString("url");
        if (url != null) {
            java.util.regex.Matcher matcher =
                    java.util.regex.Pattern.compile("/status/(\\d+)").matcher(url);
            if (matcher.find()) {
                return matcher.group(1);
            }
        }
        return null;
    }

    private boolean isRollingUrl(String url) {
        if (url == null || url.isBlank() || industry == null
                || industry.getGroupingPack() == null) {
            return false;
        }
        String lower = url.trim().toLowerCase(java.util.Locale.ROOT);
        for (String prefix : industry.getGroupingPack().getRollingUrlPrefixes()) {
            String normalized = prefix.toLowerCase(java.util.Locale.ROOT)
                    .replaceAll("/$", "");
            if (lower.equals(normalized) || lower.startsWith(normalized + "/")
                    || lower.startsWith(normalized + "?")
                    || lower.startsWith(normalized + "#")) {
                return true;
            }
        }
        return false;
    }

    private static boolean earlier(Article left, Article right) {
        Instant leftAt = left.getTimelineAt() != null ? left.getTimelineAt() : left.getPublishedAt();
        Instant rightAt = right.getTimelineAt() != null ? right.getTimelineAt() : right.getPublishedAt();
        if (leftAt == null) {
            return false;
        }
        return rightAt == null || leftAt.isBefore(rightAt);
    }

    private static IndexedFact findFact(List<IndexedFact> facts, long factId) {
        for (IndexedFact fact : facts) {
            if (fact.getFactId() == factId) {
                return fact;
            }
        }
        return null;
    }

    private List<IndexedFact> recallFacts(CanonicalSignature signature, Int8Vector vector,
                                          Instant now, int limit) {
        List<IndexedFact> active = index.activeFacts(now);
        Set<String> artifacts = signature == null || signature.getArtifacts() == null
                ? Set.of() : signature.getArtifacts();
        Set<String> entities = signature == null || signature.getEntities() == null
                ? Set.of() : signature.getEntities();
        Set<String> querySlots = new LinkedHashSet<>();
        if (signature != null && signature.getSlotTokens() != null) {
            for (String token : signature.getSlotTokens()) {
                if (token != null && (token.startsWith("PV:") || token.startsWith("AD:")
                        || token.startsWith("A:") || token.startsWith("B:"))) {
                    querySlots.add(token);
                }
            }
        }
        Set<Long> candidateIds = new LinkedHashSet<>();
        Map<String, Set<Long>> slotFacts = new LinkedHashMap<>();
        for (IndexedFact fact : active) {
            List<CanonicalSignature> reps = fact.getRepSigs() == null
                    ? List.of() : fact.getRepSigs();
            for (CanonicalSignature rep : reps) {
                if (rep == null) {
                    continue;
                }
                if (hasIntersection(rep.getArtifacts(), artifacts)) {
                    candidateIds.add(fact.getFactId());
                }
                if (!querySlots.isEmpty() && rep.getSlotTokens() != null) {
                    for (String token : querySlots) {
                        if (rep.getSlotTokens().contains(token)) {
                            slotFacts.computeIfAbsent(token, ignored -> new LinkedHashSet<>())
                                    .add(fact.getFactId());
                        }
                    }
                }
                if (vector == null && hasIntersection(rep.getEntities(), entities)) {
                    candidateIds.add(fact.getFactId());
                }
            }
        }
        for (Set<Long> ids : slotFacts.values()) {
            if (ids.size() <= SLOT_DF_CAP) {
                candidateIds.addAll(ids);
            }
        }
        List<RecallFact> scored = new ArrayList<>();
        if (vector != null) {
            for (IndexedFact fact : active) {
                boolean candidate = candidateIds.contains(fact.getFactId());
                if (fact.getCentroid() == null) {
                    double score = sparseScore(signature, fact);
                    if (score >= 0.25d || candidate) {
                        scored.add(new RecallFact(fact, score + (candidate ? 0.05d : 0d)));
                    }
                    continue;
                }
                double cosine = GroupingPolicy.factCosine(vector, fact);
                if (cosine >= GroupingPolicy.SIGNAL_MIN_COS || candidate) {
                    double dtDays = signature != null && signature.getEffMs() != null
                            && fact.getMaxMs() != null
                            ? Math.abs(signature.getEffMs() - fact.getMaxMs()) / 86_400_000d : 0d;
                    double decay = Math.exp(-Math.max(0d, dtDays - 2d) / 14d);
                    double score = cosine * (0.85d + 0.15d * decay)
                            + (candidate ? 0.05d : 0d);
                    scored.add(new RecallFact(fact, score));
                }
            }
        } else {
            List<IndexedFact> pool = candidateIds.isEmpty() ? active
                    : active.stream().filter(fact -> candidateIds.contains(fact.getFactId())).toList();
            for (IndexedFact fact : pool) {
                double score = sparseScore(signature, fact);
                if (score >= 0.22d || candidateIds.contains(fact.getFactId())) {
                    scored.add(new RecallFact(fact, score));
                }
            }
        }
        scored.sort(Comparator.comparingDouble(RecallFact::score).reversed()
                .thenComparingLong(row -> row.fact().getFactId()));
        return scored.stream().limit(limit).map(RecallFact::fact).toList();
    }

    private List<StoryCandidate> recallStories(CanonicalSignature signature, Int8Vector vector,
                                               Instant now, int limit) {
        List<RecallStory> scored = new ArrayList<>();
        for (StoryCandidate story : index.activeStories(now)) {
            double dtDays = signature != null && signature.getEffMs() != null
                    && story.getMaxMs() != null
                    ? Math.abs(signature.getEffMs() - story.getMaxMs()) / 86_400_000d : 0d;
            if (dtDays > GroupingPolicy.STORY_MAX_DAYS) {
                continue;
            }
            double score;
            if (vector != null && story.getCentroid() != null) {
                double cosine = bestCos(vector, story);
                if (cosine < GroupingPolicy.SIGNAL_MIN_COS - 0.04d) {
                    continue;
                }
                double decay = Math.exp(-Math.max(0d, dtDays - 7d) / 28d);
                score = cosine * (0.88d + 0.12d * decay);
            } else {
                score = storySparseScore(signature, story);
                if (score < 0.22d) {
                    continue;
                }
            }
            scored.add(new RecallStory(story, score));
        }
        scored.sort(Comparator.comparingDouble(RecallStory::score).reversed()
                .thenComparingLong(row -> row.story().getStoryId()));
        return scored.stream().limit(limit).map(RecallStory::story).toList();
    }

    private static double sparseScore(CanonicalSignature signature, IndexedFact fact) {
        double best = 0d;
        if (fact.getRepSigs() != null) {
            for (CanonicalSignature rep : fact.getRepSigs()) {
                best = Math.max(best, TextSignature.bilingualSim(signature, rep));
            }
        }
        return best;
    }

    private static double storySparseScore(CanonicalSignature signature, StoryCandidate story) {
        double best = 0d;
        if (story.getRepSigs() != null) {
            for (CanonicalSignature rep : story.getRepSigs()) {
                if (rep != null) {
                    best = Math.max(best, TextSignature.bilingualSim(signature, rep));
                }
            }
        }
        if (best == 0d && story.getCoreSignature() != null) {
            best = TextSignature.bilingualSim(signature, story.getCoreSignature());
        }
        return best;
    }

    private static boolean hasIntersection(Set<String> left, Set<String> right) {
        if (left == null || right == null || left.isEmpty() || right.isEmpty()) {
            return false;
        }
        for (String value : left) {
            if (right.contains(value)) {
                return true;
            }
        }
        return false;
    }

    private KeptMembership existingMembership(String articleId) {
        FactArticleRecord best = null;
        for (FactArticleRecord row : events.listFactArticlesByArticle(articleId)) {
            if (!"primary".equalsIgnoreCase(row.role()) && !"report".equalsIgnoreCase(row.role())) {
                continue;
            }
            FactRecord fact = events.findFact(row.factId()).orElse(null);
            if (fact == null || fact.storyId() == null) {
                continue;
            }
            Story story = events.findStoryById(fact.storyId()).orElse(null);
            if (story == null || story.getMergedInto() != null) {
                continue;
            }
            if (best == null || ("primary".equalsIgnoreCase(row.role())
                    && !"primary".equalsIgnoreCase(best.role()))) {
                best = row;
            }
        }
        if (best == null) {
            return null;
        }
        FactRecord fact = events.findFact(best.factId()).orElse(null);
        return fact == null ? null : new KeptMembership(fact.id(), fact.storyId());
    }

    private List<String> xIdentityKeys(Article article) {
        List<String> keys = new ArrayList<>();
        String replyTo = xField(article, "replyTo");
        if (replyTo != null && !replyTo.isBlank()) {
            keys.add("x:" + replyTo);
        }
        String quoted = quotedTweetId(article);
        if (quoted != null && !quoted.isBlank()) {
            keys.add("x:" + quoted);
        }
        return keys;
    }

    private ProcessResult applyManual(Article article, FactArticleRecord manual, Instant now) {
        FactRecord fact = events.findFact(manual.factId()).orElse(null);
        Long storyId = fact == null ? null : fact.storyId();
        events.updatePublicationGrouping(article.getId(), manual.factId(), storyId);
        markArticle(article, GroupingStatus.COMPLETE, null, now,
                HotspotSelectionValueService.MANUAL_SELECTION);
        return new ProcessResult(manual.factId(), storyId, "manual");
    }

    private static boolean retryable(RuntimeException error) {
        if (error instanceof HotspotException hotspot) {
            HotspotErrorCode code = hotspot.getErrorCode();
            if (code == HotspotErrorCode.BUDGET_EXHAUSTED
                    || code == HotspotErrorCode.UPSTREAM_UNAVAILABLE
                    || code == HotspotErrorCode.RATE_LIMITED
                    || code == HotspotErrorCode.SEARCH_BUSY) {
                return true;
            }
        }
        String message = error.getMessage() == null ? "" : error.getMessage().toLowerCase();
        return message.contains("budget") || message.contains("timeout")
                || message.contains("outage") || message.contains("busy")
                || message.contains("unavailable") || message.contains("429")
                || message.contains("503") || message.contains("shutdown");
    }

    private static String titleOfFact(List<IndexedFact> facts, long factId) {
        IndexedFact fact = findFact(facts, factId);
        return fact == null ? "" : firstNonBlank(fact.getFactTitle());
    }

    private static double bestCos(Int8Vector vector, StoryCandidate candidate) {
        return GroupingPolicy.bestCosine(vector, candidate.getCentroid(), candidate.getRepVecs());
    }

    private static int parseCandidateIndex(String id, int size) {
        if (id == null || !id.startsWith("C")) {
            return -1;
        }
        try {
            int index = Integer.parseInt(id.substring(1)) - 1;
            return index >= 0 && index < size ? index : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * 归组完成时一并落精选新增信息结论；不传结论表示保留原值。
     */
    private void markArticle(Article article, GroupingStatus status, String error, Instant now,
                             HotspotSelectionValueService.Selection selection) {
        Article current = content.findArticleById(article.getId()).orElse(null);
        if (current == null || current.getRevision() != article.getRevision()) {
            if (status == GroupingStatus.COMPLETE) {
                throw new SupersededException();
            }
            return;
        }
        Boolean addsValue = selection == null
                ? article.getSelectionAddsValue() : Boolean.valueOf(selection.addsValue());
        content.updateArticle(copy(article)
                .groupingStatus(status)
                .groupingError(HotspotJson.truncate(error, 2000))
                .groupedAt(status == GroupingStatus.COMPLETE ? now : article.getGroupedAt())
                .selectionAddsValue(addsValue)
                .selectionValueReason(selection == null
                        ? article.getSelectionValueReason() : selection.reason())
                .updatedAt(now)
                .build());
    }

    private static GrayVerdict parseVerdict(String raw) {
        if (raw == null) {
            return null;
        }
        return switch (raw.trim().toUpperCase()) {
            case "SAME_OCCURRENCE" -> GrayVerdict.SAME_OCCURRENCE;
            case "SAME_STORY" -> GrayVerdict.SAME_STORY;
            case "ROUNDUP" -> GrayVerdict.ROUNDUP;
            default -> GrayVerdict.UNRELATED;
        };
    }

    private static String firstString(Object value) {
        List<String> values = HotspotJson.stringList(value);
        return values.isEmpty() ? null : values.get(0);
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return "";
    }

    private static Article.ArticleBuilder copy(Article article) {
        return Article.builder()
                .id(article.getId())
                .sourceId(article.getSourceId())
                .identityKey(article.getIdentityKey())
                .url(article.getUrl())
                .title(article.getTitle())
                .author(article.getAuthor())
                .language(article.getLanguage())
                .publishedAt(article.getPublishedAt())
                .publishedAtClaim(article.getPublishedAtClaim())
                .publicationTime(article.getPublicationTime())
                .discoveredAt(article.getDiscoveredAt())
                .sourceUpdatedAt(article.getSourceUpdatedAt())
                .timelineAt(article.getTimelineAt())
                .backfill(article.isBackfill())
                .backfillReason(article.getBackfillReason())
                .revision(article.getRevision())
                .contentHash(article.getContentHash())
                .excerpt(article.getExcerpt())
                .bodyText(article.getBodyText())
                .bodyHtml(article.getBodyHtml())
                .bodyStatus(article.getBodyStatus())
                .media(article.getMedia())
                .xPost(article.getXPost())
                .xArticle(article.getXArticle())
                .raw(article.getRaw())
                .cover(article.getCover())
                .groupedAt(article.getGroupedAt())
                .processingState(article.getProcessingState())
                .processingError(article.getProcessingError())
                .processingQueuedAt(article.getProcessingQueuedAt())
                .processingAttempts(article.getProcessingAttempts())
                .processingRetryAt(article.getProcessingRetryAt())
                .processingAttemptTag(article.getProcessingAttemptTag())
                .groupingStatus(article.getGroupingStatus())
                .groupingReceiptId(article.getGroupingReceiptId())
                .groupingError(article.getGroupingError())
                .selectionAddsValue(article.getSelectionAddsValue())
                .selectionValueReason(article.getSelectionValueReason())
                .createdAt(article.getCreatedAt())
                .updatedAt(article.getUpdatedAt());
    }

    private record Embedding(String text, String model, byte[] encoded, Int8Vector vector) {
    }

    private record SignalGrayOutcome(Long receiptId, GroupingPolicy.SignalTarget accepted,
                                     String relation, double confidence) {
    }

    private record FactAttachOutcome(Long attachedFactId, FactRecord fact, boolean created,
                                     Long storyHint, String verdict,
                                     List<Map<String, Object>> candidates, Long receiptId) {
    }

    private record StoryAttachOutcome(long storyId, String verdict,
                                      List<Map<String, Object>> candidates, Long receiptId) {
    }

    private record KeptMembership(long factId, long storyId) {
    }

    private record GrayCall(Long receiptId, ScoredCandidate accepted, GrayDecision decision,
                            List<GrayCandidateDecision> decisions) {
    }

    private record GrayCandidateDecision(Long factId, Long storyId, String relation,
                                         double confidence) {
    }

    private record Modes(boolean hard) {
    }

    private record RecallFact(IndexedFact fact, double score) {
    }

    private record RecallStory(StoryCandidate story, double score) {
    }

    private record SignalBatchRequest(Article article, Analysis analysis, Source source,
                                      List<GroupingPolicy.SignalTarget> targets,
                                      List<StoryCandidate> cores,
                                      CompletableFuture<SignalGrayOutcome> future) {
    }

    private static final class SignalWaitingRing {
        private final long maxAgeMs;
        private final int maxEntries;
        private final int maxAttempts;
        private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();

        private SignalWaitingRing(int maxHours, int maxEntries, int maxAttempts) {
            this.maxAgeMs = maxHours * 3_600_000L;
            this.maxEntries = maxEntries;
            this.maxAttempts = maxAttempts;
        }

        synchronized Entry get(String articleId) {
            return entries.get(articleId);
        }

        synchronized void put(Entry entry) {
            entries.remove(entry.articleId);
            while (entries.size() >= maxEntries) {
                String oldest = entries.keySet().iterator().next();
                entries.remove(oldest);
            }
            entries.put(entry.articleId, entry);
        }

        synchronized void remove(String articleId) {
            entries.remove(articleId);
        }

        synchronized List<Entry> findMatchesForFact(long factId, int evidenceVersion,
                                                    CanonicalSignature factSig, Int8Vector factVec,
                                                    double minCos, long nowMs) {
            long cutoff = nowMs - maxAgeMs;
            List<Entry> matches = new ArrayList<>();
            var iterator = entries.entrySet().iterator();
            while (iterator.hasNext()) {
                Entry entry = iterator.next().getValue();
                if (entry.observedAtMs < cutoff) {
                    iterator.remove();
                    continue;
                }
                if (entry.attempts >= maxAttempts) {
                    continue;
                }
                if (entry.evaluatedVersions.getOrDefault(factId, 0) >= evidenceVersion) {
                    continue;
                }
                double score = factVec != null && entry.vec != null
                        ? Int8VectorCodec.dot(entry.vec, factVec)
                        : TextSignature.bilingualSim(entry.sig, factSig);
                double bar = factVec != null && entry.vec != null ? minCos : 0.34d;
                if (score >= bar) {
                    matches.add(entry);
                }
            }
            return matches;
        }

        private record Entry(String articleId, int revision, String sourceId, long observedAtMs,
                             Int8Vector vec, CanonicalSignature sig,
                             Map<Long, Integer> evaluatedVersions, int attempts) {
        }
    }

    private static final class SupersededException extends RuntimeException {
    }

    public record ProcessResult(Long factId, Long storyId, String verdict) {
        public static ProcessResult empty() {
            return new ProcessResult(null, null, "skipped");
        }
    }
}
