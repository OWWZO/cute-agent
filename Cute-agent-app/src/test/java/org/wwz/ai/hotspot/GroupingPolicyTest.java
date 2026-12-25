package org.wwz.ai.hotspot;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.application.hotspot.events.HotspotGroupingService;
import org.wwz.ai.application.hotspot.events.HotspotSelectionValueService;
import org.wwz.ai.application.hotspot.publication.HotspotPublicationService;
import org.wwz.ai.domain.hotspot.content.HotspotContentRepository;
import org.wwz.ai.domain.hotspot.events.CanonicalSignature;
import org.wwz.ai.domain.hotspot.events.ConflictLevel;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.FactAttachKind;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.GrayDecision;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.GrayMode;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.GrayVerdict;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.IndexedFact;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.ScoredCandidate;
import org.wwz.ai.domain.hotspot.events.HotspotEditorialIndexPort;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.FactArticleRecord;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.FactRecord;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.GroupingOverrideRecord;
import org.wwz.ai.domain.hotspot.events.Int8Vector;
import org.wwz.ai.domain.hotspot.events.Int8VectorCodec;
import org.wwz.ai.domain.hotspot.events.SignatureInput;
import org.wwz.ai.domain.hotspot.events.TextSignature;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.provider.HotspotEmbeddingPort;
import org.wwz.ai.domain.hotspot.provider.HotspotModelPort;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;
import org.wwz.ai.types.hotspot.enums.ParticipationMode;

import java.time.Instant;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

public class GroupingPolicyTest {

    private static final Instant DAY = Instant.parse("2026-12-20T08:00:00Z");

    @Test
    public void int8VectorRoundTripPreservesCosine() {
        byte[] one = Int8VectorCodec.encode(new float[]{1f, 0f, 0f});
        byte[] two = Int8VectorCodec.encode(new float[]{0.85f, 0.5268f, 0f});
        Int8Vector first = Int8VectorCodec.decode(one);
        Int8Vector second = Int8VectorCodec.decode(two);
        Assert.assertNotNull(first);
        Assert.assertNotNull(second);
        Assert.assertEquals(3, first.dimensions());
        Assert.assertEquals(1.0, Int8VectorCodec.dot(first, first), 0.01);
        Assert.assertEquals(0.85, Int8VectorCodec.dot(first, second), 0.02);
        Assert.assertNotNull(Int8VectorCodec.decodeToFloat(second));
    }

    @Test
    public void textSignatureDetectsRoundupsVersionsAndSimilarity() {
        CanonicalSignature a = signature("a", "OpenAI 发布 GPT-5.2 模型", "OpenAI 发布 GPT-5.2 模型");
        CanonicalSignature b = signature("b", "OpenAI 发布 GPT-5.2 模型", "OpenAI 发布 GPT-5.2 模型");
        Assert.assertTrue(TextSignature.bilingualSim(a, b) > 0.8);
        Assert.assertNull(TextSignature.hardConflictCheck(a, b).level());

        CanonicalSignature roundup = signature("r", "【日报】OpenAI 发布 GPT-5.2 与 Anthropic 发布 Claude 4",
                "【日报】AI 资讯汇总");
        Assert.assertTrue(roundup.isRoundup());
        Assert.assertEquals(ConflictLevel.HARD_M,
                TextSignature.hardConflictCheck(a, roundup).level());

        CanonicalSignature v1 = signature("v1", "OpenAI 发布 v1.2.3", "OpenAI 发布 v1.2.3");
        CanonicalSignature v2 = signature("v2", "OpenAI 发布 v2.0.0", "OpenAI 发布 v2.0.0");
        Assert.assertEquals(ConflictLevel.HARD_D,
                TextSignature.hardConflictCheck(v1, v2).level());
    }

