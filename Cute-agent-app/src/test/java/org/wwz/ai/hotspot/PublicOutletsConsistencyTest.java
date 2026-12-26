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
import org.wwz.ai.application.hotspot.publication.HotspotSearchService;
import org.wwz.ai.application.hotspot.publication.HotspotSelectedSyncService;
import org.wwz.ai.application.hotspot.publication.HotspotV1QueryService;
import org.wwz.ai.application.hotspot.site.HotspotDiscoveryService;
import org.wwz.ai.config.hotspot.HotspotIndustryPackLoader;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository;
import org.wwz.ai.infrastructure.hotspot.media.OgImageRenderer;
import org.wwz.ai.infrastructure.hotspot.publication.HotspotPublicQueryRepositoryAdapter;
import org.wwz.ai.trigger.http.hotspot.agent.HotspotAgentController;
import org.wwz.ai.trigger.http.hotspot.feed.HotspotFeedController;
import org.wwz.ai.trigger.http.hotspot.mcp.HotspotMcpController;
import org.wwz.ai.trigger.http.hotspot.mcp.HotspotMcpProtocolService;
import org.wwz.ai.trigger.http.hotspot.media.HotspotOgController;
import org.wwz.ai.trigger.http.hotspot.publicapi.HotspotV1Controller;
import org.wwz.ai.trigger.http.hotspot.site.HotspotDiscoveryController;
import org.wwz.ai.trigger.http.hotspot.support.HotspotPublicResponder;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public class PublicOutletsConsistencyTest extends HotspotMySqlTestSupport {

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
        for (String table : List.of("hotspot_report", "hotspot_hot_ranking",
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
        db.insertStory(10L, "story-t102", "OpenAI 发布 GPT-5.2", "AI 综述", now);
        db.insertFact(20L, "fact-t102-1", 10L, "OpenAI 发布 GPT-5.2");
        db.insertFact(21L, "fact-t102-2", 10L, "Anthropic 更新模型");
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
        ranking.put("storyPublicId", "story-t102");
        ranking.put("sourceCount", 2);
        ranking.put("signalCount", 1);
        ranking.put("participantCount", 3);
        ranking.put("sourceNames", List.of("示例来源"));
        db.insertHotRanking(JSONObject.toJSONString(List.of(ranking)), now);

        HotspotProperties props = new HotspotProperties();
        props.setSiteUrl("https://hotspot.test");
        props.setSiteName("AI热点");
        props.setMcpAllowedHosts(List.of("localhost", "127.0.0.1", "hotspot.test"));
        props.getMedia().setCacheDir(Path.of("target", "hotspot-t102-" + UUID.randomUUID()).toString());
        props.getMedia().setSignSecret("t102-secret");
        HotspotIndustryPack pack = new HotspotIndustryPackLoader(props).pack();
        HotspotPublicQueryRepository repository =
                new HotspotPublicQueryRepositoryAdapter(dataSource, pack);
        HotspotSelectedSyncService selected = new HotspotSelectedSyncService(repository, props);
        selected.sync("item-1");
        selected.sync("item-2");
        selected.sync("item-3");
        HotspotV1QueryService query = new HotspotV1QueryService(repository,
                new HotspotSearchService(), props, pack);
        HotspotAgentAnswerService answers = new HotspotAgentAnswerService(props, pack);
        HotspotFeedService feeds = new HotspotFeedService(repository, props, pack);
        HotspotMcpToolService tools = new HotspotMcpToolService(query, answers, mapper);
        HotspotMcpProtocolService protocol = new HotspotMcpProtocolService(tools, props, mapper);
        HotspotDiscoveryService discovery = new HotspotDiscoveryService(repository, props, pack);
        HotspotPublicResponder responder = new HotspotPublicResponder(null, mapper);
        OgImageRenderer og = new OgImageRenderer(props);
        mockMvc = MockMvcBuilders.standaloneSetup(
                new HotspotV1Controller(query, selected, responder),
                new HotspotFeedController(feeds, responder),
                new HotspotAgentController(query, answers, responder),
                new HotspotMcpController(protocol, props),
                new HotspotDiscoveryController(discovery, responder, mapper),
                new HotspotOgController(repository, og, props, pack)).build();
    }

    @Test
    public void withdrawalAndSummaryOnlyStayConsistentAcrossAllOutlets() throws Exception {
        JsonNode api = json(get("/api/hotspot/v1/items?limit=10"));
        List<String> apiIds = ids(api.path("items"));
        Assert.assertTrue(apiIds.contains("item-1"));
        Assert.assertTrue(apiIds.contains("item-2"));
        Assert.assertFalse(apiIds.contains("item-3"));
        Assert.assertFalse(apiIds.contains("item-4"));

        String rss = get("/api/hotspot/feed.xml").getContentAsString(StandardCharsets.UTF_8);
        Assert.assertTrue(rss.contains("item-1"));
        Assert.assertTrue(rss.contains("item-2"));
        Assert.assertFalse(rss.contains("item-3"));
        Assert.assertFalse(rss.contains("item-4"));
        String fullRss = get("/api/hotspot/feed/full.xml")
                .getContentAsString(StandardCharsets.UTF_8);
        Assert.assertTrue(fullRss.contains("<content:encoded>"));
        Assert.assertFalse(fullRss.contains("item-3"));

        String agent = get("/api/hotspot/v1/agent/latest")
                .getContentAsString(StandardCharsets.UTF_8);
        Assert.assertTrue(agent.contains("item-1"));
        Assert.assertTrue(agent.contains("item-2"));
        Assert.assertFalse(agent.contains("item-3"));
        Assert.assertFalse(agent.contains("item-4"));

        String mcp = mcpCall("7",
                "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\","
                        + "\"params\":{\"name\":\"hotspot_get_latest\","
                        + "\"arguments\":{\"limit\":10}}}");
        JsonNode mcpIds = mapper.readTree(mcp).path("result").path("structuredContent")
                .path("items");
        List<String> mcpList = ids(mcpIds);
        Assert.assertTrue(mcpList.contains("item-1"));
        Assert.assertFalse(mcpList.contains("item-3"));
        Assert.assertFalse(mcpList.contains("item-4"));

        String news = get("/api/hotspot/sitemaps/news.xml")
                .getContentAsString(StandardCharsets.UTF_8);
        Assert.assertTrue(news.contains("/hotspot/items/item-1"));
        Assert.assertFalse(news.contains("/hotspot/items/item-3"));
        Assert.assertFalse(news.contains("/hotspot/items/item-4"));

        String hot = get("/api/hotspot/v1/agent/hot").getContentAsString(StandardCharsets.UTF_8);
        Assert.assertTrue(hot.contains("第 1 名"));
        Assert.assertTrue(hot.contains("story-t102"));

        String feedDaily = get("/api/hotspot/feed/daily.xml")
                .getContentAsString(StandardCharsets.UTF_8);
        Assert.assertTrue(feedDaily.contains("item-1"));
        Assert.assertFalse(feedDaily.contains("item-4"));
        String agentDaily = get("/api/hotspot/v1/agent/daily")
                .getContentAsString(StandardCharsets.UTF_8);
        Assert.assertTrue(agentDaily.contains("item-1"));
        Assert.assertFalse(agentDaily.contains("item-4"));

        Assert.assertEquals(200, get("/api/hotspot/og/items/item-1.png").getStatus());
        Assert.assertEquals(404, get("/api/hotspot/og/items/item-4.png").getStatus());

        db.updateVisibility("item-1", "withdrawn", false);

        List<String> afterApi = ids(json(get("/api/hotspot/v1/items?limit=10")).path("items"));
        Assert.assertFalse(afterApi.contains("item-1"));
        String afterAgent = get("/api/hotspot/v1/agent/latest")
                .getContentAsString(StandardCharsets.UTF_8);
        Assert.assertFalse(afterAgent.contains("item-1"));
        JsonNode afterMcp = mapper.readTree(mcpCall("8",
                "{\"jsonrpc\":\"2.0\",\"id\":8,\"method\":\"tools/call\","
                        + "\"params\":{\"name\":\"hotspot_get_latest\","
                        + "\"arguments\":{\"limit\":10}}}"))
                .path("result").path("structuredContent").path("items");
        Assert.assertFalse(ids(afterMcp).contains("item-1"));
        Assert.assertFalse(get("/api/hotspot/feed.xml")
                .getContentAsString(StandardCharsets.UTF_8).contains("item-1"));
        Assert.assertFalse(get("/api/hotspot/sitemaps/news.xml")
                .getContentAsString(StandardCharsets.UTF_8).contains("/hotspot/items/item-1"));
        Assert.assertEquals(404, get("/api/hotspot/og/items/item-1.png").getStatus());
        String afterDaily = get("/api/hotspot/v1/agent/daily")
                .getContentAsString(StandardCharsets.UTF_8);
        Assert.assertFalse(afterDaily.contains("item-1"));
        String afterDailyFeed = get("/api/hotspot/feed/daily.xml")
                .getContentAsString(StandardCharsets.UTF_8);
        Assert.assertFalse(afterDailyFeed.contains("item-1"));
    }

    private MockHttpServletResponse get(String url) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.get(url)).andReturn().getResponse();
    }

    private String mcpCall(String id, String body) throws Exception {
        MockHttpServletResponse response = mockMvc.perform(
                MockMvcRequestBuilders.post("/api/hotspot/mcp")
                        .header(HttpHeaders.HOST, "hotspot.test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body)).andReturn().getResponse();
        Assert.assertEquals(200, response.getStatus());
        return response.getContentAsString(StandardCharsets.UTF_8);
    }

    private JsonNode json(MockHttpServletResponse response) throws Exception {
        Assert.assertEquals(200, response.getStatus());
        return mapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private static List<String> ids(JsonNode items) {
        java.util.ArrayList<String> ids = new java.util.ArrayList<>();
        for (JsonNode item : items) {
            ids.add(item.path("id").asText());
        }
        return ids;
    }
}
