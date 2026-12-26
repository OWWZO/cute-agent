package org.wwz.ai.hotspot;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.wwz.ai.application.hotspot.events.HotspotGroupingService;
import org.wwz.ai.application.hotspot.events.HotspotSelectionValueService;
import org.wwz.ai.application.hotspot.publication.HotspotPublicationService;
import org.wwz.ai.domain.hotspot.content.HotspotContentRepository;
import org.wwz.ai.domain.hotspot.events.CanonicalSignature;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.IndexedFact;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.PreFilterSets;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.StoryCandidate;
import org.wwz.ai.domain.hotspot.events.HotspotEditorialIndexPort;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.GroupingDecisionRecord;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.RelatedFact;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.StorySignalRecord;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public class HotspotSignalGroupingTest {

    private static final Instant DAY = Instant.parse("2026-12-20T08:00:00Z");

    @Test
    public void graySignalCallsModelAndAttachesStoryOnConfidentVerdict() {
        Fixture fixture = fixture("");
        fixture.modelContent = "{\"items\":[{\"post\":\"P1\",\"target\":\"C1\","
                + "\"relation\":\"SAME_STORY\",\"confidence\":0.9}]}";

        HotspotGroupingService.ProcessResult result = fixture.service.process("sig-1");

        Assert.assertEquals("signal", result.verdict());
        Assert.assertEquals(Long.valueOf(9L), result.storyId());
        ArgumentCaptor<StorySignalRecord> signal = ArgumentCaptor.forClass(StorySignalRecord.class);
        Mockito.verify(fixture.events).saveStorySignal(signal.capture());
        Assert.assertEquals(9L, signal.getValue().storyId());
        Assert.assertEquals("source:signal-src", signal.getValue().participantKey());
        Mockito.verify(fixture.modelPort).complete(Mockito.argThat(request ->
                "signal_gray".equals(request.getPurpose())
                        && "signal prompt".equals(request.getSystemPrompt())));
        ArgumentCaptor<GroupingDecisionRecord> decision = ArgumentCaptor.forClass(GroupingDecisionRecord.class);
        Mockito.verify(fixture.events).saveGroupingDecision(decision.capture());
        Assert.assertEquals("signal", decision.getValue().verdict());
        Mockito.verify(fixture.events, Mockito.never()).saveEmbedding(
                Mockito.anyString(), Mockito.anyString(), Mockito.anyString(),
                Mockito.anyString(), Mockito.any(), Mockito.any());
    }

    @Test
    public void graySignalStaysUnmatchedWhenModelRejectsCandidate() {
        Fixture fixture = fixture("");
        fixture.modelContent = "{\"items\":[{\"post\":\"P1\",\"target\":null,"
                + "\"relation\":\"UNRELATED\",\"confidence\":0.95}]}";

        HotspotGroupingService.ProcessResult result = fixture.service.process("sig-1");

        Assert.assertEquals("signal-unmatched", result.verdict());
        Mockito.verify(fixture.events, Mockito.never()).saveStorySignal(Mockito.any());
        ArgumentCaptor<GroupingDecisionRecord> decision = ArgumentCaptor.forClass(GroupingDecisionRecord.class);
        Mockito.verify(fixture.events).saveGroupingDecision(decision.capture());
        Assert.assertEquals("signal-unmatched", decision.getValue().verdict());
    }

    @Test
    public void highConfidenceSignalAutoAttachesWithoutModelCall() {
        Fixture fixture = fixture("auto");

        HotspotGroupingService.ProcessResult result = fixture.service.process("sig-1");

        Assert.assertEquals("signal", result.verdict());
        Assert.assertEquals(Long.valueOf(9L), result.storyId());
        Mockito.verify(fixture.modelPort, Mockito.never()).complete(Mockito.any());
        Mockito.verify(fixture.events).saveStorySignal(Mockito.any());
    }

    @Test
    public void noVectorSignalAlwaysGoesToGrayModelArbitration() {
        Fixture fixture = fixture("no-vector");
        fixture.modelContent = "{\"items\":[{\"post\":\"P1\",\"target\":\"C1\","
                + "\"relation\":\"SAME_OCCURRENCE\",\"confidence\":0.85}]}";

        HotspotGroupingService.ProcessResult result = fixture.service.process("sig-1");

        Assert.assertEquals("signal", result.verdict());
        Mockito.verify(fixture.modelPort).complete(Mockito.any());
    }

    @Test
    public void tier0XReplyAttachesWithoutEmbeddingOrModelCall() {
        Fixture fixture = fixture("", Map.of("tweetId", "sig-1", "replyTo", "parent-1"));
        Mockito.when(fixture.events.findRelatedByIdentityKeys(List.of("x:parent-1"), "sig-1"))
                .thenReturn(List.of(new RelatedFact(3L, 9L, "parent-article", "父帖")));

        HotspotGroupingService.ProcessResult result = fixture.service.process("sig-1");

        Assert.assertEquals("signal-native", result.verdict());
        Assert.assertEquals(Long.valueOf(9L), result.storyId());
        Mockito.verify(fixture.modelPort, Mockito.never()).complete(Mockito.any());
        Mockito.verify(fixture.embeddingPort, Mockito.never()).embed(Mockito.anyString(), Mockito.anyList());
        ArgumentCaptor<GroupingDecisionRecord> decision = ArgumentCaptor.forClass(GroupingDecisionRecord.class);
        Mockito.verify(fixture.events).saveGroupingDecision(decision.capture());
        Assert.assertEquals("signal-native", decision.getValue().verdict());
    }

    @Test
    public void preFilterRejectSkipsEmbeddingAndStaysWaiting() {
        Fixture fixture = fixture("");
        Mockito.when(fixture.index.preFilterSets(Mockito.any())).thenReturn(new PreFilterSets(
                Set.of(), Set.of(), Set.of(), Set.of()));

        HotspotGroupingService.ProcessResult result = fixture.service.process("sig-1");

        Assert.assertEquals("signal-unmatched", result.verdict());
        Mockito.verify(fixture.embeddingPort, Mockito.never()).embed(Mockito.anyString(), Mockito.anyList());
        Mockito.verify(fixture.modelPort, Mockito.never()).complete(Mockito.any());
    }

    @Test
    public void tenGraySignalsShareOneBatchModelCall() throws Exception {
        HotspotEventRepository events = Mockito.mock(HotspotEventRepository.class);
        HotspotContentRepository content = Mockito.mock(HotspotContentRepository.class);
        HotspotPublicationRepository publications = Mockito.mock(HotspotPublicationRepository.class);
        HotspotEditorialIndexPort index = Mockito.mock(HotspotEditorialIndexPort.class);
        HotspotModelPort modelPort = Mockito.mock(HotspotModelPort.class);
        HotspotEmbeddingPort embeddingPort = Mockito.mock(HotspotEmbeddingPort.class);
        Source source = Source.builder().id("signal-src").name("讨论源")
                .participationMode(ParticipationMode.HOT_SIGNAL).build();
        Int8Vector queryVector = vector(0.80f, 0.60f);
        Int8Vector coreVector = vector(1f, 0f);
        List<Article> articles = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            String id = "sig-" + i;
            Article article = Article.builder()
                    .id(id).sourceId("signal-src").revision(1)
                    .title("OpenAI 发布 GPT-5.2 模型 " + i)
                    .bodyText("OpenAI 发布 GPT-5.2 模型，讨论 " + i)
                    .publishedAt(DAY).timelineAt(DAY).build();
            articles.add(article);
            Mockito.when(content.findArticleById(id)).thenReturn(Optional.of(article));
        }
        CanonicalSignature signature = TextSignature.extract(SignatureInput.builder()
                .id("sig-1").title(articles.get(0).getTitle())
                .bodyHead(articles.get(0).getBodyText())
                .publishedAt(DAY).sourceId("signal-src").build());
        StoryCandidate core = StoryCandidate.builder()
                .storyId(9L).coreFactId(3L).evidenceVersion(1)
                .coreSignature(signature).centroid(coreVector)
                .repVecs(List.of(coreVector)).minMs(DAY.toEpochMilli())
                .maxMs(DAY.toEpochMilli()).sourceCount(1).launch(true).build();
        Mockito.when(publications.findSource("signal-src")).thenReturn(Optional.of(source));
        Mockito.when(index.activeStories(Mockito.any())).thenReturn(List.of(core));
        Mockito.when(index.activeFacts(Mockito.any())).thenReturn(List.of(IndexedFact.builder()
                .factId(3L).storyId(9L).evidenceVersion(1).signature(signature).build()));
        Mockito.when(index.preFilterSets(Mockito.any())).thenReturn(new PreFilterSets(
                Set.of(), Set.of("openai"), Set.of(), Set.of()));
        Mockito.when(embeddingPort.embed(Mockito.anyString(), Mockito.anyList()))
                .thenReturn(HotspotEmbeddingPort.EmbeddingBatch.builder()
                        .model("text-embedding-v4").available(true)
                        .vectors(List.of(toList(queryVector))).build());
        StringBuilder items = new StringBuilder();
        for (int i = 1; i <= 10; i++) {
            if (i > 1) {
                items.append(',');
            }
            items.append("{\"post\":\"P").append(i)
                    .append("\",\"target\":\"C1\",\"relation\":\"SAME_STORY\",\"confidence\":0.9}");
        }
        String contentJson = "{\"items\":[" + items + "]}";
        Mockito.when(modelPort.complete(Mockito.any())).thenReturn(
                HotspotModelPort.ModelCompletion.builder()
                        .receiptId(77L).model("test-model").content(contentJson).build());
        HotspotIndustryPack industry = HotspotIndustryPack.builder()
                .prompts(Map.of("group-signal", "signal prompt")).build();
        HotspotGroupingService service = new HotspotGroupingService(events, content,
                publications, index, modelPort, embeddingPort, industry,
                Mockito.mock(HotspotSelectionValueService.class),
                Mockito.mock(HotspotPublicationService.class));

        ExecutorService pool = Executors.newFixedThreadPool(10);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<HotspotGroupingService.ProcessResult>> futures = new ArrayList<>();
        for (Article article : articles) {
            futures.add(pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return service.process(article.getId());
            }));
        }
        start.countDown();
        for (Future<HotspotGroupingService.ProcessResult> future : futures) {
            HotspotGroupingService.ProcessResult result = future.get(15, TimeUnit.SECONDS);
            Assert.assertEquals("signal", result.verdict());
            Assert.assertEquals(Long.valueOf(9L), result.storyId());
        }
        pool.shutdownNow();
        Mockito.verify(modelPort, Mockito.times(1)).complete(Mockito.any());
    }

    private static Fixture fixture(String vectorMode) {
        return fixture(vectorMode, null);
    }

    private static Fixture fixture(String vectorMode, Map<String, Object> xPost) {
        HotspotEventRepository events = Mockito.mock(HotspotEventRepository.class);
        HotspotContentRepository content = Mockito.mock(HotspotContentRepository.class);
        HotspotPublicationRepository publications = Mockito.mock(HotspotPublicationRepository.class);
        HotspotEditorialIndexPort index = Mockito.mock(HotspotEditorialIndexPort.class);
        HotspotModelPort modelPort = Mockito.mock(HotspotModelPort.class);
        HotspotEmbeddingPort embeddingPort = Mockito.mock(HotspotEmbeddingPort.class);

        Article.ArticleBuilder articleBuilder = Article.builder()
                .id("sig-1")
                .sourceId("signal-src")
                .revision(1)
                .title("OpenAI 发布 GPT-5.2 模型")
                .bodyText("OpenAI 发布 GPT-5.2 模型，评论区讨论很热烈。")
                .publishedAt(DAY)
                .timelineAt(DAY);
        if (xPost != null) {
            articleBuilder.xPost(xPost);
        }
        Article article = articleBuilder.build();
        Source source = Source.builder()
                .id("signal-src")
                .name("讨论源")
                .participationMode(ParticipationMode.HOT_SIGNAL)
                .build();
        CanonicalSignature signature = TextSignature.extract(SignatureInput.builder()
                .id("sig-1")
                .title(article.getTitle())
                .bodyHead(article.getBodyText())
                .publishedAt(DAY)
                .sourceId("signal-src")
                .build());
        Int8Vector queryVector = switch (vectorMode) {
            case "auto" -> vector(1f, 0f);
            case "no-vector" -> null;
            default -> vector(0.80f, 0.60f);
        };
        Int8Vector coreVector = vector(1f, 0f);
        StoryCandidate core = StoryCandidate.builder()
                .storyId(9L)
                .coreFactId(3L)
                .evidenceVersion(1)
                .coreSignature(signature)
                .centroid(coreVector)
                .repVecs(List.of(coreVector))
                .minMs(DAY.toEpochMilli())
                .maxMs(DAY.toEpochMilli())
                .sourceCount(1)
                .launch(true)
                .build();

        Mockito.when(content.findArticleById("sig-1")).thenReturn(Optional.of(article));
        Mockito.when(publications.findSource("signal-src")).thenReturn(Optional.of(source));
        Mockito.when(index.activeStories(Mockito.any())).thenReturn(List.of(core));
        Mockito.when(index.activeFacts(Mockito.any())).thenReturn(List.of(IndexedFact.builder()
                .factId(3L)
                .storyId(9L)
                .evidenceVersion(1)
                .signature(signature)
                .build()));
        Mockito.when(index.preFilterSets(Mockito.any())).thenReturn(new PreFilterSets(
                Set.of(), Set.of("openai"), Set.of(), Set.of()));
        Mockito.when(embeddingPort.embed(Mockito.anyString(), Mockito.anyList()))
                .thenReturn(HotspotEmbeddingPort.EmbeddingBatch.builder()
                        .model("text-embedding-v4")
                        .available(queryVector != null)
                        .vectors(queryVector == null ? List.of() : List.of(toList(queryVector)))
                        .build());

        Fixture fixture = new Fixture(events, content, publications, index, modelPort, embeddingPort);
        Mockito.when(modelPort.complete(Mockito.any())).thenAnswer(invocation ->
                HotspotModelPort.ModelCompletion.builder()
                        .receiptId(42L)
                        .model("test-model")
                        .content(fixture.modelContent)
                        .build());

        HotspotIndustryPack industry = HotspotIndustryPack.builder()
                .prompts(Map.of("group-signal", "signal prompt"))
                .build();
        fixture.service = new HotspotGroupingService(events, content, publications, index, modelPort,
                embeddingPort, industry, Mockito.mock(HotspotSelectionValueService.class),
                Mockito.mock(HotspotPublicationService.class));
        return fixture;
    }

    private static Int8Vector vector(float first, float second) {
        float[] values = new float[256];
        values[0] = first;
        values[1] = second;
        return Int8VectorCodec.decode(Int8VectorCodec.encode(values));
    }

    private static List<Float> toList(Int8Vector vector) {
        List<Float> out = new ArrayList<>();
        for (float value : Int8VectorCodec.decodeToFloat(vector)) {
            out.add(value);
        }
        return out;
    }

    private static final class Fixture {
        private final HotspotEventRepository events;
        private final HotspotContentRepository content;
        private final HotspotPublicationRepository publications;
        private final HotspotEditorialIndexPort index;
        private final HotspotModelPort modelPort;
        private final HotspotEmbeddingPort embeddingPort;
        private HotspotGroupingService service;
        private String modelContent = "{}";

        private Fixture(HotspotEventRepository events, HotspotContentRepository content,
                        HotspotPublicationRepository publications, HotspotEditorialIndexPort index,
                        HotspotModelPort modelPort, HotspotEmbeddingPort embeddingPort) {
            this.events = events;
            this.content = content;
            this.publications = publications;
            this.index = index;
            this.modelPort = modelPort;
            this.embeddingPort = embeddingPort;
        }
    }
}