    @Test
    public void autoMergeAndGrayBandRespectThresholds() {
        CanonicalSignature signature = signature("q", "OpenAI 发布 GPT-5.2 模型", "OpenAI 发布 GPT-5.2 模型");
        Int8Vector query = Int8VectorCodec.decode(Int8VectorCodec.encode(new float[]{1f, 0f, 0f}));
        IndexedFact same = fact(1L, 10L, signature,
                Int8VectorCodec.decode(Int8VectorCodec.encode(new float[]{1f, 0f, 0f})));
        GroupingPolicy.FactAttachPlan auto = GroupingPolicy.evaluateFactAttach(
                signature, query, List.of(same));
        Assert.assertEquals(FactAttachKind.AUTO_MERGE, auto.kind());
        Assert.assertEquals(List.of(1L), auto.mergeFactIds());

        IndexedFact gray = fact(2L, 11L, signature,
                Int8VectorCodec.decode(Int8VectorCodec.encode(new float[]{0.85f, 0.5268f, 0f})));
        GroupingPolicy.FactAttachPlan grayPlan = GroupingPolicy.evaluateFactAttach(
                signature, query, List.of(gray));
        Assert.assertEquals(FactAttachKind.GRAY_FACT, grayPlan.kind());
        Assert.assertFalse(grayPlan.grayCandidates().isEmpty());
        ScoredCandidate scored = grayPlan.grayCandidates().get(0);
        Assert.assertTrue(scored.cos() >= GroupingPolicy.FACT_GRAY_COS);
        Assert.assertTrue(scored.cos() < GroupingPolicy.FACT_AUTO_COS);
    }

    @Test
    public void hardConflictBlocksAutoAndGrayAttachment() {
        CanonicalSignature querySignature = signature("q", "OpenAI 发布 GPT-5.2 模型", "OpenAI 发布 GPT-5.2 模型");
        CanonicalSignature roundup = signature("r", "【日报】OpenAI 发布 GPT-5.2 与 Anthropic 发布 Claude 4",
                "【日报】AI 资讯汇总");
        Int8Vector query = Int8VectorCodec.decode(Int8VectorCodec.encode(new float[]{1f, 0f, 0f}));
        GroupingPolicy.FactAttachPlan plan = GroupingPolicy.evaluateFactAttach(
                querySignature, query, List.of(fact(3L, 12L, roundup, query)));
        Assert.assertEquals(FactAttachKind.NO_FACT_MATCH, plan.kind());
        Assert.assertTrue(plan.grayCandidates().isEmpty());
    }

    @Test
    public void conflictGuardedUnionFindMergesOnlyCompatibleComponents() {
        CanonicalSignature first = signature("1", "OpenAI 发布 GPT-5.2 模型", "OpenAI 发布 GPT-5.2 模型");
        CanonicalSignature second = signature("2", "OpenAI 发布 GPT-5.2 模型", "OpenAI 发布 GPT-5.2 模型");
        CanonicalSignature roundup = signature("3", "【日报】OpenAI 发布 GPT-5.2 与 Anthropic 发布 Claude 4",
                "【日报】AI 资讯汇总");
        GroupingPolicy.ConflictGuardedUnionFind unionFind = new GroupingPolicy.ConflictGuardedUnionFind();
        unionFind.add(1, first);
        unionFind.add(2, second);
        unionFind.add(3, roundup);
        Assert.assertTrue(unionFind.union(1, 2));
        Assert.assertEquals(unionFind.find(1), unionFind.find(2));
        Assert.assertFalse(unionFind.union(1, 3));
        Assert.assertNotEquals(unionFind.find(1), unionFind.find(3));
    }

