package org.wwz.ai.application.hotspot.events;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.application.hotspot.publication.HotspotPublicationService;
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

import java.time.Instant;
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

    public ProcessResult process(String articleId) {
        Article article = content.findArticleById(articleId).orElse(null);
        if (article == null) {
            return ProcessResult.empty();
        }
        Source source = publications.findSource(article.getSourceId()).orElse(null);
        if (source == null || source.getParticipationMode() != ParticipationMode.EDITORIAL) {
            return processSignal(article, source);
        }
        ProcessResult result;
        try {
            result = processEditorial(article, source);
        } catch (RuntimeException e) {
            markArticle(article, GroupingStatus.FAILED, e.getMessage(), Instant.now(), null);
            publicationService.rebuild(articleId);
            throw e;
        }
        publicationService.rebuild(articleId);
        return result;
    }

    private ProcessResult processEditorial(Article article, Source source) {
        String articleId = article.getId();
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
            FactRecord fact = events.findFact(manual.get().factId()).orElse(null);
            Long storyId = fact == null ? null : fact.storyId();
            events.updatePublicationGrouping(articleId, manual.get().factId(), storyId);
            markArticle(article, GroupingStatus.COMPLETE, null, now,
                    HotspotSelectionValueService.MANUAL_SELECTION);
            return new ProcessResult(manual.get().factId(), storyId, "manual");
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
        if ("composite".equalsIgnoreCase(output.getString("scope"))) {
            events.deleteAutomaticMembership(articleId);
            events.deleteStorySignalsByArticle(articleId);
            events.updatePublicationGrouping(articleId, null, null);
            events.saveGroupingDecision(new GroupingDecisionRecord(articleId, null, null,
                    "roundup", List.of(), null, now));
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
            events.saveEmbedding("article", articleId, DEFAULT_EMBEDDING_MODEL,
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
                analysis, signature, embedding.vector(), article, now);
        if (indexed != null) {
            index.upsert(indexed);
            refreshFactMembers(factOutcome.attachedFactId(), storyOutcome.storyId(), now);
        }
        mergeEmptiedStories(previousStories, storyOutcome.storyId(), articleId, now);
        Long ownFactId = HotspotSelectionValueService.isHistorical(article)
                ? null : factOutcome.attachedFactId();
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
            events.deleteStorySignalsByArticle(article.getId());
            if (source == null || source.getParticipationMode() == ParticipationMode.ISOLATED
                    || (analysis != null && analysis.getRelevance() == Relevance.BLOCK)) {
                markArticle(article, GroupingStatus.COMPLETE, null, now, null);
                return new ProcessResult(null, null, "signal-skipped");
            }
            CanonicalSignature signature = signature(article, analysis, source, null);
            Embedding embedding = embed(article, analysis);
            if (embedding.vector() != null) {
                events.saveEmbedding("article", article.getId(), DEFAULT_EMBEDDING_MODEL,
                        HotspotJson.sha256(embedding.text()), embedding.encoded(), now);
            }
            IndexedFact best = null;
            double bestScore = Double.NEGATIVE_INFINITY;
            for (IndexedFact candidate : index.activeFacts(now)) {
                if (candidate.getSignature() == null) {
                    continue;
                }
                if (TextSignature.hardConflictCheck(signature, candidate.getSignature()).level() != null) {
                    continue;
                }
                double sim = TextSignature.bilingualSim(signature, candidate.getSignature());
                double cos = embedding.vector() == null ? 0d
                        : GroupingPolicy.factCosine(embedding.vector(), candidate);
                double score = cos > 0d ? cos : sim;
                if (score > bestScore) {
                    bestScore = score;
                    best = candidate;
                }
            }
            if (best != null && best.getStoryId() > 0
                    && (bestScore >= GroupingPolicy.SIGNAL_MIN_COS
                    || bestScore >= GroupingPolicy.STORY_GRAY_SIM)) {
                events.saveStorySignal(new StorySignalRecord(best.getStoryId(), article.getId(),
                        participantKey(source), source.getId(), "signal",
                        article.getTimelineAt() == null ? now : article.getTimelineAt()));
                markArticle(article, GroupingStatus.COMPLETE, null, now, null);
                return new ProcessResult(best.getFactId(), best.getStoryId(), "signal");
            }
            markArticle(article, GroupingStatus.COMPLETE, null, now, null);
            return new ProcessResult(null, null, "signal-unmatched");
        } catch (RuntimeException e) {
            markArticle(article, GroupingStatus.FAILED, e.getMessage(), Instant.now(), null);
            throw e;
        }
    }

    private FactAttachOutcome attachFact(Article article, Analysis analysis, CanonicalSignature signature,
                                         Int8Vector vector, Instant now) {
        List<IndexedFact> facts = index.activeFacts(now);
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
                    events.saveGroupingDecision(new GroupingDecisionRecord(article.getId(),
                            chosen.factId(), chosen.storyId(), "GRAY_FACT_ACCEPTED",
                            candidates, receiptId, now));
                    return new FactAttachOutcome(chosen.factId(), null, false, chosen.storyId());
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
            List<StoryCandidate> stories = index.activeStories(now);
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
                        storyId = call.accepted().storyId();
                        events.saveGroupingDecision(new GroupingDecisionRecord(article.getId(),
                                factOutcome.attachedFactId(), storyId, "GRAY_STORY_ACCEPTED",
                                storyCandidates, receiptId, now));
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
            JSONObject row = new JSONObject();
            row.put("id", "C" + (index + 1));
            if ("FACT".equals(mode)) {
                row.put("factId", candidate.factId());
            } else {
                row.put("storyId", candidate.storyId());
            }
            row.put("title", titles.get(index) == null ? "" : titles.get(index));
            list.add(row);
            index++;
        }
        JSONObject user = new JSONObject();
        String title = HotspotJson.collapse(analysis == null ? null : analysis.getTitleZh());
        user.put("title", title.isEmpty() ? article.getTitle() : title);
        user.put("body", HotspotJson.truncate(firstNonBlank(analysis == null ? null : analysis.getSummaryZh(),
                article.getExcerpt(), article.getBodyText()), 4000));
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
        if (decisions != null) {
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
        boolean firstParty = source != null && source.getOwnerEntityId() != null
                && !source.getOwnerEntityId().isBlank();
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
        for (Long oldStoryId : previousStories) {
            if (oldStoryId == null || oldStoryId == currentStoryId) {
                continue;
            }
            Story old = events.findStoryById(oldStoryId).orElse(null);
            if (old == null || old.getMergedInto() != null) {
                continue;
            }
            if (events.countStoryEvidence(oldStoryId) > 0) {
                continue;
            }
            events.mergeStory(oldStoryId, currentStoryId,
                    "报道已移出且不再有有效证据，旧事件合并到当前事件（最后一篇 " + articleId + "）");
            for (Long factId : events.listFactIdsByStory(currentStoryId)) {
                if (!factId.equals(oldStoryId)) {
                    events.findFact(factId).ifPresent(fact -> {
                        if (fact.storyId() != null && fact.storyId().equals(currentStoryId)) {
                            index.upsert(IndexedFact.builder()
                                    .factId(fact.id())
                                    .storyId(currentStoryId)
                                    .factTitle(fact.title())
                                    .minMs(now.toEpochMilli())
                                    .maxMs(now.toEpochMilli())
                                    .sourceCount(1)
                                    .build());
                        }
                    });
                }
            }
        }
    }

    private void recordEditorialSignal(long storyId, Article article, Source source, Instant now) {
        if (source == null) {
            return;
        }
        events.saveStorySignal(new StorySignalRecord(storyId, article.getId(),
                participantKey(source), source.getId(), "editorial",
                article.getTimelineAt() == null ? now : article.getTimelineAt()));
    }

    private static String participantKey(Source source) {
        if (source.getSignalGroupId() != null && !source.getSignalGroupId().isBlank()) {
            return "group:" + source.getSignalGroupId().trim();
        }
        if (source.getOwnerEntityId() != null && !source.getOwnerEntityId().isBlank()) {
            return "owner:" + source.getOwnerEntityId().trim();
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
            return new Embedding(text, null, null);
        }
        byte[] encoded = Int8VectorCodec.encode(batch.getVectors().get(0));
        return new Embedding(text, encoded, Int8VectorCodec.decode(encoded));
    }

    private CanonicalSignature signature(Article article, Analysis analysis, Source source,
                                         FactRecord fact) {
        JSONObject post = article.getXPost() == null ? null : HotspotJson.payload(article.getXPost());
        SignatureInput.XPostRef ref = post == null ? null : SignatureInput.XPostRef.builder()
                .tweetId(post.getString("tweetId"))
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
                        article.getExcerpt()), 800))
                .url(article.getUrl())
                .sourceId(article.getSourceId())
                .sourceName(source == null ? null : source.getName())
                .firstParty(source != null && source.getOwnerEntityId() != null)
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
                                  Article article, Instant now) {
        FactRecord fact = events.findFact(factId).orElse(null);
        if (fact == null) {
            return null;
        }
        int sourceCount = 0;
        Set<String> sources = new LinkedHashSet<>();
        Long minMs = null;
        Long maxMs = null;
        boolean selected = Boolean.TRUE.equals(analysis.getSelected());
        boolean firstParty = signature.isFirstParty();
        for (FactArticleRecord membership : events.listFactArticlesForFacts(List.of(factId))) {
            if ("mention".equalsIgnoreCase(membership.role())) {
                continue;
            }
            Article member = content.findArticleById(membership.articleId()).orElse(null);
            if (member == null || member.isBackfill()) {
                continue;
            }
            if (sources.add(member.getSourceId())) {
                sourceCount++;
            }
            if (member.getTimelineAt() != null) {
                long ms = member.getTimelineAt().toEpochMilli();
                minMs = minMs == null ? ms : Math.min(minMs, ms);
                maxMs = maxMs == null ? ms : Math.max(maxMs, ms);
            }
            Analysis memberAnalysis = content.findLatestAnalysis(member.getId()).orElse(null);
            selected |= memberAnalysis != null && Boolean.TRUE.equals(memberAnalysis.getSelected());
            Source memberSource = publications.findSource(member.getSourceId()).orElse(null);
            firstParty |= memberSource != null && memberSource.getOwnerEntityId() != null;
        }
        List<Int8Vector> reps = vector == null ? List.of() : List.of(vector);
        return IndexedFact.builder()
                .factId(factId)
                .storyId(storyId)
                .factTitle(fact.title())
                .signature(signature)
                .centroid(vector)
                .repVecs(reps)
                .minMs(minMs == null ? now.toEpochMilli() : minMs)
                .maxMs(maxMs == null ? now.toEpochMilli() : maxMs)
                .sourceCount(Math.max(1, sourceCount))
                .firstParty(firstParty)
                .launch(signature.getAction() == ActionClass.LAUNCH)
                .dateOnly(signature.isDateOnly())
                .selected(selected)
                .build();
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

    private static IndexedFact findFact(List<IndexedFact> facts, long factId) {
        for (IndexedFact fact : facts) {
            if (fact.getFactId() == factId) {
                return fact;
            }
        }
        return null;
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
        content.updateArticle(copy(article)
                .groupingStatus(status)
                .groupingError(HotspotJson.truncate(error, 2000))
                .groupedAt(status == GroupingStatus.COMPLETE ? now : article.getGroupedAt())
                .selectionAddsValue(selection == null
                        ? article.getSelectionAddsValue() : selection.addsValue())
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

    private record Embedding(String text, byte[] encoded, Int8Vector vector) {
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

    public record ProcessResult(Long factId, Long storyId, String verdict) {
        public static ProcessResult empty() {
            return new ProcessResult(null, null, "skipped");
        }
    }
}
