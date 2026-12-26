package org.wwz.ai.hotspot;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.application.hotspot.content.HotspotTranslationService;
import org.wwz.ai.application.hotspot.editorial.HotspotScoringService;
import org.wwz.ai.application.hotspot.editorial.HotspotWritingService;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.content.ArticleIdentity;
import org.wwz.ai.domain.hotspot.content.ExtractedContent;
import org.wwz.ai.domain.hotspot.content.HotspotTranslationRepository;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.industry.TaxonomyEntity;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.provider.HotspotModelPort;
import org.wwz.ai.domain.hotspot.selection.PrefilterPolicy;
import org.wwz.ai.domain.hotspot.selection.ScoringPolicy;
import org.wwz.ai.domain.hotspot.selection.SelectionConfig;
import org.wwz.ai.domain.hotspot.selection.WordingGuard;
import org.wwz.ai.domain.hotspot.selection.WordingRule;
import org.wwz.ai.infrastructure.hotspot.content.BodyExtractor;
import org.wwz.ai.infrastructure.hotspot.source.HotspotHttpClient;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.enums.Relevance;
import org.wwz.ai.types.hotspot.enums.SourceKind;
import org.wwz.ai.types.hotspot.enums.Tier;
import org.wwz.ai.types.hotspot.enums.TranslationOutcome;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

public class ContentPipelineTest {

    private HttpServer server;
    private int port;