    @Test
    public void grayFourWayVerdictsUseModeSpecificConfidence() {
        Assert.assertTrue(GroupingPolicy.acceptGray(
                GrayDecision.of(GrayVerdict.SAME_OCCURRENCE, 0.78, "SAME_OCCURRENCE"), GrayMode.FACT));
        Assert.assertFalse(GroupingPolicy.acceptGray(
                GrayDecision.of(GrayVerdict.SAME_OCCURRENCE, 0.77, "SAME_OCCURRENCE"), GrayMode.FACT));
        Assert.assertTrue(GroupingPolicy.acceptGray(
                GrayDecision.of(GrayVerdict.SAME_STORY, 0.82, "SAME_STORY"), GrayMode.FACT));
        Assert.assertFalse(GroupingPolicy.acceptGray(
                GrayDecision.of(GrayVerdict.SAME_STORY, 0.81, "SAME_STORY"), GrayMode.FACT));
        Assert.assertFalse(GroupingPolicy.acceptGray(
                GrayDecision.of(GrayVerdict.UNRELATED, 1.0, "UNRELATED"), GrayMode.FACT));
        Assert.assertFalse(GroupingPolicy.acceptGray(
                GrayDecision.of(GrayVerdict.ROUNDUP, 1.0, "ROUNDUP"), GrayMode.STORY));
    }

    @Test
    public void factWindowsUse72HoursForAutoAnd96HoursForGray() {
        CanonicalSignature query = signature("q", "OpenAI 发布 GPT-5.2 模型", "OpenAI 发布 GPT-5.2 模型");
        Int8Vector vector = vec(1f, 0f, 0f);
        CanonicalSignature at80h = signatureAt("f80", "OpenAI 发布 GPT-5.2 模型", "OpenAI 发布 GPT-5.2 模型",
                DAY.minus(Duration.ofHours(80)));
        GroupingPolicy.FactAttachPlan gray = GroupingPolicy.evaluateFactAttach(
                query, vector, List.of(fact(1L, 10L, at80h, vector)));
        Assert.assertEquals(FactAttachKind.GRAY_FACT, gray.kind());
        Assert.assertTrue(gray.grayCandidates().stream().anyMatch(c -> c.factId() == 1L));

        CanonicalSignature at100h = signatureAt("f100", "OpenAI 发布 GPT-5.2 模型", "OpenAI 发布 GPT-5.2 模型",
                DAY.minus(Duration.ofHours(100)));
        GroupingPolicy.FactAttachPlan stale = GroupingPolicy.evaluateFactAttach(
                query, vector, List.of(fact(2L, 11L, at100h, vector)));
        Assert.assertEquals(FactAttachKind.NO_FACT_MATCH, stale.kind());
    }

    @Test
    public void withoutVectorsSparseSimilarityRoutesToGrayInsteadOfDropping() {
        CanonicalSignature query = signature("q", "OpenAI 发布 GPT-5.2 模型", "OpenAI 发布 GPT-5.2 模型");
        Int8Vector vector = vec(1f, 0f, 0f);
        IndexedFact candidate = fact(1L, 10L, query, vector);
        GroupingPolicy.FactAttachPlan plan = GroupingPolicy.evaluateFactAttach(query, null, List.of(candidate));
        Assert.assertEquals(FactAttachKind.GRAY_FACT, plan.kind());
        Assert.assertFalse(plan.grayCandidates().isEmpty());
        Assert.assertEquals(0d, plan.grayCandidates().get(0).cos(), 0.0001d);
        Assert.assertTrue(plan.grayCandidates().get(0).sim() >= 0.30d);
    }

    @Test
    public void multiSignatureCompleteLinkBlocksFactWithConflictingRepresentative() {
        CanonicalSignature query = signature("q", "OpenAI 发布 GPT-5.2 模型", "OpenAI 发布 GPT-5.2 模型");
        Int8Vector vector = vec(1f, 0f, 0f);
        CanonicalSignature roundup = signature("r", "【日报】OpenAI 发布 GPT-5.2 与 Anthropic 发布 Claude 4",
                "【日报】AI 资讯汇总");
        IndexedFact fact = IndexedFact.builder()
                .factId(1L)
                .storyId(10L)
                .factTitle(query.getTitleBoth())
                .signature(query)
                .repSigs(List.of(query, roundup))
                .centroid(vector)
                .repVecs(List.of(vector))
                .minMs(DAY.toEpochMilli())
                .maxMs(DAY.toEpochMilli())
                .sourceCount(1)
                .build();
        Assert.assertFalse(GroupingPolicy.completeLinkFactCompatible(query, fact).ok());
        GroupingPolicy.FactAttachPlan plan = GroupingPolicy.evaluateFactAttach(query, vector, List.of(fact));
        Assert.assertEquals(FactAttachKind.NO_FACT_MATCH, plan.kind());
    }

