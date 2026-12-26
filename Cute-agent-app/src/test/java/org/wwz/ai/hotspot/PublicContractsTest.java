package org.wwz.ai.hotspot;

import com.alibaba.fastjson.JSONObject;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.testcontainers.DockerClientFactory;
import org.wwz.ai.application.hotspot.agent.HotspotAgentAnswerService;
import org.wwz.ai.application.hotspot.feed.HotspotFeedService;
import org.wwz.ai.application.hotspot.mcp.HotspotMcpToolService;
import org.wwz.ai.application.hotspot.publication.HotspotReportQueryService;
import org.wwz.ai.application.hotspot.publication.HotspotSearchService;
import org.wwz.ai.application.hotspot.publication.HotspotSelectedSyncService;
import org.wwz.ai.application.hotspot.publication.HotspotSiteQueryService;
import org.wwz.ai.application.hotspot.publication.HotspotStoryQueryService;
import org.wwz.ai.application.hotspot.publication.HotspotTopicService;
import org.wwz.ai.application.hotspot.publication.HotspotV1QueryService;
import org.wwz.ai.application.hotspot.site.HotspotDiscoveryService;
import org.wwz.ai.config.hotspot.HotspotIndustryPackLoader;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository;
import org.wwz.ai.domain.hotspot.site.HotspotSiteContent;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog;
import org.wwz.ai.infrastructure.hotspot.publication.HotspotPublicQueryRepositoryAdapter;
import org.wwz.ai.trigger.http.hotspot.agent.HotspotAgentController;
import org.wwz.ai.trigger.http.hotspot.feed.HotspotFeedController;
import org.wwz.ai.trigger.http.hotspot.mcp.HotspotMcpController;
import org.wwz.ai.trigger.http.hotspot.mcp.HotspotMcpProtocolService;
import org.wwz.ai.trigger.http.hotspot.publicapi.HotspotV1Controller;
import org.wwz.ai.trigger.http.hotspot.site.HotspotDiscoveryController;
import org.wwz.ai.trigger.http.hotspot.site.HotspotSiteController;
import org.wwz.ai.trigger.http.hotspot.support.HotspotPublicResponder;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * T157：公开 API、站点 API、RSS、Agent Markdown、MCP、ETag/304 和撤回一致性的汇总回归。
 */
public class PublicContractsTest extends HotspotMySqlTestSupport {

    private static DataSource dataSource;
    private static JdbcTemplate jdbc;
    private static HotspotPublicDbFixture db;
    private final ObjectMapper mapper = new ObjectMapper();
    private MockMvc mockMvc;

