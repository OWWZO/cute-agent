package org.wwz.ai.application.hotspot.events;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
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
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.ScoredCandidate;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.StoryCandidate;
import org.wwz.ai.domain.hotspot.events.HotspotEditorialIndexPort;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.FactArticleRecord;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.FactRecord;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.GroupingDecisionRecord;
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
import java.util.concurrent.ConcurrentHashMap;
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

    /**
     * 新事实或证据升级后，把 48 小时内仍未挂接、文字签名相近的讨论帖重新入队。
     */
    public int rematchSignals(long factId, String excludeArticleId) {
        if (queue == null || index == null) {
            return 0;
        }
        Instant now = Instant.now();
        IndexedFact fact = index.activeFacts(now).stream()
                .filter(candidate -> candidate.getFactId() == factId)
                .findFirst().orElse(null);
        if (fact == null || fact.getSignature() == null) {
            return 0;
        }
        List<String> candidates = events.listUnattachedSignalArticleIds(
                now.minus(Duration.ofHours(48)), 500);
        int enqueued = 0;
        for (String id : candidates) {
            if (id.equals(excludeArticleId)) {
                continue;
            }
            Article candidate = content.findArticleById(id).orElse(null);
            if (candidate == null) {
                continue;
            }
            Source candidateSource = publications.findSource(candidate.getSourceId()).orElse(null);
            if (candidateSource == null) {
                continue;
            }
            Analysis candidateAnalysis = content.findLatestAnalysis(id).orElse(null);
            CanonicalSignature candidateSig = signature(candidate, candidateAnalysis, candidateSource, null);
            if (TextSignature.bilingualSim(candidateSig, fact.getSignature()) < 0.34d) {
                continue;
            }
            enqueueSignal(id, "rematch:" + id + ":" + factId);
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
        String scope = output.getString("scope");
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
            Embedding embedding = embed(article, analysis);
            if (embedding.vector() != null) {
                events.saveEmbedding("article", articleId, embedding.model(),
                        HotspotJson.sha256(embedding.text()), embedding.encoded(), now);
            }
            List<IndexedFact> recalled = recallFacts(signature, embedding.vector(), now, 8);
            List<ScoredCandidate> grayScored = recalled.stream().limit(5)
                    .map(fact -> new ScoredCandidate(fact.getFactId(), fact.getStoryId(),
                            GroupingPolicy.factCosine(embedding.vector(), fact), 0d, null, null))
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

        List<Long> previousStories = events.listDecisionStoryIds(articleId);
        events.deleteAutomaticMembership(articleId);
        events.deleteStorySignalsByArticle(articleId);
        CanonicalSignature signature = signature(article, analysis, source, null);
        Embedding embedding = embed(article, analysis);
        if (embedding.vector() != null) {
            events.saveEmbedding("article", articleId, embedding.model(),
                    HotspotJson.sha256(embedding.text()), embedding.encoded(), now);
        }
        FactAttachOutcome factOutcome = attachFact(article, analysis, signature,
                embedding.vector(), now);
        if (factOutcome.attachedFactId() == null) {
            events.updatePublicationGrouping(articleId, null, null);
            markArticle(article, GroupingStatus.COMPLETE, null, now, null);
            return new ProcessResult(null, null, "standalone");
        }
        recordMembership(article, analysis, source, factOutcome.attachedFactId(), now);
        StoryAttachOutcome storyOutcome = attachStory(article, analysis, signature,
                embedding.vector(), factOutcome, now);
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
                factOutcome.created() ? "new-fact" : "merged-fact");
    }

    private ProcessResult processSignal(Article article, Source source) {
        Instant now = Instant.now();
        try {
            Analysis analysis = content.findLatestAnalysis(article.getId()).orElse(null);
            if (source == null || source.getParticipationMode() == ParticipationMode.ISOLATED
                    || (analysis != null && analysis.getRelevance() == Relevance.BLOCK)) {
                events.deleteStorySignalsByArticle(article.getId());
                markArticle(article, GroupingStatus.COMPLETE, null, now, null);
                return new ProcessResult(null, null, "signal-skipped");
            }
            CanonicalSignature signature = signature(article, analysis, source, null);
            Embedding embedding = embed(article, analysis);
            List<StoryCandidate> cores = recallStories(signature, embedding.vector(), now, 16);
            GroupingPolicy.SignalAttachPlan plan = GroupingPolicy.evaluateSignalAttach(
                    signature, embedding.vector(), cores);
            if (plan.kind() == GroupingPolicy.SignalAttachKind.REJECT) {
                events.deleteStorySignalsByArticle(article.getId());
                events.saveGroupingDecision(new GroupingDecisionRecord(article.getId(), null, null,
                        "signal-unmatched", List.of(), null, now));
                markArticle(article, GroupingStatus.COMPLETE, null, now, null);
                return new ProcessResult(null, null, "signal-unmatched");
            }
            if (plan.kind() == GroupingPolicy.SignalAttachKind.AUTO_ATTACH && plan.target() != null) {
                GroupingPolicy.SignalTarget target = plan.target();
                events.saveGroupingDecision(new GroupingDecisionRecord(article.getId(),
                        target.factId(), target.storyId(), "signal",
                        signalCandidateMaps(plan.topCandidates(), target, "SAME_OCCURRENCE", 1.0d, false),
                        null, now));
                return attachSignal(article, source, target, now);
            }
            SignalGrayOutcome outcome = callSignalGray(article, analysis, source, plan.topCandidates(), cores);
            List<Map<String, Object>> candidates = signalCandidateMaps(plan.topCandidates(),
                    outcome.accepted(), outcome.relation(), outcome.confidence(), true);
            if (outcome.accepted() != null) {
                events.saveGroupingDecision(new GroupingDecisionRecord(article.getId(),
                        outcome.accepted().factId(), outcome.accepted().storyId(), "signal",
                        candidates, outcome.receiptId(), now));
                return attachSignal(article, source, outcome.accepted(), now);
            }
            events.saveGroupingDecision(new GroupingDecisionRecord(article.getId(), null, null,
                    "signal-unmatched", candidates, outcome.receiptId(), now));
            events.deleteStorySignalsByArticle(article.getId());
            markArticle(article, GroupingStatus.COMPLETE, null, now, null);
            return new ProcessResult(null, null, "signal-unmatched");
        } catch (RuntimeException e) {
            if (retryable(e)) {
                markArticle(article, GroupingStatus.PENDING, e.getMessage(), Instant.now(), null);
            } else {
                markArticle(article, GroupingStatus.FAILED, e.getMessage(), Instant.now(), null);
            }
            throw e;
        }
    }

    private ProcessResult attachSignal(Article article, Source source,
                                       GroupingPolicy.SignalTarget target, Instant now) {
        events.saveStorySignal(new StorySignalRecord(target.storyId(), article.getId(),
                participantKey(source), source.getId(), "signal",
                observedAt(article, now)));
        events.deleteStorySignalsByArticleExceptStory(article.getId(), target.storyId());
        markArticle(article, GroupingStatus.COMPLETE, null, now, null);
        return new ProcessResult(target.factId(), target.storyId(), "signal");
    }

    private SignalGrayOutcome callSignalGray(Article article, Analysis analysis, Source source,
                                             List<GroupingPolicy.SignalTarget> targets,
                                             List<StoryCandidate> cores) {
        Map<Long, StoryCandidate> coreByStory = new LinkedHashMap<>();
        for (StoryCandidate core : cores) {
            coreByStory.put(core.getStoryId(), core);
        }
        List<GroupingPolicy.SignalTarget> allowed = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        for (GroupingPolicy.SignalTarget target : targets) {
            StoryCandidate core = coreByStory.get(target.storyId());
            if (core == null) {
                continue;
            }
            allowed.add(target);
            lines.add(signalCandidateLine(allowed.size(), core, target));
        }
        if (allowed.isEmpty()) {
            return new SignalGrayOutcome(null, null, "UNRELATED", 0d);
        }
        String sourceName = source == null ? "" : source.getName();
        String body = HotspotJson.truncate(HotspotJson.collapse(
                firstNonBlank(analysis == null ? null : analysis.getSummaryZh(),
                        article.getExcerpt(), article.getBodyText())), 160);
        String postLine = "P1 [候选:" + candidateKeys(allowed.size()) + "] " + sourceName
                + "｜" + timeOf(article) + "｜" + HotspotJson.truncate(article.getTitle(), 180)
                + (body.isEmpty() ? "" : "｜" + body);
        String user = "【候选事件表】\n" + String.join("\n", lines)
                + "\n\n【待判断讨论帖】\n" + postLine
                + "\n\n请逐条判断每条讨论帖对应的候选事件编号与关系。";
        HotspotModelPort.ModelCompletion completion = modelPort.complete(
                HotspotModelPort.ModelRequest.builder()
                        .logicalKey("group-signal:" + article.getId() + ":"
                                + article.getRevision() + ":" + HotspotJson.sha256(user))
                        .purpose("signal_gray")
                        .subject("article:" + article.getId())
                        .promptVersion(industry.promptVersion("group-signal"))
                        .systemPrompt(industry.renderPrompt("group-signal", Map.of()))
                        .userPrompt(user)
                        .temperature(0.0d)
                        .build());
        JSONObject parsed = HotspotJson.parseObject(completion.getContent());
        JSONArray items = parsed == null ? null : parsed.getJSONArray("items");
        if (items == null || !completeSignalBatch(items)) {
            return new SignalGrayOutcome(completion.getReceiptId(), null, "UNRELATED", 0d);
        }
        for (int i = 0; i < items.size(); i++) {
            JSONObject item = items.getJSONObject(i);
            if (item == null || !"P1".equalsIgnoreCase(item.getString("post"))) {
                continue;
            }
            String relation = item.getString("relation");
            double confidence = item.getDoubleValue("confidence");
            String targetKey = item.getString("target");
            GroupingPolicy.SignalTarget matched = null;
            if (targetKey != null && targetKey.startsWith("C")) {
                try {
                    int index = Integer.parseInt(targetKey.substring(1)) - 1;
                    if (index >= 0 && index < allowed.size()) {
                        matched = allowed.get(index);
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
            return new SignalGrayOutcome(completion.getReceiptId(),
                    accepted ? matched : null, relation, confidence);
        }
        return new SignalGrayOutcome(completion.getReceiptId(), null, "UNRELATED", 0d);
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
                                         Int8Vector vector, Instant now) {
        List<IndexedFact> facts = recallFacts(signature, vector, now, 24);
        GroupingPolicy.FactAttachPlan plan = GroupingPolicy.evaluateFactAttach(signature, vector, facts);
        List<Map<String, Object>> candidates = candidateMaps(plan.scored());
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
            for (Long otherId : plan.mergeFactIds()) {
                if (otherId == null || otherId == factId) {
                    continue;
                }
                if (events.mergeFactInto(otherId, factId,
                        "自动归并同一事实（最后一篇 " + article.getId() + "）") && index != null) {
                    index.removeFact(otherId);
                }
            }
            events.saveGroupingDecision(new GroupingDecisionRecord(article.getId(), factId,
                    storyId, "AUTO_MERGE", candidates, null, now));
            return new FactAttachOutcome(factId, null, false, storyId);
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
                        events.saveGroupingDecision(new GroupingDecisionRecord(article.getId(),
                                chosen.factId(), chosen.storyId(), "GRAY_FACT_ACCEPTED",
                                candidates, receiptId, now));
                        return new FactAttachOutcome(chosen.factId(), null, false, chosen.storyId());
                    }
                    FactRecord fact = createFact(article, analysis, signature, now);
                    events.saveGroupingDecision(new GroupingDecisionRecord(article.getId(),
                            fact.id(), chosen.storyId(), "GRAY_FACT_NEW_FACT",
                            candidates, receiptId, now));
                    return new FactAttachOutcome(fact.id(), fact, true, chosen.storyId());
                }
                if (decision.verdict() == GrayVerdict.SAME_STORY) {
                    FactRecord fact = createFact(article, analysis, signature, now);
                    events.saveGroupingDecision(new GroupingDecisionRecord(article.getId(),
                            fact.id(), chosen.storyId(), "GRAY_FACT_NEW_FACT",
                            candidates, receiptId, now));
                    return new FactAttachOutcome(fact.id(), fact, true, chosen.storyId());
                }
            }
            events.saveGroupingDecision(new GroupingDecisionRecord(article.getId(), null, null,
                    "GRAY_FACT_REJECTED", candidates, receiptId, now));
        }
        FactRecord fact = createFact(article, analysis, signature, now);
        events.saveGroupingDecision(new GroupingDecisionRecord(article.getId(), fact.id(), null,
                "NEW_FACT", candidates, receiptId, now));
        return new FactAttachOutcome(fact.id(), fact, true, null);
    }

    private StoryAttachOutcome attachStory(Article article, Analysis analysis, CanonicalSignature signature,
                                           Int8Vector vector, FactAttachOutcome factOutcome, Instant now) {
        Long storyId = null;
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
            List<StoryCandidate> stories = recallStories(signature, vector, now, 16);
            GroupingPolicy.StoryAttachPlan plan = GroupingPolicy.evaluateStoryAttach(signature, vector, stories);
            Long receiptId = null;
            if (plan.kind() == GroupingPolicy.StoryAttachKind.ATTACH_STORY && plan.storyId() != null) {
                storyId = plan.storyId();
                events.saveGroupingDecision(new GroupingDecisionRecord(article.getId(),
                        factOutcome.attachedFactId(), storyId, "ATTACH_STORY",
                        List.of(), null, now));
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
                    receiptId = call.receiptId();
                    if (call.accepted() != null) {
                        IndexedFact coreFact = index.activeFacts(now).stream()
                                .filter(fact -> fact.getFactId() == call.accepted().factId())
                                .findFirst().orElse(null);
                        boolean spanOk = coreFact == null
                                || GroupingPolicy.withinFactSpan(signature, coreFact);
                        if (call.decision() != null
                                && call.decision().verdict() == GrayVerdict.SAME_OCCURRENCE
                                && !spanOk) {
                            events.saveGroupingDecision(new GroupingDecisionRecord(article.getId(),
                                    factOutcome.attachedFactId(), null, "GRAY_STORY_REJECTED",
                                    storyCandidates, receiptId, now));
                        } else {
                            storyId = call.accepted().storyId();
                            events.saveGroupingDecision(new GroupingDecisionRecord(article.getId(),
                                    factOutcome.attachedFactId(), storyId, "GRAY_STORY_ACCEPTED",
                                    storyCandidates, receiptId, now));
                        }
                    } else {
                        events.saveGroupingDecision(new GroupingDecisionRecord(article.getId(),
                                factOutcome.attachedFactId(), null, "GRAY_STORY_REJECTED",
                                storyCandidates, receiptId, now));
                    }
                }
                if (storyId == null) {
                    Story story = createStory(article, analysis, signature, now);
                    storyId = story.getId();
                    events.saveGroupingDecision(new GroupingDecisionRecord(article.getId(),
                            factOutcome.attachedFactId(), storyId, "NEW_STORY",
                            List.of(), receiptId, now));
                }
            }
        }
        linkFactToStory(factOutcome.attachedFactId(), storyId, now);
        updateStoryTimes(storyId, article, now);
        return new StoryAttachOutcome(storyId);
    }

    private GrayCall callGray(String mode, Article article, Analysis analysis,
                              List<ScoredCandidate> candidates, List<String> titles) {
        JSONArray list = new JSONArray();
        int index = 0;
        for (ScoredCandidate candidate : candidates) {
            JSONObject row = candidateView(mode, candidate,
                    titles.get(index) == null ? "" : titles.get(index));
            row.put("id", "C" + (index + 1));
            list.add(row);
            index++;
        }
        JSONObject user = new JSONObject();
        String title = HotspotJson.collapse(analysis == null ? null : analysis.getTitleZh());
        user.put("title", title.isEmpty() ? article.getTitle() : title);
        user.put("summary", HotspotJson.truncate(firstNonBlank(
                analysis == null ? null : analysis.getSummaryZh(),
                article.getExcerpt(), article.getTitle()), 260));
        Source querySource = publications.findSource(article.getSourceId()).orElse(null);
        user.put("source", querySource == null ? "" : querySource.getName());
        user.put("firstParty", querySource != null && querySource.getTier() == Tier.T1);
        user.put("publishedAt", timeOf(article));
        JSONObject frame = factFrame(analysis);
        if (!frame.isEmpty()) {
            user.put("fact", frame);
        }
        if (analysis != null && analysis.getOutput() != null) {
            JSONObject output = HotspotJson.payload(analysis.getOutput());
            if (output.getString("scope") != null) {
                user.put("scope", output.getString("scope"));
            }
        }
        user.put("candidates", list);
        HotspotModelPort.ModelCompletion completion = modelPort.complete(
                HotspotModelPort.ModelRequest.builder()
                        .logicalKey("group-gray:" + mode + ":" + article.getId() + ":"
                                + article.getRevision() + ":" + HotspotJson.sha256(user.toJSONString()))
                        .purpose("group_gray")
                        .subject("article:" + article.getId() + "@" + article.getRevision())
                        .promptVersion(industry.promptVersion("group-gray"))
                        .systemPrompt(industry.renderPrompt("group-gray", Map.of()))
                        .userPrompt(user.toJSONString())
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

    private JSONObject candidateView(String mode, ScoredCandidate candidate, String fallbackTitle) {
        JSONObject row = new JSONObject();
        if ("FACT".equals(mode)) {
            row.put("factId", candidate.factId());
        } else {
            row.put("storyId", candidate.storyId());
        }
        FactRecord fact = events.findFact(candidate.factId()).orElse(null);
        Article member = null;
        String memberRole = null;
        if (fact != null) {
            for (FactArticleRecord membership : events.listFactArticlesForFacts(List.of(fact.id()))) {
                if ("mention".equalsIgnoreCase(membership.role())) {
                    continue;
                }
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
        Source memberSource = member == null ? null
                : publications.findSource(member.getSourceId()).orElse(null);
        String title = fallbackTitle == null || fallbackTitle.isBlank()
                ? (fact == null ? "" : firstNonBlank(fact.title())) : fallbackTitle;
        row.put("title", HotspotJson.truncate(title, 240));
        row.put("factTitle", HotspotJson.truncate(fact == null ? title : firstNonBlank(fact.title()), 120));
        row.put("summary", HotspotJson.truncate(memberAnalysis == null ? ""
                : firstNonBlank(memberAnalysis.getSummaryZh()), 220));
        row.put("source", memberSource == null ? "" : memberSource.getName());
        row.put("firstParty", memberSource != null && memberSource.getTier() == Tier.T1);
        row.put("publishedAt", member == null ? "未知" : timeOf(member));
        return row;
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

    private static boolean completeSignalBatch(JSONArray items) {
        if (items == null || items.size() != 1) {
            return false;
        }
        JSONObject item = items.getJSONObject(0);
        return item != null && "P1".equalsIgnoreCase(item.getString("post"));
    }

    private static void enrichCandidates(List<Map<String, Object>> candidates, GrayCall call,
                                         boolean factMode) {
        if (call.decisions() == null || call.decisions().isEmpty()) {
            return;
        }
        for (Map<String, Object> candidate : candidates) {
            for (GrayCandidateDecision decision : call.decisions()) {
                Long key = factMode ? decision.factId() : decision.storyId();
                Object value = candidate.get(factMode ? "factId" : "storyId");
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
            if (events.countStoryEvidence(oldStoryId) > 0) {
                continue;
            }
            events.mergeStory(oldStoryId, currentStoryId,
                    "报道已移出且不再有有效证据，旧事件合并到当前事件（最后一篇 " + articleId + "）");
            merged = true;
        }
        if (merged) {
            index.refresh(now);
        }
    }

    private void recordEditorialSignal(long storyId, Article article, Source source, Instant now) {
        if (source == null) {
            return;
        }
        events.saveStorySignal(new StorySignalRecord(storyId, article.getId(),
                participantKey(source), source.getId(), "editorial",
                observedAt(article, now)));
    }

    private static String participantKey(Source source) {
        if (source.getSignalGroupId() != null && !source.getSignalGroupId().isBlank()) {
            return "group:" + source.getSignalGroupId().trim();
        }
        return "source:" + source.getId();
    }

    private Embedding embed(Article article, Analysis analysis) {
        String text = firstNonBlank(analysis == null ? null : analysis.getTitleZh(), article.getTitle()) + " "
                + firstNonBlank(analysis == null ? null : analysis.getSummaryZh(),
                article.getExcerpt(), "")
                + " " + firstNonBlank(article.getBodyText(), "");
        text = HotspotJson.truncate(text, 8000);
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
        String scope = output == null || output.getString("scope") == null
                ? "single" : output.getString("scope");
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
                .publicationTime(article.getPublicationTime() == null ? null
                        : article.getPublicationTime().toString())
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
        if (vector != null) {
            reps.add(vector);
        }
        for (String memberId : memberIds) {
            Int8Vector memberVector = articleVectors.get(memberId);
            if (memberVector != null && reps.size() < 5) {
                reps.add(memberVector);
            }
        }
        Int8Vector centroid = Int8VectorCodec.average(reps);
        return IndexedFact.builder()
                .factId(factId)
                .storyId(storyId)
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
        Object raw = frame.get("conditions");
        if (raw instanceof JSONArray array) {
            List<String> parts = new ArrayList<>();
            for (Object item : array) {
                if (item instanceof JSONObject row) {
                    String text = row.getString("text");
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
            map.put("factId", row.factId());
            map.put("storyId", row.storyId());
            map.put("cos", row.cos());
            map.put("sim", row.sim());
            map.put("conflict", row.conflict() == null ? null : row.conflict().name());
            out.add(map);
        }
        return out;
    }

    private static List<Map<String, Object>> signalCandidateMaps(
            List<GroupingPolicy.SignalTarget> targets, GroupingPolicy.SignalTarget accepted,
            String relation, double confidence, boolean includeAllRelations) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (GroupingPolicy.SignalTarget target : targets) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("factId", target.factId());
            map.put("storyId", target.storyId());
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

    private static String candidateKeys(int count) {
        StringBuilder keys = new StringBuilder();
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                keys.append(",");
            }
            keys.append("C").append(i + 1);
        }
        return keys.toString();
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
        List<RecallFact> scored = new ArrayList<>();
        for (IndexedFact fact : index.activeFacts(now)) {
            double score;
            if (vector != null && fact.getCentroid() != null) {
                score = GroupingPolicy.factCosine(vector, fact);
                if (score < GroupingPolicy.SIGNAL_MIN_COS && sparseScore(signature, fact) < 0.22d) {
                    continue;
                }
            } else {
                score = sparseScore(signature, fact);
                if (score < 0.22d) {
                    continue;
                }
            }
            scored.add(new RecallFact(fact, score));
        }
        scored.sort(Comparator.comparingDouble(RecallFact::score).reversed()
                .thenComparingLong(row -> row.fact().getFactId()));
        return scored.stream().limit(limit).map(RecallFact::fact).toList();
    }

    private List<StoryCandidate> recallStories(CanonicalSignature signature, Int8Vector vector,
                                               Instant now, int limit) {
        List<RecallStory> scored = new ArrayList<>();
        long effMs = signature.getEffMs() == null ? 0L : signature.getEffMs();
        for (StoryCandidate story : index.activeStories(now)) {
            long maxMs = story.getMaxMs() == null ? effMs : story.getMaxMs();
            double dtDays = Math.abs(effMs - maxMs) / 86_400_000d;
            if (dtDays > 60d) {
                continue;
            }
            double score;
            if (vector != null && story.getCentroid() != null) {
                score = bestCos(vector, story);
                if (score < GroupingPolicy.SIGNAL_MIN_COS - 0.04d) {
                    continue;
                }
            } else {
                score = 0d;
                if (story.getCoreSignature() != null) {
                    score = TextSignature.bilingualSim(signature, story.getCoreSignature());
                }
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

    private record FactAttachOutcome(Long attachedFactId, FactRecord fact, boolean created, Long storyHint) {
    }

    private record StoryAttachOutcome(long storyId) {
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

    private static final class SupersededException extends RuntimeException {
    }

    public record ProcessResult(Long factId, Long storyId, String verdict) {
        public static ProcessResult empty() {
            return new ProcessResult(null, null, "skipped");
        }
    }
}
