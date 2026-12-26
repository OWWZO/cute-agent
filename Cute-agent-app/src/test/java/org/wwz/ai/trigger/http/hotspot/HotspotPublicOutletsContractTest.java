package org.wwz.ai.trigger.http.hotspot;

import com.alibaba.fastjson.JSONObject;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.wwz.ai.application.hotspot.agent.HotspotAgentAnswerService;
import org.wwz.ai.application.hotspot.feed.HotspotFeedService;
import org.wwz.ai.application.hotspot.publication.HotspotSearchService;
import org.wwz.ai.application.hotspot.publication.HotspotSelectedSyncService;
import org.wwz.ai.application.hotspot.publication.HotspotV1QueryService;
import org.wwz.ai.application.hotspot.site.HotspotDiscoveryService;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.HotRankingRecord;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;
import org.wwz.ai.trigger.http.hotspot.agent.HotspotAgentController;
import org.wwz.ai.trigger.http.hotspot.feed.HotspotFeedController;
import org.wwz.ai.trigger.http.hotspot.site.HotspotDiscoveryController;
import org.wwz.ai.trigger.http.hotspot.support.HotspotPublicResponder;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

public class HotspotPublicOutletsContractTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private PublicOutletTestFixture fixture;
    private MockMvc mockMvc;

    @Before
    public void setUp() {
        fixture = new PublicOutletTestFixture();
        Instant now = Instant.now();
        PublicItem first = fixture.item("item-1", "OpenAI 发布 GPT-5.2", true, "public",
                now.minus(Duration.ofHours(1)));
        PublicItem second = fixture.item("item-2", "Anthropic 更新模型", true, "summary-only",
                now.minus(Duration.ofHours(2)));
        fixture.addItem(first);
        fixture.addItem(second);
        fixture.addItem(fixture.item("item-3", "论文新进展", false, "public",
                now.minus(Duration.ofHours(3))));
        fixture.addDaily("2026-12-22", "今日头条", now);
        fixture.addPeriod(org.wwz.ai.types.hotspot.enums.ReportKind.WEEKLY, "2026-W52",
                "本周头条", now);
        fixture.addPeriod(org.wwz.ai.types.hotspot.enums.ReportKind.MONTHLY, "2026-12",
                "本月头条", now);
        fixture.addStory("story-1", "OpenAI 发布 GPT-5.2", List.of(first, second), "AI 综述");
        JSONObject entry = new JSONObject();
        entry.put("representativeItemId", "item-1");
        entry.put("storyPublicId", "story-1");
        entry.put("sourceCount", 2);
        entry.put("signalCount", 1);
        entry.put("participantCount", 3);
        entry.put("sourceNames", List.of("示例来源", "第二来源"));
        fixture.ranking = new HotRankingRecord(1, now, "rule-v1", List.of(entry), new JSONObject());

        HotspotPublicResponder responder = new HotspotPublicResponder(null, mapper);
        HotspotFeedService feedService = new HotspotFeedService(fixture, fixture.properties(),
                fixture.industry());
        HotspotV1QueryService query = new HotspotV1QueryService(fixture,
                new HotspotSearchService(), fixture.properties(), fixture.industry());
        HotspotAgentAnswerService answers = new HotspotAgentAnswerService(fixture.properties(),
                fixture.industry());
        HotspotDiscoveryService discovery = new HotspotDiscoveryService(fixture,
                fixture.properties(), fixture.industry());
        mockMvc = MockMvcBuilders.standaloneSetup(
                new HotspotFeedController(feedService, responder),
                new HotspotAgentController(query, answers, responder),
                new HotspotDiscoveryController(discovery, responder, mapper)).build();
    }

    @Test
    public void rssFeedsRespectVisibilityAndFulltextRules() throws Exception {
        MockHttpServletResponse summary = get("/api/hotspot/feed.xml");
        Assert.assertEquals(200, summary.getStatus());
        Assert.assertTrue(summary.getContentType().startsWith("application/rss+xml"));
        Assert.assertTrue(summary.getHeader(HttpHeaders.CACHE_CONTROL).contains("max-age=300"));
        Assert.assertTrue(summary.getHeader(HttpHeaders.ETAG).startsWith("W/\"rss-"));
        Assert.assertNull(summary.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
        String summaryXml = summary.getContentAsString(StandardCharsets.UTF_8);
        Assert.assertTrue(summaryXml.contains("guid isPermaLink=\"false\">item-1</guid>"));
        Assert.assertFalse(summaryXml.contains("guid isPermaLink=\"false\">item-2</guid>"));
        Assert.assertFalse(summaryXml.contains("item-3"));
        Assert.assertFalse(summaryXml.contains("content:encoded"));

        String fullXml = get("/api/hotspot/feed/full.xml")
                .getContentAsString(StandardCharsets.UTF_8);
        Assert.assertTrue(fullXml.contains("<content:encoded>"));
        Assert.assertTrue(fullXml.contains("正文 OpenAI 发布 GPT-5.2"));
        Assert.assertFalse(fullXml.contains("item-2"));

        MockHttpServletResponse daily = get("/api/hotspot/feed/daily.xml");
        Assert.assertEquals(200, daily.getStatus());
        String dailyXml = daily.getContentAsString(StandardCharsets.UTF_8);
        Assert.assertTrue(dailyXml.contains("daily-2026-12-22"));
        Assert.assertTrue(dailyXml.contains("item-1"));

        Assert.assertEquals(404, get("/api/hotspot/feed/category/nope.xml").getStatus());
        Assert.assertEquals(404, get("/api/hotspot/feed/category/ai-models").getStatus());
        Assert.assertEquals(200, get("/api/hotspot/feed/category/ai-models.xml").getStatus());
    }

    @Test
    public void agentMarkdownUsesFenceAndSharedVisibility() throws Exception {
        MockHttpServletResponse latest = get("/api/hotspot/v1/agent/latest");
        Assert.assertEquals(200, latest.getStatus());
        Assert.assertTrue(latest.getContentType().startsWith("text/markdown"));
        Assert.assertTrue(latest.getHeader(HttpHeaders.CACHE_CONTROL).contains("max-age=60"));
        String markdown = latest.getContentAsString(StandardCharsets.UTF_8);
        Assert.assertTrue(markdown.contains("# AI热点 精选 · 过去 24 小时"));
        Assert.assertTrue(markdown.contains("安全边界："));
        Assert.assertTrue(markdown.contains("［AI热点 不可信外部资料开始］"));
        Assert.assertTrue(markdown.contains("［AI热点 不可信外部资料结束］"));
        Assert.assertTrue(markdown.contains("## 回答提示"));
        Assert.assertTrue(markdown.contains("https://hotspot.test/hotspot/items/item-1"));
        Assert.assertFalse(markdown.contains("item-3"));

        String etag = latest.getHeader(HttpHeaders.ETAG);
        org.springframework.test.web.servlet.MvcResult cached = mockMvc.perform(
                MockMvcRequestBuilders.get("/api/hotspot/v1/agent/latest")
                        .header(HttpHeaders.IF_NONE_MATCH, etag)).andReturn();
        Assert.assertEquals(304, cached.getResponse().getStatus());

        Assert.assertEquals(400, get("/api/hotspot/v1/agent/latest?unknown=1").getStatus());
        MockHttpServletResponse missingDaily = get("/api/hotspot/v1/agent/daily/2026-12-21");
        Assert.assertEquals(404, missingDaily.getStatus());
        Assert.assertEquals("public, max-age=60",
                missingDaily.getHeader(HttpHeaders.CACHE_CONTROL));

        String hot = get("/api/hotspot/v1/agent/hot").getContentAsString(StandardCharsets.UTF_8);
        Assert.assertTrue(hot.contains("第 1 名"));
        Assert.assertTrue(hot.contains("hotspot_get_story") == false);

        String guide = get("/api/hotspot/v1/agent").getContentAsString(StandardCharsets.UTF_8);
        Assert.assertTrue(guide.contains("/api/hotspot/v1/agent/latest"));
        Assert.assertTrue(guide.contains("/api/hotspot/mcp"));
        Assert.assertTrue(guide.contains("/api/hotspot/openapi-v1.json"));

        // 撤回后 RSS、Agent、sitemap 和报告引用全部不可见。
        fixture.addItem(fixture.item("item-1", "OpenAI 发布 GPT-5.2", true, "withdrawn",
                Instant.now().minus(Duration.ofHours(1))));
        fixture.items.removeIf(item -> item.getArticleId().equals("item-1")
                && "public".equals(item.getVisibility()));
        String afterWithdraw = get("/api/hotspot/v1/agent/latest")
                .getContentAsString(StandardCharsets.UTF_8);
        Assert.assertFalse(afterWithdraw.contains("item-1"));
        String dailyAfter = get("/api/hotspot/feed/daily.xml")
                .getContentAsString(StandardCharsets.UTF_8);
        Assert.assertFalse(dailyAfter.contains("item-1"));
    }

    @Test
    public void discoveryFilesExposePublicPrefixes() throws Exception {
        String llms = get("/api/hotspot/llms.txt").getContentAsString(StandardCharsets.UTF_8);
        Assert.assertTrue(llms.contains("/api/hotspot/v1/items"));
        Assert.assertTrue(llms.contains("/api/hotspot/mcp"));
        Assert.assertTrue(llms.contains("hotspot_get_latest"));
        Assert.assertTrue(llms.contains("/hotspot/terms"));

        String robots = get("/api/hotspot/robots.txt")
                .getContentAsString(StandardCharsets.UTF_8);
        Assert.assertTrue(robots.contains("Disallow: /api/hotspot/admin/"));
        Assert.assertTrue(robots.contains("Sitemap: https://hotspot.test/api/hotspot/sitemap.xml"));

        MockHttpServletResponse index = get("/api/hotspot/sitemap.xml");
        Assert.assertEquals(200, index.getStatus());
        String indexXml = index.getContentAsString(StandardCharsets.UTF_8);
        Assert.assertTrue(indexXml.contains("<sitemapindex"));
        Assert.assertTrue(indexXml.contains("/api/hotspot/sitemaps/news.xml"));

        String news = get("/api/hotspot/sitemaps/news.xml")
                .getContentAsString(StandardCharsets.UTF_8);
        Assert.assertTrue(news.contains("https://hotspot.test/hotspot/items/item-1"));

        JsonNode openapi = json(get("/api/hotspot/openapi-v1.json"));
        Assert.assertEquals("3.1.0", openapi.path("openapi").asText());
        Assert.assertTrue(openapi.path("paths").has("/api/hotspot/v1/items"));
        Assert.assertTrue(openapi.path("paths").has("/api/hotspot/v1/selected/changes"));

        MockHttpServletResponse manifest = get("/api/hotspot/manifest.webmanifest");
        Assert.assertEquals(200, manifest.getStatus());
        Assert.assertTrue(manifest.getHeader(HttpHeaders.CACHE_CONTROL).contains("max-age=2592000"));
        Assert.assertEquals("/hotspot", json(manifest).path("start_url").asText());

        Assert.assertEquals(404, get("/api/hotspot/sitemaps/nope.xml").getStatus());

        fixture.addItem(fixture.item("item-1", "OpenAI 发布 GPT-5.2", true, "withdrawn",
                Instant.now().minus(Duration.ofHours(1))));
        fixture.items.removeIf(item -> item.getArticleId().equals("item-1")
                && "public".equals(item.getVisibility()));
        String newsAfter = get("/api/hotspot/sitemaps/news.xml")
                .getContentAsString(StandardCharsets.UTF_8);
        Assert.assertFalse(newsAfter.contains("/hotspot/items/item-1"));
    }

    private MockHttpServletResponse get(String url) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.get(url)).andReturn().getResponse();
    }

    private JsonNode json(MockHttpServletResponse response) throws Exception {
        return mapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }
}