    @Test
    public void autoMergeKeepsOnlyMutuallyCompatibleTargets() {
        CanonicalSignature query = signature("q", "OpenAI 发布 GPT-5.2 模型", "OpenAI 发布 GPT-5.2 模型");
        Int8Vector vector = vec(1f, 0f, 0f);
        CanonicalSignature roundup = signature("r", "【日报】OpenAI 发布 GPT-5.2 与 Anthropic 发布 Claude 4",
                "【日报】AI 资讯汇总");
        IndexedFact blocked = IndexedFact.builder()
                .factId(3L)
                .storyId(12L)
                .factTitle(query.getTitleBoth())
                .signature(query)
                .repSigs(List.of(query, roundup))
                .centroid(vector)
                .repVecs(List.of(vector))
                .minMs(DAY.toEpochMilli())
                .maxMs(DAY.toEpochMilli())
                .sourceCount(1)
                .build();
        GroupingPolicy.FactAttachPlan plan = GroupingPolicy.evaluateFactAttach(query, vector,
                List.of(fact(1L, 10L, query, vector), fact(2L, 11L, query, vector), blocked));
        Assert.assertEquals(FactAttachKind.AUTO_MERGE, plan.kind());
        Assert.assertEquals(List.of(1L, 2L), plan.mergeFactIds());
        Assert.assertTrue(plan.grayCandidates().isEmpty());
    }

    @Test
    public void signalAttachWithoutVectorGoesToGrayZone() {
        CanonicalSignature query = signature("q", "OpenAI 发布 GPT-5.2 模型", "OpenAI 发布 GPT-5.2 模型");
        Int8Vector vector = vec(1f, 0f, 0f);
        GroupingPolicy.StoryCandidate core = story(10L, 1L, query, vector, false);
        GroupingPolicy.SignalAttachPlan plan = GroupingPolicy.evaluateSignalAttach(query, null, List.of(core));
        Assert.assertEquals(GroupingPolicy.SignalAttachKind.GRAY_SIGNAL, plan.kind());
        Assert.assertFalse(plan.topCandidates().isEmpty());
    }

    @Test
    public void signalAutoAttachRequiresMargin() {
        CanonicalSignature query = signature("q", "OpenAI 发布 GPT-5.2 模型", "OpenAI 发布 GPT-5.2 模型");
        Int8Vector queryVec = vec(1f, 0f, 0f);
        GroupingPolicy.StoryCandidate only = story(10L, 1L, query, queryVec, false);
        GroupingPolicy.SignalAttachPlan auto = GroupingPolicy.evaluateSignalAttach(query, queryVec, List.of(only));
        Assert.assertEquals(GroupingPolicy.SignalAttachKind.AUTO_ATTACH, auto.kind());
        Assert.assertEquals(Long.valueOf(10L), Long.valueOf(auto.target().storyId()));

        GroupingPolicy.StoryCandidate close = story(11L, 2L, query, vec(0.96f, 0.28f, 0f), false);
        GroupingPolicy.SignalAttachPlan ambiguous = GroupingPolicy.evaluateSignalAttach(
                query, queryVec, List.of(only, close));
        Assert.assertEquals(GroupingPolicy.SignalAttachKind.GRAY_SIGNAL, ambiguous.kind());
    }