    @BeforeClass
    public static void startDatabase() {
        Assume.assumeTrue("Docker is required for MySQL 8.4 integration tests",
                DockerClientFactory.instance().isDockerAvailable());
        MYSQL.start();
        dataSource = newDataSource();
        applyMigrations(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        db = new HotspotPublicDbFixture(dataSource);
    }

    @AfterClass
    public static void stopDatabase() {
        if (MYSQL.isRunning()) {
            MYSQL.stop();
        }
    }

    @Before
    public void setUp() {
        System.setProperty("java.awt.headless", "true");
        for (String table : List.of("hotspot_story_alias", "hotspot_report", "hotspot_hot_ranking",
                "hotspot_selected_ledger", "hotspot_selected_state", "hotspot_publication",
                "hotspot_fact_article", "hotspot_fact", "hotspot_story", "hotspot_article",
                "hotspot_source")) {
            jdbc.update("DELETE FROM " + table);
        }
        Instant now = Instant.now();
        db.insertSource("source-1", "示例来源", true);
        db.insertArticle("item-1", "source-1", "OpenAI 发布 GPT-5.2",
                "https://source.test/item-1", "正文一", "<p>正文一</p>", now.minus(Duration.ofHours(1)));
        db.insertArticle("item-2", "source-1", "Anthropic 更新模型",
                "https://source.test/item-2", "正文二", "<p>正文二</p>", now.minus(Duration.ofHours(2)));
        db.insertArticle("item-3", "source-1", "仅摘要条目",
                "https://source.test/item-3", "正文三", "<p>正文三</p>", now.minus(Duration.ofHours(3)));
        db.insertArticle("item-4", "source-1", "已撤回条目",
                "https://source.test/item-4", "正文四", "<p>正文四</p>", now.minus(Duration.ofHours(4)));
        db.insertStory(10L, "story-t157", "OpenAI 发布 GPT-5.2", "AI 综述", now);
        db.insertStory(11L, "story-old-157", "旧事件", "旧综述", now.minus(Duration.ofHours(5)));
        jdbc.update("UPDATE hotspot_story SET merged_into = 10 WHERE id = 11");
        jdbc.update("INSERT INTO hotspot_story_alias (public_id, story_id, created_at) VALUES (?,?,NOW(3))",
                "story-alias-157", 10L);
        db.insertFact(20L, "fact-t157-1", 10L, "OpenAI 发布 GPT-5.2");
        db.insertFact(21L, "fact-t157-2", 10L, "Anthropic 更新模型");
        db.insertPublication("item-1", "source-1", "public", true, true,
                "OpenAI 发布 GPT-5.2", "摘要一", "推荐理由一", "ai-models", 86,
                now.minus(Duration.ofHours(1)), 10L, 20L, "full", true, true,
                "https://source.test/item-1");
        db.insertPublication("item-2", "source-1", "public", true, true,
                "Anthropic 更新模型", "摘要二", "推荐理由二", "ai-models", 80,
                now.minus(Duration.ofHours(2)), 10L, 21L, "full", false, true,
                "https://source.test/item-2");
        db.insertPublication("item-3", "source-1", "summary-only", true, true,
                "仅摘要条目", "摘要三", "推荐理由三", "ai-models", 70,
                now.minus(Duration.ofHours(3)), null, null, "full", true, false,
                "https://source.test/item-3");
        db.insertPublication("item-4", "source-1", "withdrawn", true, false,
                "已撤回条目", "摘要四", "推荐理由四", "ai-models", 60,
                now.minus(Duration.ofHours(4)), null, null, "full", true, false,
                "https://source.test/item-4");

        JSONObject daily = new JSONObject();
        JSONObject lead = new JSONObject();
        lead.put("title", "今日头条");
        lead.put("leadParagraph", "导语");
        daily.put("lead", lead);
        daily.put("leadItemId", "item-1");
        JSONObject section = new JSONObject();
        section.put("label", "模型与产品");
        JSONObject first = new JSONObject();
        first.put("itemId", "item-1");
        first.put("title", "OpenAI 发布 GPT-5.2");
        JSONObject withdrawn = new JSONObject();
        withdrawn.put("itemId", "item-4");
        withdrawn.put("title", "已撤回条目");
        section.put("items", List.of(first, withdrawn));
        daily.put("sections", List.of(section));
        daily.put("highlights", List.of("item-1", "item-4"));
        daily.put("flashes", List.of());
        db.insertDailyReport("2026-12-22", daily.toJSONString(), now);

        JSONObject ranking = new JSONObject();
        ranking.put("representativeItemId", "item-1");
        ranking.put("storyPublicId", "story-t157");
        ranking.put("sourceCount", 2);
        ranking.put("signalCount", 1);
        ranking.put("participantCount", 3);
        ranking.put("sourceNames", List.of("示例来源"));
        db.insertHotRanking(JSONObject.toJSONString(List.of(ranking)), now);

        HotspotProperties props = new HotspotProperties();
        props.setSiteUrl("https://hotspot.test");
        props.setSiteName("AI热点");
        props.setMcpAllowedHosts(List.of("localhost", "127.0.0.1", "hotspot.test"));
        props.getMedia().setCacheDir(Path.of("target", "hotspot-t157-" + UUID.randomUUID()).toString());
        props.getMedia().setSignSecret("t157-secret");
        HotspotIndustryPack pack = new HotspotIndustryPackLoader(props).pack();
        HotspotPublicQueryRepository repository =
                new HotspotPublicQueryRepositoryAdapter(dataSource, pack);
        HotspotSelectedSyncService selected = new HotspotSelectedSyncService(repository, props);
        for (String id : List.of("item-1", "item-2", "item-3")) {
            selected.sync(id);
        }
        HotspotSearchService search = new HotspotSearchService();
        HotspotTopicCatalog catalog = HotspotTopicCatalog.empty();
        HotspotSiteContent content = HotspotSiteContent.builder().build();
        HotspotV1QueryService query = new HotspotV1QueryService(repository, search, props, pack);
        HotspotAgentAnswerService answers = new HotspotAgentAnswerService(props, pack);
        HotspotFeedService feeds = new HotspotFeedService(repository, props, pack);
        HotspotSiteQueryService site = new HotspotSiteQueryService(
                repository, search, props, pack, catalog, content);
        HotspotStoryQueryService stories = new HotspotStoryQueryService(repository, props, catalog);
        HotspotReportQueryService reports = new HotspotReportQueryService(repository, props, catalog);
        HotspotTopicService topics = new HotspotTopicService(repository, catalog, props);
        HotspotMcpToolService tools = new HotspotMcpToolService(query, answers, mapper);
        HotspotMcpProtocolService protocol = new HotspotMcpProtocolService(tools, props, mapper);
        HotspotDiscoveryService discovery = new HotspotDiscoveryService(repository, props, pack);
        HotspotPublicResponder responder = new HotspotPublicResponder(null, mapper);
        mockMvc = MockMvcBuilders.standaloneSetup(
                new HotspotV1Controller(query, selected, responder),
                new HotspotSiteController(site, stories, reports, topics, responder, props),
                new HotspotFeedController(feeds, responder),
                new HotspotAgentController(query, answers, responder),
                new HotspotMcpController(protocol, props),
                new HotspotDiscoveryController(discovery, responder, mapper)).build();
    }

    @Test
    public void v1ApiValidatesParamsPaginatesAndSupportsConditionalRequests() throws Exception {
        MockHttpServletResponse first = get("/api/hotspot/v1/items?mode=selected&limit=1");
        Assert.assertEquals(200, first.getStatus());
        JsonNode firstBody = json(first);
        Assert.assertEquals(1, firstBody.path("schemaVersion").asInt());
        Assert.assertEquals("selected", firstBody.path("query").path("mode").asText());
        Assert.assertEquals(1, firstBody.path("items").size());
        Assert.assertTrue(firstBody.path("page").path("hasMore").asBoolean());
        String cursor = firstBody.path("page").path("nextCursor").asText();
        Assert.assertFalse(cursor.isBlank());

        MockHttpServletResponse second = get("/api/hotspot/v1/items?mode=selected&limit=1&cursor=" + cursor);
        Assert.assertEquals(200, second.getStatus());
        Assert.assertNotEquals(firstBody.path("items").get(0).path("id").asText(),
                json(second).path("items").get(0).path("id").asText());

        Assert.assertEquals(400, get("/api/hotspot/v1/items?unknown=1").getStatus());
        Assert.assertEquals(400, get("/api/hotspot/v1/items?limit=0").getStatus());
        Assert.assertEquals(400, get("/api/hotspot/v1/items?mode=nope").getStatus());

        String etag = first.getHeader(HttpHeaders.ETAG);
        Assert.assertNotNull(etag);
        MockHttpServletResponse notModified = mockMvc.perform(
                MockMvcRequestBuilders.get("/api/hotspot/v1/items?mode=selected&limit=1")
                        .header(HttpHeaders.IF_NONE_MATCH, etag)).andReturn().getResponse();
        Assert.assertEquals(304, notModified.getStatus());
        Assert.assertEquals("", notModified.getContentAsString());

        Assert.assertEquals(200, get("/api/hotspot/v1/hot-topics").getStatus());
        Assert.assertEquals("story-t157",
                json(get("/api/hotspot/v1/hot-topics")).path("items").get(0).path("storyPublicId").asText());
        Assert.assertEquals(200, get("/api/hotspot/v1/stories/story-t157").getStatus());
        Assert.assertEquals(200, get("/api/hotspot/v1/dailies/latest").getStatus());

        MockHttpServletResponse merged = get("/api/hotspot/v1/stories/story-old-157");
        Assert.assertEquals(308, merged.getStatus());
        Assert.assertEquals("/api/hotspot/v1/stories/story-t157", merged.getHeader(HttpHeaders.LOCATION));
        Assert.assertEquals(200, get("/api/hotspot/v1/stories/story-alias-157").getStatus());
        Assert.assertEquals(404, get("/api/hotspot/v1/stories/story-missing").getStatus());
        Assert.assertEquals(405, post("/api/hotspot/v1/items", "{}").getStatus());
    }

    @Test
    public void siteApiCoversMetaTimelinePoolDetailAvailabilityAndErrors() throws Exception {
        MockHttpServletResponse meta = get("/api/hotspot/site/meta");
        Assert.assertEquals(200, meta.getStatus());
        String etag = meta.getHeader(HttpHeaders.ETAG);
        Assert.assertNotNull(etag);
        Assert.assertTrue(meta.getHeader(HttpHeaders.CACHE_CONTROL).contains("max-age=60"));
        MockHttpServletResponse meta304 = mockMvc.perform(
                MockMvcRequestBuilders.get("/api/hotspot/site/meta")
                        .header(HttpHeaders.IF_NONE_MATCH, etag)).andReturn().getResponse();
        Assert.assertEquals(304, meta304.getStatus());

        Assert.assertEquals(200, get("/api/hotspot/site/timeline?limit=10").getStatus());
        JsonNode pool = json(get("/api/hotspot/site/pool?tab=time"));
        Assert.assertTrue(ids(pool.path("items")).contains("item-1"));
        Assert.assertEquals(200, get("/api/hotspot/site/pool?q=OpenAI&tab=relevance").getStatus());

        JsonNode detail = json(get("/api/hotspot/site/items/item-1"));
        Assert.assertEquals("item-1", detail.path("id").asText());
        Assert.assertEquals("full", detail.path("readingMode").asText());
        Assert.assertEquals("summary-only", json(get("/api/hotspot/site/items/item-3"))
                .path("readingMode").asText());
        Assert.assertEquals(410, get("/api/hotspot/site/items/item-4").getStatus());

        JsonNode availability = json(get("/api/hotspot/site/items/availability?ids=item-1,item-4"));
        Assert.assertEquals("public", availability.path("item-1").path("status").asText());
        Assert.assertEquals("unavailable", availability.path("item-4").path("status").asText());

        MockHttpServletResponse markdown = get("/api/hotspot/site/items/item-1/markdown");
        Assert.assertEquals(200, markdown.getStatus());
        Assert.assertTrue(markdown.getContentType().startsWith("text/markdown"));
        Assert.assertEquals("noindex", markdown.getHeader("X-Robots-Tag"));

        Assert.assertEquals(200, get("/api/hotspot/site/stories/story-t157").getStatus());
        MockHttpServletResponse missing = get("/api/hotspot/site/stories/missing-story");
        Assert.assertEquals(404, missing.getStatus());
        Assert.assertTrue(missing.getContentType().startsWith("application/problem+json"));
    }

    @Test
    public void rssAgentAndDiscoveryRespectVisibilityAndCacheSemantics() throws Exception {
        MockHttpServletResponse feed = get("/api/hotspot/feed.xml");
        Assert.assertEquals(200, feed.getStatus());
        Assert.assertTrue(feed.getContentType().startsWith("application/rss+xml"));
        Assert.assertNotNull(feed.getHeader(HttpHeaders.ETAG));
        Assert.assertNull(feed.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
        String feedXml = feed.getContentAsString(StandardCharsets.UTF_8);
        Assert.assertTrue(feedXml.contains("item-1"));
        Assert.assertFalse(feedXml.contains("item-4"));
        Assert.assertFalse(feedXml.contains("content:encoded"));
        Assert.assertTrue(get("/api/hotspot/feed/full.xml")
                .getContentAsString(StandardCharsets.UTF_8).contains("<content:encoded>"));
        Assert.assertTrue(get("/api/hotspot/feed/daily.xml")
                .getContentAsString(StandardCharsets.UTF_8).contains("daily-2026-12-22"));

        MockHttpServletResponse agent = get("/api/hotspot/v1/agent/latest");
        Assert.assertEquals(200, agent.getStatus());
        Assert.assertTrue(agent.getContentType().startsWith("text/markdown"));
        String agentText = agent.getContentAsString(StandardCharsets.UTF_8);
        Assert.assertTrue(agentText.contains("item-1"));
        Assert.assertFalse(agentText.contains("item-4"));
        Assert.assertTrue(get("/api/hotspot/v1/agent/daily")
                .getContentAsString(StandardCharsets.UTF_8).contains("item-1"));
        Assert.assertTrue(get("/api/hotspot/v1/agent/hot")
                .getContentAsString(StandardCharsets.UTF_8).contains("story-t157"));

        MockHttpServletResponse sitemap = get("/api/hotspot/sitemap.xml");
        Assert.assertEquals(200, sitemap.getStatus());
        Assert.assertTrue(sitemap.getContentType().contains("xml"));
        Assert.assertTrue(get("/api/hotspot/llms.txt").getContentAsString(StandardCharsets.UTF_8)
                .contains("https://hotspot.test"));
        Assert.assertTrue(get("/api/hotspot/openapi-v1.json")
                .getContentAsString(StandardCharsets.UTF_8).contains("/api/hotspot/v1/items"));
    }

    @Test
    public void mcpAndAllOutletsDropWithdrawnItemsTogether() throws Exception {
        String list = mcpCall("1", "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}");
        JsonNode tools = mapper.readTree(list).path("result").path("tools");
        Assert.assertEquals(7, tools.size());

        JsonNode latest = mcpLatest("2");
        Assert.assertTrue(ids(latest).contains("item-1"));
        Assert.assertFalse(ids(latest).contains("item-4"));

        db.updateVisibility("item-1", "withdrawn", false);

        Assert.assertFalse(ids(json(get("/api/hotspot/v1/items?limit=10")).path("items")).contains("item-1"));
        Assert.assertFalse(ids(json(get("/api/hotspot/v1/items?mode=all&limit=10")).path("items")).contains("item-1"));
        Assert.assertFalse(get("/api/hotspot/v1/agent/latest")
                .getContentAsString(StandardCharsets.UTF_8).contains("item-1"));
        Assert.assertFalse(get("/api/hotspot/feed.xml")
                .getContentAsString(StandardCharsets.UTF_8).contains("item-1"));
        Assert.assertFalse(ids(mcpLatest("3")).contains("item-1"));
        Assert.assertEquals(410, get("/api/hotspot/site/items/item-1").getStatus());
        Assert.assertEquals("unavailable", json(get("/api/hotspot/site/items/availability?ids=item-1"))
                .path("item-1").path("status").asText());
        Assert.assertFalse(get("/api/hotspot/sitemaps/news.xml")
                .getContentAsString(StandardCharsets.UTF_8).contains("/hotspot/items/item-1"));
    }

    private MockHttpServletResponse get(String url) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.get(url)).andReturn().getResponse();
    }

    private MockHttpServletResponse post(String url, String body) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.post(url)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse();
    }

    private String mcpCall(String id, String body) throws Exception {
        MockHttpServletResponse response = mockMvc.perform(
                MockMvcRequestBuilders.post("/api/hotspot/mcp")
                        .header(HttpHeaders.HOST, "hotspot.test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body)).andReturn().getResponse();
        Assert.assertEquals(200, response.getStatus());
        Assert.assertEquals("no-store", response.getHeader(HttpHeaders.CACHE_CONTROL));
        Assert.assertNotNull(response.getHeader("MCP-Protocol-Version"));
        return response.getContentAsString(StandardCharsets.UTF_8);
    }

    private JsonNode mcpLatest(String id) throws Exception {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"hotspot_get_latest\",\"arguments\":{\"limit\":10}}}";
        String response = mcpCall(id, body);
        return mapper.readTree(response).path("result").path("structuredContent").path("items");
    }

    private JsonNode json(MockHttpServletResponse response) throws Exception {
        Assert.assertEquals(200, response.getStatus());
        return mapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private static List<String> ids(JsonNode items) {
        List<String> ids = new ArrayList<>();
        for (JsonNode item : items) {
            ids.add(item.path("id").asText());
        }
        return ids;
    }
}