    @Before
    public void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        port = server.getAddress().getPort();
        server.createContext("/article", exchange -> {
            String html = """
                    <html><head><title>原始标题</title></head><body>
                    <article>
                      <h1>OpenAI releases GPT-5.2</h1>
                      <p>OpenAI 发布了新的 GPT-5.2 模型，面向开发者和企业用户，支持更长的上下文和更稳定的工具调用能力。</p>
                      <p>官方表示该模型已经在 API 中开放，价格保持不变，并提供了新的推理参数与更完整的安全说明。</p>
                      <script>alert('xss')</script>
                    </article>
                    </body></html>
                    """;
            byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }

    @After
    public void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    public void identityNormalizesTrackingParamsAndDetectsRevisions() {
        String normalized = ArticleIdentity.normalizeUrl(
                "https://Example.com/news/?utm_source=x&b=2&a=1#section", false);
        Assert.assertEquals("https://example.com/news?a=1&b=2", normalized);
        Assert.assertEquals("https://example.com/news#section",
                ArticleIdentity.normalizeUrl("https://example.com/news#section", true));
        Assert.assertNull(ArticleIdentity.normalizeUrl("javascript:alert(1)", false));

        String left = ArticleIdentity.identityKey("https://example.com/news?a=1&utm_medium=mail",
                null, null, "s1", "title");
        String right = ArticleIdentity.identityKey("https://example.com/news/?a=1", null, null, "s2", "other");
        Assert.assertEquals(left, right);
        String longUrl = "https://example.com/news/" + "a".repeat(300);
        String longKey = ArticleIdentity.identityKey(longUrl, null, null, "s1", "title");
        Assert.assertTrue(longKey.length() <= 255);
        Assert.assertEquals(longKey, ArticleIdentity.identityKey(longUrl, null, null, "s2", "other"));
        Assert.assertTrue(longKey.startsWith("urlh:"));
        Assert.assertEquals("x:12345", ArticleIdentity.identityKey(null, null, "12345", "s1", "t"));
        Assert.assertEquals("wechat:MzA1:sn123",
                ArticleIdentity.identityKey("https://mp.weixin.qq.com/s?__biz=MzA1&sn=sn123&utm_source=x",
                        null, null, "s1", "t"));

        String hashA = ArticleIdentity.contentHash("title", "body one", "excerpt");
        String hashB = ArticleIdentity.contentHash("title", "body two", "excerpt");
        Assert.assertEquals(2, ArticleIdentity.nextRevision(1, hashA, hashB));
        Assert.assertEquals(1, ArticleIdentity.nextRevision(1, hashA, hashA));
    }

    @Test
    public void bodyExtractorSanitizesHtmlAndExtractsText() {
        HotspotProperties properties = new HotspotProperties();
        properties.getFetch().setPrivateHosts(new ArrayList<>(List.of("127.0.0.1")));
        BodyExtractor extractor = new BodyExtractor(new HotspotHttpClient(properties));
        ExtractedContent content = extractor.fetch(
                "http://127.0.0.1:" + port + "/article", null);
        Assert.assertTrue(content.isOk());
        Assert.assertEquals("OpenAI releases GPT-5.2", content.getTitle());
        Assert.assertTrue(content.getBodyText().contains("GPT-5.2"));
        Assert.assertFalse(content.getBodyHtml().contains("<script"));
        Assert.assertFalse(content.getBodyText().contains("alert"));
        Assert.assertNotNull(content.getExcerpt());
    }

    @Test
    public void translationHonorsRevisionAttemptsAndChinesePassThrough() {
        HotspotTranslationRepository repository = Mockito.mock(HotspotTranslationRepository.class);
        HotspotModelPort model = Mockito.mock(HotspotModelPort.class);
        HotspotTranslationService service = new HotspotTranslationService(repository, model, pack());
        Article english = article("a1", "OpenAI releases GPT-5.2",
                "OpenAI released GPT-5.2 with longer context.");
        Mockito.when(model.complete(Mockito.any())).thenReturn(completion(
                "{\"t\":[\"OpenAI 发布 GPT-5.2\",\"OpenAI 发布 GPT-5.2，支持更长上下文。\"]}"));
        HotspotTranslationService.Result translated = service.translate(english);
        Assert.assertEquals(TranslationOutcome.TRANSLATED, translated.outcome());
        Assert.assertEquals("OpenAI 发布 GPT-5.2", translated.titleZh());
        Mockito.verify(repository).save(Mockito.any());
        Mockito.verify(repository).saveAttempt(Mockito.any());

        Article exhausted = article("a2", "OpenAI releases GPT-5.2", "English body");
        Mockito.when(repository.find("a2", "zh", 1)).thenReturn(Optional.empty());
        Mockito.when(repository.findAttempt("a2")).thenReturn(Optional.of(
                new HotspotTranslationRepository.AttemptRecord("a2", 1, 3, "FAILED", "err", null)));
        HotspotTranslationService.Result failed = service.translate(exhausted);
        Assert.assertEquals(TranslationOutcome.FAILED, failed.outcome());

        Article chinese = article("a3", "OpenAI 发布 GPT-5.2", "OpenAI 发布 GPT-5.2 模型。");
        HotspotTranslationService.Result skipped = service.translate(chinese);
        Assert.assertEquals(TranslationOutcome.SKIPPED, skipped.outcome());
        Assert.assertEquals("OpenAI 发布 GPT-5.2", skipped.titleZh());
    }

    @Test
    public void prefilterOnlyBlocksDefiniteNonIndustryMaterial() {
        PrefilterPolicy.Decision original = PrefilterPolicy.interpret(Relevance.BLOCK, true, false);
        Assert.assertEquals(Relevance.UNKNOWN, original.relevance());
        Assert.assertEquals("original_post_without_body", original.reason());
        Assert.assertFalse(PrefilterPolicy.blocks(original));

        PrefilterPolicy.Decision blocked = PrefilterPolicy.interpret(Relevance.BLOCK, false, true);
        Assert.assertEquals(Relevance.BLOCK, blocked.relevance());
        Assert.assertTrue(PrefilterPolicy.blocks(blocked));
        Assert.assertEquals(Relevance.PASS, PrefilterPolicy.interpret(Relevance.PASS, true, false).relevance());
        Assert.assertEquals(Relevance.UNKNOWN, PrefilterPolicy.interpret(null, false, true).relevance());
        Assert.assertTrue(PrefilterPolicy.hasMaterial(article("a4", "t", "body")));
    }

    @Test
    public void doubleScoringVotesOnlyNearThresholdAndUsesFlooredAverage() {
        HotspotModelPort model = Mockito.mock(HotspotModelPort.class);
        AtomicInteger votes = new AtomicInteger();
        Mockito.when(model.complete(Mockito.any())).thenAnswer(invocation -> {
            int vote = votes.incrementAndGet();
            return completion("{\"attentionScore\":" + (vote == 1 ? 70 : 74) + "}");
        });
        HotspotScoringService service = new HotspotScoringService(model, pack());
        Source source = Source.builder().id("s1").tier(Tier.T1).build();
        Article article = article("a5", "OpenAI releases GPT-5.2", "OpenAI released GPT-5.2.");
        HotspotScoringService.ScoreResult result = service.score(article, source, Relevance.PASS);
        Assert.assertEquals(60, result.getThreshold().intValue());
        Assert.assertEquals(2, votes.get());
        Assert.assertEquals(Integer.valueOf(70), Integer.valueOf(result.getFirstScore()));
        Assert.assertEquals(Integer.valueOf(74), result.getSecondScore());
        Assert.assertEquals(72, result.getDisplayScore());
        Assert.assertTrue(result.isSelected());

        votes.set(0);
        HotspotModelPort decisiveModel = Mockito.mock(HotspotModelPort.class);
        Mockito.when(decisiveModel.complete(Mockito.any()))
                .thenReturn(completion("{\"attentionScore\":90}"));
        HotspotScoringService decisiveService = new HotspotScoringService(decisiveModel, pack());
        HotspotScoringService.ScoreResult decisive = decisiveService.score(article, source, Relevance.PASS);
        Assert.assertNull(decisive.getSecondScore());
        Assert.assertTrue(decisive.isSelected());
        Mockito.verify(decisiveModel, Mockito.times(1)).complete(Mockito.any());
    }

    @Test
    public void writingProducesStructuredCopyAndGuardsHallucinatedEntities() {
        HotspotModelPort model = Mockito.mock(HotspotModelPort.class);
        Mockito.when(model.complete(Mockito.any())).thenAnswer(invocation -> {
            HotspotModelPort.ModelRequest request = invocation.getArgument(0);
            return switch (request.getPurpose()) {
                case "structure_article" -> completion("""
                        {"category":"ai-models","tags":["模型发布"],"subjects":["OpenAI"],
                         "fact":{"subject":"OpenAI","action":"LAUNCH","object":"GPT-5.2","evidence":"官方博客"}}
                        """);
                case "understand_article" -> completion("""
                        {"titleZh":"OpenAI 发布 GPT-5.2","summaryZh":"OpenAI 发布 GPT-5.2，支持更长上下文。",
                         "editorialJudgment":"值得关注"}
                        """);
                default -> completion("{}");
            };
        });
        HotspotWritingService service = new HotspotWritingService(model, pack());
        Source source = Source.builder().id("s1").name("OpenAI News").kind(SourceKind.RSS)
                .tier(Tier.T1).ownerEntityId("openai").build();
        Article article = article("a6", "OpenAI releases GPT-5.2",
                "OpenAI released GPT-5.2 with longer context.");
        HotspotWritingService.WritingResult result = service.write(article, source, true, 80);
        Assert.assertEquals("ai-models", result.getCategory());
        Assert.assertTrue(result.getTags().contains("模型发布"));
        Assert.assertEquals("OpenAI 发布 GPT-5.2", result.getTitleZh());
        Assert.assertNotNull(result.getFact());

        HotspotModelPort hallucinating = Mockito.mock(HotspotModelPort.class);
        Mockito.when(hallucinating.complete(Mockito.any())).thenAnswer(invocation -> {
            HotspotModelPort.ModelRequest request = invocation.getArgument(0);
            return switch (request.getPurpose()) {
                case "structure_article" -> completion("{\"category\":\"ai-models\",\"tags\":[],\"facts\":[]}");
                case "understand_article" -> completion("""
                        {"titleZh":"Anthropic 发布 Claude 5","summaryZh":"Anthropic 发布 Claude 5，性能大幅提升。",
                         "editorialJudgment":"值得关注"}
                        """);
                default -> completion("{}");
            };
        });
        HotspotWritingService.WritingResult guarded = new HotspotWritingService(hallucinating, pack())
                .write(article, source, true, 80);
        Assert.assertEquals("OpenAI releases GPT-5.2", guarded.getTitleZh());
        Assert.assertTrue(guarded.getSummaryZh().contains("OpenAI"));
        Assert.assertFalse(guarded.getSummaryZh().contains("Anthropic"));
    }

    @Test
    public void wordingGuardChecksRulesNumbersAndUnsupportedEntities() {
        List<WordingRule> rules = List.of(WordingRule.builder()
                .pattern(Pattern.compile("炸裂"))
                .replacement("改为具体事实")
                .build());
        List<String> problems = WordingGuard.problems("标题炸裂", "摘要没变", null, rules);
        Assert.assertEquals(1, problems.size());
        Assert.assertTrue(problems.get(0).contains("炸裂"));
        Assert.assertTrue(WordingGuard.numbersPreserved("增长 12%", "增长 12%"));
        Assert.assertFalse(WordingGuard.numbersPreserved("增长 12%", "增长 20%"));
        Assert.assertTrue(WordingGuard.rewriteAccepted("a", "b 12%", "c", "d 12%", 2, 1));
        Assert.assertFalse(WordingGuard.rewriteAccepted("a", "b 12%", "c", "d 20%", 2, 1));

        List<TaxonomyEntity> entities = List.of(TaxonomyEntity.builder()
                .id("openai")
                .name("OpenAI")
                .patterns(List.of(Pattern.compile("(?i)openai")))
                .build());
        Assert.assertTrue(WordingGuard.unsupportedEntities("Anthropic 发布", "OpenAI 发布", entities).isEmpty());
        Assert.assertEquals("OpenAI 发布", WordingGuard.guardTitle("OpenAI 发布", "fallback",
                "OpenAI 发布", entities));
        List<TaxonomyEntity> entitiesWithAnthropic = List.of(
                entities.get(0),
                TaxonomyEntity.builder()
                        .id("anthropic")
                        .name("Anthropic")
                        .patterns(List.of(Pattern.compile("(?i)anthropic|\\bclaude\\b")))
                        .build());
        Assert.assertEquals(List.of("Anthropic"), WordingGuard.unsupportedEntities(
                "Anthropic 发布", "OpenAI 发布", entitiesWithAnthropic));
        Assert.assertEquals("fallback", WordingGuard.guardTitle("Anthropic 发布", "fallback",
                "OpenAI 发布", entitiesWithAnthropic));
        Assert.assertNull(WordingGuard.guardSummary("Anthropic 发布", "OpenAI 发布",
                entitiesWithAnthropic));
    }

    @Test
    public void scoringPolicyThresholdsAreTierAndClassSpecific() {
        Source t1 = Source.builder().tier(Tier.T1).build();
        Source excluded = Source.builder().tier(Tier.EXCLUDE_MP).build();
        SelectionConfig config = SelectionConfig.builder().build();
        Assert.assertEquals(Integer.valueOf(60), ScoringPolicy.threshold(t1, config));
        Assert.assertNull(ScoringPolicy.threshold(excluded, config));
        Assert.assertTrue(ScoringPolicy.needsSecondVote(70, 60));
        Assert.assertFalse(ScoringPolicy.needsSecondVote(90, 60));
        Assert.assertTrue(ScoringPolicy.selected(70, 74, 60, Relevance.PASS));
        Assert.assertTrue(ScoringPolicy.selected(70, 74, 60, Relevance.UNKNOWN));
        Assert.assertFalse(ScoringPolicy.selected(70, 74, 60, Relevance.BLOCK));
        Assert.assertEquals(72, ScoringPolicy.displayScore(70, 74));
    }

    private static HotspotIndustryPack pack() {
        Map<String, String> prompts = new java.util.LinkedHashMap<>();
        for (String name : List.of("translate-body", "translate-body-retry", "prefilter",
                "selection-score", "structure", "understand", "structure-summarize",
                "mend-wording", "identity-context")) {
            prompts.put(name, name);
        }
        return HotspotIndustryPack.builder()
                .prompts(Map.copyOf(prompts))
                .selection(SelectionConfig.builder().build())
                .entities(List.of(TaxonomyEntity.builder()
                        .id("openai")
                        .name("OpenAI")
                        .patterns(List.of(Pattern.compile("(?i)openai")))
                        .build(), TaxonomyEntity.builder()
                        .id("anthropic")
                        .name("Anthropic")
                        .patterns(List.of(Pattern.compile("(?i)anthropic|\\bclaude\\b")))
                        .build()))
                .build();
    }

    private static HotspotModelPort.ModelCompletion completion(String content) {
        return HotspotModelPort.ModelCompletion.builder()
                .receiptId(1L)
                .model("test-model")
                .content(content)
                .build();
    }

    private static Article article(String id, String title, String body) {
        return Article.builder()
                .id(id)
                .sourceId("s1")
                .title(title)
                .bodyText(body)
                .excerpt(body)
                .revision(1)
                .build();
    }
}