    @Test
    public void manualStandaloneAndManualMembershipOverrideAutoGrouping() {
        HotspotEventRepository events = Mockito.mock(HotspotEventRepository.class);
        HotspotContentRepository content = Mockito.mock(HotspotContentRepository.class);
        HotspotPublicationRepository publications = Mockito.mock(HotspotPublicationRepository.class);
        HotspotGroupingService service = new HotspotGroupingService(events, content, publications,
                Mockito.mock(HotspotEditorialIndexPort.class), Mockito.mock(HotspotModelPort.class),
                Mockito.mock(HotspotEmbeddingPort.class), HotspotIndustryPack.builder().build(),
                Mockito.mock(HotspotSelectionValueService.class),
                Mockito.mock(HotspotPublicationService.class));
        Article article = Article.builder()
                .id("a1")
                .sourceId("s1")
                .revision(1)
                .build();
        Source source = Source.builder()
                .id("s1")
                .participationMode(ParticipationMode.EDITORIAL)
                .build();
        Mockito.when(content.findArticleById("a1")).thenReturn(Optional.of(article));
        Mockito.when(publications.findSource("s1")).thenReturn(Optional.of(source));

        Mockito.when(events.findGroupingOverride("a1")).thenReturn(Optional.of(
                new GroupingOverrideRecord("a1", "standalone", "manual", "editor", DAY)));
        HotspotGroupingService.ProcessResult standalone = service.process("a1");
        Assert.assertEquals("standalone", standalone.verdict());
        Assert.assertNull(standalone.factId());
        Mockito.verify(events).deleteAutomaticMembership("a1");
        Mockito.verify(events).updatePublicationGrouping("a1", null, null);

        Mockito.clearInvocations(events);
        Mockito.when(events.findGroupingOverride("a1")).thenReturn(Optional.empty());
        Mockito.when(events.findManualMembership("a1")).thenReturn(Optional.of(
                new FactArticleRecord(5L, "a1", "primary", null, true, DAY)));
        Mockito.when(events.findFact(5L)).thenReturn(Optional.of(
                new FactRecord(5L, "fact-public", 9L, "title", "subject", "action", "object",
                        null, DAY, true, DAY, DAY)));
        HotspotGroupingService.ProcessResult manual = service.process("a1");
        Assert.assertEquals("manual", manual.verdict());
        Assert.assertEquals(Long.valueOf(5L), manual.factId());
        Assert.assertEquals(Long.valueOf(9L), manual.storyId());
        Mockito.verify(events).updatePublicationGrouping("a1", 5L, 9L);
        Mockito.verify(events, Mockito.never()).insertFactArticle(Mockito.any());
    }

    private static CanonicalSignature signature(String id, String title, String titleZh) {
        return signatureAt(id, title, titleZh, DAY);
    }

    private static CanonicalSignature signatureAt(String id, String title, String titleZh, Instant at) {
        return TextSignature.extract(SignatureInput.builder()
                .id(id)
                .title(title)
                .titleZh(titleZh)
                .summaryZh(titleZh)
                .publishedAt(at)
                .sourceId("s1")
                .build());
    }

    private static Int8Vector vec(float x, float y, float z) {
        return Int8VectorCodec.decode(Int8VectorCodec.encode(new float[]{x, y, z}));
    }

    private static GroupingPolicy.StoryCandidate story(long storyId, long factId, CanonicalSignature signature,
                                                       Int8Vector vector, boolean launch) {
        return GroupingPolicy.StoryCandidate.builder()
                .storyId(storyId)
                .coreFactId(factId)
                .coreSignature(signature)
                .centroid(vector)
                .repVecs(List.of(vector))
                .minMs(DAY.toEpochMilli())
                .maxMs(DAY.toEpochMilli())
                .sourceCount(1)
                .launch(launch)
                .build();
    }

    private static IndexedFact fact(long factId, long storyId, CanonicalSignature signature,
                                    Int8Vector vector) {
        return IndexedFact.builder()
                .factId(factId)
                .storyId(storyId)
                .factTitle(signature.getTitleBoth())
                .signature(signature)
                .centroid(vector)
                .repVecs(List.of(vector))
                .minMs(DAY.toEpochMilli())
                .maxMs(DAY.toEpochMilli())
                .sourceCount(1)
                .build();
    }
}
