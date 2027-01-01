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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.testcontainers.DockerClientFactory;
import org.wwz.ai.application.hotspot.publication.HotspotReportQueryService;
import org.wwz.ai.application.hotspot.publication.HotspotSearchService;
import org.wwz.ai.application.hotspot.publication.HotspotSiteQueryService;
import org.wwz.ai.application.hotspot.publication.HotspotStoryQueryService;
import org.wwz.ai.application.hotspot.publication.HotspotTopicService;
import org.wwz.ai.config.hotspot.HotspotIndustryPackLoader;
import org.wwz.ai.config.hotspot.HotspotTopicLoader;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository;
import org.wwz.ai.domain.hotspot.site.HotspotSiteContent;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog;
import org.wwz.ai.infrastructure.hotspot.publication.HotspotPublicQueryRepositoryAdapter;
import org.wwz.ai.infrastructure.hotspot.search.HotspotSearchRepository;
import org.wwz.ai.trigger.http.hotspot.site.HotspotSiteController;
import org.wwz.ai.trigger.http.hotspot.support.HotspotPublicResponder;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * T050：匿名读者从首页到详情、事件、报告、主题的完整阅读链路，全程只读公开投影。
 */
public class PublicReadingFlowTest extends HotspotMySqlTestSupport {

    private static DataSource dataSource;
    private static JdbcTemplate jdbc;
    private static HotspotPublicDbFixture db;
    private static HotspotProperties props;
    private static HotspotPublicQueryRepository repository;
    private static HotspotIndustryPack pack;
    private static HotspotTopicCatalog catalog;
    private static HotspotSiteContent siteContent;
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
        props = new HotspotProperties();
        props.setSiteUrl("https://hotspot.test");
        props.setSiteName("AI热点");
        pack = new HotspotIndustryPackLoader(props).pack();
        HotspotTopicLoader loader = new HotspotTopicLoader();
        catalog = loader.catalog();
        siteContent = loader.siteContent();
        repository = new HotspotPublicQueryRepositoryAdapter(dataSource, pack,
                new HotspotSearchRepository(dataSource, catalog, pack));
    }

    @AfterClass
    public static void stopDatabase() {
        if (MYSQL.isRunning()) {
            MYSQL.stop();
        }
    }

    @Before
    public void setUp() {
        for (String table : List.of("runtime_search_documents", "hotspot_report",
                "hotspot_hot_ranking", "hotspot_publication", "hotspot_fact",
                "hotspot_fact_article", "hotspot_story", "hotspot_article", "hotspot_source")) {
            jdbc.update("DELETE FROM " + table);
        }
        Instant now = Instant.now();
        db.insertSource("source-1", "示例来源", true);
        db.insertSource("source-2", "第二来源", true);
        db.insertArticle("item-1", "source-1", "OpenAI 发布 GPT-5.2",
                "https://source.test/item-1", "OpenAI 发布 GPT-5.2 正文",
                "<h2>发布</h2><p>OpenAI 发布 GPT-5.2 正文</p>",
                now.minus(Duration.ofHours(1)));
        db.insertArticle("item-2", "source-2", "Anthropic 更新模型",
                "https://source.test/item-2", "Anthropic 更新模型正文",
                "<p>Anthropic 更新模型正文</p>", now.minus(Duration.ofHours(2)));
        db.insertArticle("item-4", "source-1", "已撤回条目",
                "https://source.test/item-4", "已撤回正文",
                "<p>已撤回正文</p>", now.minus(Duration.ofHours(4)));
        db.insertStory(10L, "story-t102", "OpenAI 发布 GPT-5.2", "AI 综述", now);
        db.insertFact(20L, "fact-t102-1", 10L, "OpenAI 发布 GPT-5.2");
        db.insertFact(21L, "fact-t102-2", 10L, "Anthropic 更新模型");
        db.insertPublication("item-1", "source-1", "public", true, true,
                "OpenAI 发布 GPT-5.2", "摘要一", "推荐理由一", "ai-models", 86,
                now.minus(Duration.ofHours(1)), 10L, 20L, "full", true, true,
                "https://source.test/item-1");
        jdbc.update("UPDATE hotspot_publication SET tags = ? WHERE article_id = ?",
                "[\"openai\",\"entity:openai\"]", "item-1");
        db.insertPublication("item-2", "source-2", "public", true, true,
                "Anthropic 更新模型", "摘要二", "推荐理由二", "ai-models", 80,
                now.minus(Duration.ofHours(2)), 10L, 21L, "full", false, true,
                "https://source.test/item-2");
        db.insertPublication("item-4", "source-1", "withdrawn", true, false,
                "已撤回条目", "摘要四", "推荐理由四", "ai-models", 60,
                now.minus(Duration.ofHours(4)), null, null, "full", true, false,
                "https://source.test/item-4");
        jdbc.update("""
                INSERT INTO runtime_search_documents
                    (article_id, title, summary, body_text, search_text)
                VALUES (?, ?, ?, ?, ?)
                """, "item-1", "OpenAI 发布 GPT-5.2", "摘要一",
                "OpenAI 发布 GPT-5.2 正文", "OpenAI 发布 GPT-5.2 摘要一 正文");
        jdbc.update("""
                INSERT INTO runtime_search_documents
                    (article_id, title, summary, body_text, search_text)
                VALUES (?, ?, ?, ?, ?)
                """, "item-2", "Anthropic 更新模型", "摘要二",
                "Anthropic 更新模型正文", "Anthropic 更新模型 摘要二 正文");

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
        ranking.put("title", "OpenAI 发布 GPT-5.2");
        ranking.put("sourceCount", 2);
        ranking.put("signalCount", 1);
        ranking.put("participantCount", 3);
        ranking.put("sourceNames", List.of("示例来源"));
        db.insertHotRanking(JSONObject.toJSONString(List.of(ranking)), now);

        HotspotSearchService search = new HotspotSearchService();
        HotspotSiteQueryService site = new HotspotSiteQueryService(
                repository, search, props, pack, catalog, siteContent);
        HotspotStoryQueryService stories = new HotspotStoryQueryService(
                repository, props, catalog);
        HotspotReportQueryService reports = new HotspotReportQueryService(repository, props, catalog);
        HotspotTopicService topics = new HotspotTopicService(repository, catalog, props);
        HotspotPublicResponder responder = new HotspotPublicResponder(null, mapper);
        mockMvc = MockMvcBuilders.standaloneSetup(new HotspotSiteController(
                site, stories, reports, topics, responder, props)).build();
    }

    @Test
    public void anonymousReaderCanBrowseHomeSearchDetailStoryReportsAndTopics() throws Exception {
        Assert.assertEquals(200, get("/api/hotspot/site/meta").getStatus());
        Assert.assertEquals(200, get("/api/hotspot/site/contact").getStatus());
        Assert.assertEquals(200, get("/api/hotspot/site/changelog").getStatus());
        Assert.assertEquals(200, get("/api/hotspot/site/stats").getStatus());

        JsonNode timeline = json(get("/api/hotspot/site/timeline?limit=10"));
        Assert.assertEquals(1, timeline.path("cards").size());
        Assert.assertEquals("item-2", timeline.path("cards").get(0).path("item").path("id").asText());
        Assert.assertEquals(1,
                timeline.path("cards").get(0).path("group").path("reportCount").asInt());
        Assert.assertTrue(timeline.path("cards").get(0).path("developments").size() >= 1);
        // 首页热门条至少 3 条才展示，夹具只有 1 条热点榜记录。
        Assert.assertEquals(0, timeline.path("hot").size());

        JsonNode pool = json(get("/api/hotspot/site/pool?page=1"));
        Assert.assertEquals("item-1", pool.path("items").get(0).path("id").asText());

        JsonNode search = json(get("/api/hotspot/site/pool?q=OpenAI&tab=relevance"));
        Assert.assertEquals("item-1", search.path("items").get(0).path("id").asText());

        JsonNode detail = json(get("/api/hotspot/site/items/item-1"));
        Assert.assertEquals("full", detail.path("readingMode").asText());
        Assert.assertTrue(detail.path("body").path("zh").asText().contains("OpenAI"));
        Assert.assertEquals("2026-12-22", detail.path("daily").path("key").asText());

        JsonNode original = json(get("/api/hotspot/site/items/item-1/original"));
        Assert.assertTrue(original.path("body").path("original").asText().contains("OpenAI"));

        MockHttpServletResponse markdown = get("/api/hotspot/site/items/item-1/markdown");
        Assert.assertEquals(200, markdown.getStatus());
        Assert.assertTrue(markdown.getContentType().startsWith("text/markdown"));
        Assert.assertTrue(markdown.getContentAsString(StandardCharsets.UTF_8)
                .contains("# OpenAI 发布 GPT-5.2"));

        MockHttpServletResponse gone = get("/api/hotspot/site/items/item-4");
        Assert.assertEquals(410, gone.getStatus());

        Assert.assertEquals(200, get("/api/hotspot/site/hot").getStatus());
        JsonNode stories = json(get("/api/hotspot/site/stories"));
        Assert.assertEquals(1, stories.path("total").asInt());
        JsonNode story = json(get("/api/hotspot/site/stories/story-t102"));
        Assert.assertTrue(story.path("timeline").size() >= 2);
        Assert.assertEquals(200, get("/api/hotspot/site/stories/story-t102/followups").getStatus());

        JsonNode topics = json(get("/api/hotspot/site/topics"));
        Assert.assertTrue(topics.path("topics").size() > 0);
        JsonNode topic = json(get("/api/hotspot/site/topics/openai"));
        Assert.assertEquals("openai", topic.path("topic").path("slug").asText());
        Assert.assertTrue(topic.path("items").size() >= 1);

        JsonNode reportLatest = json(get("/api/hotspot/site/reports/daily/latest-page"));
        Assert.assertEquals("2026-12-22", reportLatest.path("report").path("key").asText());
        JsonNode report = json(get("/api/hotspot/site/reports/daily/2026-12-22"));
        Assert.assertEquals("2026-12-22", report.path("key").asText());
        Assert.assertTrue(report.path("sections").size() >= 1);

        JsonNode suggestions = json(get("/api/hotspot/site/search/suggestions"));
        Assert.assertTrue(suggestions.path("hot").size() >= 1);

        JsonNode availability = json(get(
                "/api/hotspot/site/items/availability?ids=item-1,item-4"));
        Assert.assertEquals("public", availability.path("item-1").path("status").asText());
        Assert.assertEquals("unavailable", availability.path("item-4").path("status").asText());
    }

    @Test
    public void anonymousReaderSeesEmptyStatesBeforeAnyContentIsPublished() throws Exception {
        for (String table : List.of("runtime_search_documents", "hotspot_report",
                "hotspot_hot_ranking", "hotspot_publication", "hotspot_fact",
                "hotspot_fact_article", "hotspot_story", "hotspot_article", "hotspot_source")) {
            jdbc.update("DELETE FROM " + table);
        }

        JsonNode timeline = json(get("/api/hotspot/site/timeline"));
        Assert.assertEquals(0, timeline.path("cards").size());
        JsonNode pool = json(get("/api/hotspot/site/pool"));
        Assert.assertEquals(0, pool.path("items").size());
        Assert.assertEquals(0, pool.path("total").asInt());
        JsonNode stories = json(get("/api/hotspot/site/stories"));
        Assert.assertEquals(0, stories.path("total").asInt());
        JsonNode latest = json(get("/api/hotspot/site/reports/daily/latest-page"));
        Assert.assertTrue(latest.path("report").isNull());
        Assert.assertEquals(404, get("/api/hotspot/site/items/item-1").getStatus());
    }

    private MockHttpServletResponse get(String url) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.get(url)).andReturn().getResponse();
    }

    private JsonNode json(MockHttpServletResponse response) throws Exception {
        Assert.assertEquals(200, response.getStatus());
        Assert.assertTrue(response.getHeader(HttpHeaders.CONTENT_TYPE).startsWith("application/json"));
        return mapper.readTree(response.getContentAsByteArray());
    }
}
