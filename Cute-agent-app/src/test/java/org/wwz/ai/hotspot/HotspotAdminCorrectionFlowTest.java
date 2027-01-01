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
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.testcontainers.DockerClientFactory;
import org.wwz.ai.application.hotspot.admin.HotspotAdminContentService;
import org.wwz.ai.application.hotspot.admin.HotspotAuditService;
import org.wwz.ai.application.hotspot.admin.HotspotGroupingCorrectionService;
import org.wwz.ai.application.hotspot.admin.HotspotSettingService;
import org.wwz.ai.application.hotspot.agent.HotspotAgentAnswerService;
import org.wwz.ai.application.hotspot.events.HotspotGroupingService;
import org.wwz.ai.application.hotspot.events.HotspotSelectionValueService;
import org.wwz.ai.application.hotspot.feed.HotspotFeedService;
import org.wwz.ai.application.hotspot.mcp.HotspotMcpToolService;
import org.wwz.ai.application.hotspot.publication.HotspotPublicationService;
import org.wwz.ai.application.hotspot.publication.HotspotReportQueryService;
import org.wwz.ai.application.hotspot.publication.HotspotSearchService;
import org.wwz.ai.application.hotspot.publication.HotspotSelectedSyncService;
import org.wwz.ai.application.hotspot.publication.HotspotSiteQueryService;
import org.wwz.ai.application.hotspot.publication.HotspotStoryQueryService;
import org.wwz.ai.application.hotspot.publication.HotspotTopicService;
import org.wwz.ai.application.hotspot.publication.HotspotV1QueryService;
import org.wwz.ai.config.hotspot.HotspotIndustryPackLoader;
import org.wwz.ai.config.hotspot.HotspotTopicLoader;
import org.wwz.ai.domain.hotspot.content.HotspotContentRepository;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository;
import org.wwz.ai.domain.hotspot.site.HotspotSiteContent;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog;
import org.wwz.ai.infrastructure.hotspot.admin.HotspotAdminRepositoryAdapter;
import org.wwz.ai.infrastructure.hotspot.content.HotspotContentRepositoryAdapter;
import org.wwz.ai.infrastructure.hotspot.dao.admin.HotspotAuditLogMapper;
import org.wwz.ai.infrastructure.hotspot.dao.admin.HotspotSettingMapper;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotAnalysisMapper;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotArticleMapper;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotEditorialOverrideMapper;
import org.wwz.ai.infrastructure.hotspot.dao.job.HotspotJobMapper;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotCacheVersionMapper;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotPublicationMapper;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotSearchDocumentMapper;
import org.wwz.ai.infrastructure.hotspot.dao.source.HotspotSourceMapper;
import org.wwz.ai.infrastructure.hotspot.events.HotspotEventRepositoryAdapter;
import org.wwz.ai.infrastructure.hotspot.events.HotspotSelectionRecallAdapter;
import org.wwz.ai.infrastructure.hotspot.job.HotspotJobQueue;
import org.wwz.ai.infrastructure.hotspot.publication.HotspotPublicQueryRepositoryAdapter;
import org.wwz.ai.infrastructure.hotspot.publication.HotspotPublicationRepositoryAdapter;
import org.wwz.ai.infrastructure.hotspot.search.HotspotSearchRepository;
import org.wwz.ai.trigger.http.hotspot.feed.HotspotFeedController;
import org.wwz.ai.trigger.http.hotspot.mcp.HotspotMcpController;
import org.wwz.ai.trigger.http.hotspot.mcp.HotspotMcpProtocolService;
import org.wwz.ai.trigger.http.hotspot.publicapi.HotspotV1Controller;
import org.wwz.ai.trigger.http.hotspot.site.HotspotSiteController;
import org.wwz.ai.trigger.http.hotspot.support.HotspotPublicResponder;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

public class HotspotAdminCorrectionFlowTest extends HotspotMySqlTestSupport {

    private static DataSource dataSource;
    private static SqlSessionTemplate session;
    private static JdbcTemplate jdbc;
    private static HotspotPublicDbFixture db;
    private static HotspotProperties props;
    private static HotspotIndustryPack pack;
    private static HotspotPublicQueryRepository publicRepository;
    private static HotspotTopicCatalog catalog;
    private static HotspotSiteContent siteContent;

    private final ObjectMapper mapper = new ObjectMapper();
    private MockMvc mockMvc;
    private HotspotAdminContentService contentService;
    private HotspotGroupingCorrectionService groupingCorrectionService;
    private HotspotGroupingService groupingService;
    private HotspotPublicationService publicationService;
    private HotspotEventRepository events;

    @BeforeClass
    public static void startDatabase() {
        Assume.assumeTrue("Docker is required for MySQL 8.4 integration tests",
                DockerClientFactory.instance().isDockerAvailable());
        MYSQL.start();
        dataSource = newDataSource();
        applyMigrations(dataSource);
        session = newSqlSession(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        db = new HotspotPublicDbFixture(dataSource);
        props = new HotspotProperties();
        props.setSiteUrl("https://hotspot.test");
        props.setSiteName("AI热点");
        props.setMcpAllowedHosts(List.of("localhost", "127.0.0.1", "hotspot.test"));
        pack = new HotspotIndustryPackLoader(props).pack();
        HotspotTopicLoader loader = new HotspotTopicLoader();
        catalog = loader.catalog();
        siteContent = loader.siteContent();
        publicRepository = new HotspotPublicQueryRepositoryAdapter(dataSource, pack,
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
        for (String table : List.of("runtime_events", "scheduler_job_runs", "runtime_work_items",
                "hotspot_grouping_decision", "hotspot_grouping_override",
                "hotspot_story_signal", "hotspot_fact_article", "hotspot_selected_ledger",
                "hotspot_selected_state", "runtime_search_documents", "hotspot_report",
                "hotspot_hot_ranking", "hotspot_publication", "hotspot_editorial_override",
                "hotspot_analysis", "hotspot_fact", "hotspot_story", "hotspot_article",
                "hotspot_source", "user_preferences", "runtime_derived_versions",
                "hotspot_ingest_event")) {
            jdbc.update("DELETE FROM " + table);
        }

        Instant now = Instant.now();
        db.insertSource("source-1", "示例来源", true);
        db.insertArticle("item-1", "source-1", "模型原标题",
                "https://source.test/item-1", "OpenAI 发布 GPT-5.2 正文",
                "<p>OpenAI 发布 GPT-5.2 正文</p>", now.minus(Duration.ofHours(1)));
        jdbc.update("""
                UPDATE hotspot_article SET processing_state = 'analyzed', grouping_status = 'complete'
                WHERE id = 'item-1'
                """);
        db.insertStory(10L, "story-flow", "主事件", "主事件综述", now);
        db.insertStory(11L, "story-other", "另一事件", "另一事件综述", now);
        db.insertFact(20L, "fact-flow", 10L, "主事实");
        db.insertFact(30L, "fact-other", 11L, "另一事实");
        jdbc.update("""
                INSERT INTO hotspot_analysis
                    (article_id, input_revision, origin, relevance, category, tags, subjects,
                     title_zh, summary_zh, reason_zh, score, selected)
                VALUES (?, 1, 'model', 'pass', 'ai-models', '["openai"]', '["OpenAI"]',
                        ?, ?, ?, 86, 1)
                """, "item-1", "模型原标题", "模型原摘要", "模型推荐理由");

        HotspotPublicationRepositoryAdapter publications =
                new HotspotPublicationRepositoryAdapter(
                        session.getMapper(HotspotArticleMapper.class),
                        session.getMapper(HotspotSourceMapper.class),
                        session.getMapper(HotspotAnalysisMapper.class),
                        session.getMapper(HotspotEditorialOverrideMapper.class),
                        session.getMapper(HotspotPublicationMapper.class),
                        session.getMapper(HotspotSearchDocumentMapper.class),
                        session.getMapper(HotspotCacheVersionMapper.class));
        HotspotAdminRepositoryAdapter adminRepository = new HotspotAdminRepositoryAdapter(
                session.getMapper(HotspotAuditLogMapper.class),
                session.getMapper(HotspotSettingMapper.class), dataSource);
        HotspotContentRepositoryAdapter contentRepository =
                new HotspotContentRepositoryAdapter(dataSource);
        HotspotEventRepositoryAdapter eventRepository =
                new HotspotEventRepositoryAdapter(dataSource);
        HotspotSelectedSyncService selectedSync =
                new HotspotSelectedSyncService(publicRepository, props);
        publicationService = new HotspotPublicationService(publications, selectedSync);
        HotspotSettingService settingService =
                new HotspotSettingService(adminRepository, publications);
        HotspotAuditService auditService = new HotspotAuditService(adminRepository);
        HotspotJobQueue queue =
                new HotspotJobQueue(session.getMapper(HotspotJobMapper.class));
        contentService = new HotspotAdminContentService(adminRepository, contentRepository,
                publications, publicationService, auditService, queue);
        groupingCorrectionService = new HotspotGroupingCorrectionService(
                adminRepository, eventRepository, contentRepository, publications,
                auditService, queue, publicationService, null, null);
        groupingService = new HotspotGroupingService(eventRepository, contentRepository,
                publications, null, null, null, pack,
                new HotspotSelectionValueService(new HotspotSelectionRecallAdapter(dataSource),
                        request -> {
                            throw new IllegalStateException("unexpected model call");
                        },
                        (embeddingModel, texts) -> null, pack),
                publicationService);
        events = eventRepository;

        publicationService.rebuild("item-1");
        events.updatePublicationGrouping("item-1", 20L, 10L);

        JSONObject daily = new JSONObject();
        JSONObject lead = new JSONObject();
        lead.put("title", "今日头条");
        lead.put("leadParagraph", "导语");
        daily.put("lead", lead);
        daily.put("leadItemId", "item-1");
        JSONObject section = new JSONObject();
        section.put("label", "模型与产品");
        JSONObject entry = new JSONObject();
        entry.put("itemId", "item-1");
        entry.put("title", "模型原标题");
        section.put("items", List.of(entry));
        daily.put("sections", List.of(section));
        daily.put("highlights", List.of("item-1"));
        daily.put("flashes", List.of());
        db.insertDailyReport("2026-12-22", daily.toJSONString(), now);

        HotspotSearchService search = new HotspotSearchService();
        HotspotSiteQueryService site = new HotspotSiteQueryService(
                publicRepository, search, props, pack, catalog, siteContent);
        HotspotStoryQueryService stories = new HotspotStoryQueryService(
                publicRepository, props, catalog);
        HotspotReportQueryService reports = new HotspotReportQueryService(
                publicRepository, props, catalog);
        HotspotTopicService topics = new HotspotTopicService(publicRepository, catalog, props);
        HotspotV1QueryService query = new HotspotV1QueryService(
                publicRepository, search, props, pack);
        HotspotAgentAnswerService answers = new HotspotAgentAnswerService(props, pack);
        HotspotFeedService feeds = new HotspotFeedService(publicRepository, props, pack);
        HotspotMcpToolService tools = new HotspotMcpToolService(query, answers, mapper);
        HotspotMcpProtocolService protocol = new HotspotMcpProtocolService(tools, props, mapper);
        HotspotPublicResponder responder = new HotspotPublicResponder(null, mapper);
        mockMvc = MockMvcBuilders.standaloneSetup(
                new HotspotV1Controller(query, selectedSync, responder),
                new HotspotFeedController(feeds, responder),
                new HotspotMcpController(protocol, props),
                new HotspotSiteController(site, stories, reports, topics, responder, props))
                .build();
    }

    @Test
    public void manualOverrideWinsAndSynchronizesAllPublicOutlets() throws Exception {
        contentService.override("item-1", overrideBody(0, "人工标题", "人工摘要", 95),
                "admin-1", "req-override");

        Assert.assertEquals("人工标题", string("""
                SELECT title FROM hotspot_publication WHERE article_id = 'item-1'
                """));
        Assert.assertEquals("人工摘要", string("""
                SELECT summary FROM hotspot_publication WHERE article_id = 'item-1'
                """));
        Assert.assertEquals("人工标题", string("""
                SELECT title FROM runtime_search_documents WHERE article_id = 'item-1'
                """));

        JsonNode detail = json(get("/api/hotspot/site/items/item-1"));
        Assert.assertEquals("人工标题", detail.path("title").asText());
        Assert.assertEquals("人工摘要", detail.path("summary").asText());
        Assert.assertEquals("full", detail.path("readingMode").asText());

        JsonNode pool = json(mockMvc.perform(MockMvcRequestBuilders
                        .get("/api/hotspot/site/pool")
                        .param("q", "人工标题")
                        .param("tab", "relevance"))
                .andReturn().getResponse());
        Assert.assertEquals("item-1", pool.path("items").get(0).path("id").asText());

        String rss = get("/api/hotspot/feed.xml")
                .getContentAsString(StandardCharsets.UTF_8);
        Assert.assertTrue(rss.contains("人工标题"));

        JsonNode latest = mapper.readTree(mcpCall(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\","
                        + "\"params\":{\"name\":\"hotspot_get_latest\","
                        + "\"arguments\":{\"limit\":10}}}"));
        Assert.assertTrue(latest.path("result").path("structuredContent")
                .path("items").toString().contains("人工标题"));

        JsonNode report = json(get("/api/hotspot/site/reports/daily/2026-12-22"));
        Assert.assertEquals("模型原标题",
                report.path("highlights").get(0).path("title").asText());
        Assert.assertEquals("人工摘要",
                report.path("highlights").get(0).path("summary").asText());

        Assert.assertEquals(1L, count("""
                SELECT COUNT(*) FROM runtime_events WHERE event_kind = 'audit'
                WHERE action = 'article.override' AND actor = 'admin-1'
                  AND request_id = 'req-override'
                """));

        jdbc.update("""
                UPDATE hotspot_analysis SET title_zh = ?, summary_zh = ?, score = 10
                WHERE article_id = ?
                """, "自动新标题", "自动新摘要", "item-1");
        publicationService.rebuild("item-1");
        Assert.assertEquals("人工标题", string("""
                SELECT title FROM hotspot_publication WHERE article_id = 'item-1'
                """));
        Assert.assertEquals("人工摘要", string("""
                SELECT summary FROM hotspot_publication WHERE article_id = 'item-1'
                """));
        Assert.assertEquals("人工标题", string("""
                SELECT title FROM runtime_search_documents WHERE article_id = 'item-1'
                """));
    }

    @Test
    public void groupingCorrectionsSurviveAutomaticGroupingAndRegroupIsIdempotent() {
        Assert.assertEquals(10L, longValue(
                "SELECT story_id FROM hotspot_publication WHERE article_id = 'item-1'"));

        groupingCorrectionService.move("item-1",
                java.util.Map.of("factPublicId", "fact-other", "reason", "人工移动"),
                "admin-1", "req-move");
        Assert.assertEquals(1L, count("""
                SELECT COUNT(*) FROM hotspot_fact_article
                WHERE article_id = 'item-1' AND fact_id = 30 AND manual = 1
                """));
        Assert.assertEquals(30L, longValue(
                "SELECT fact_id FROM hotspot_publication WHERE article_id = 'item-1'"));
        Assert.assertEquals(11L, longValue(
                "SELECT story_id FROM hotspot_publication WHERE article_id = 'item-1'"));

        HotspotGroupingService.ProcessResult manual = groupingService.process("item-1");
        Assert.assertEquals("manual", manual.verdict());
        Assert.assertEquals(30L, longValue(
                "SELECT fact_id FROM hotspot_publication WHERE article_id = 'item-1'"));

        groupingCorrectionService.detach("item-1",
                java.util.Map.of("reason", "保持独立"), "admin-1", "req-detach");
        Assert.assertEquals(0L, count("""
                SELECT COUNT(*) FROM hotspot_fact_article WHERE article_id = 'item-1'
                """));
        Assert.assertEquals(0L, count("""
                SELECT COUNT(*) FROM hotspot_publication
                WHERE article_id = 'item-1' AND fact_id IS NOT NULL
                """));

        HotspotGroupingService.ProcessResult standalone = groupingService.process("item-1");
        Assert.assertEquals("standalone", standalone.verdict());
        Assert.assertEquals(0L, events.countStoryEvidence(11L));
        Assert.assertEquals(0L, count("""
                SELECT COUNT(*) FROM hotspot_fact_article WHERE article_id = 'item-1'
                """));

        java.util.Map<String, Object> regroupBody = java.util.Map.of(
                "requestId", "req-regroup", "reason", "显式重新归组");
        java.util.Map<String, Object> first = groupingCorrectionService.regroup(
                "item-1", regroupBody, "admin-1", "header-regroup");
        Assert.assertEquals(false, first.get("reused"));
        long jobId = ((Number) first.get("jobId")).longValue();
        Assert.assertEquals("pending", first.get("status"));
        Assert.assertEquals("pending", string("""
                SELECT grouping_status FROM hotspot_article WHERE id = 'item-1'
                """));

        jdbc.update("UPDATE hotspot_article SET grouping_status = 'complete' WHERE id = 'item-1'");
        java.util.Map<String, Object> replay = groupingCorrectionService.regroup(
                "item-1", regroupBody, "admin-1", "header-regroup");
        Assert.assertEquals(true, replay.get("reused"));
        Assert.assertEquals(jobId, ((Number) replay.get("jobId")).longValue());
        Assert.assertEquals("complete", string("""
                SELECT grouping_status FROM hotspot_article WHERE id = 'item-1'
                """));

        jdbc.update("UPDATE runtime_work_items SET status = 'succeeded' WHERE legacy_id = ?", jobId);
        java.util.Map<String, Object> afterSuccess = groupingCorrectionService.regroup(
                "item-1", regroupBody, "admin-1", "header-regroup");
        Assert.assertEquals("succeeded", afterSuccess.get("status"));
        Assert.assertEquals(1L, count("""
                SELECT COUNT(*) FROM runtime_work_items
                WHERE queue = 'events.group' AND dedupe_key = 'regroup:item-1:req-regroup'
                """));

        Assert.assertEquals(1L, count("""
                SELECT COUNT(*) FROM runtime_events WHERE event_kind = 'audit'
                WHERE action = 'article.grouping.move' AND request_id = 'req-move'
                """));
        Assert.assertEquals(1L, count("""
                SELECT COUNT(*) FROM runtime_events WHERE event_kind = 'audit'
                WHERE action = 'article.grouping.detach' AND request_id = 'req-detach'
                """));
        Assert.assertEquals(1L, count("""
                SELECT COUNT(*) FROM runtime_events WHERE event_kind = 'audit'
                WHERE action = 'article.grouping.regroup' AND request_id = 'header-regroup'
                """));
    }

    @Test
    public void rerunIsIdempotentAndVisibilityPropagatesToPublicOutlets() throws Exception {
        java.util.Map<String, Object> rerunBody = java.util.Map.of(
                "step", "analyze", "reason", "重跑分析", "requestId", "req-rerun");
        java.util.Map<String, Object> first = contentService.rerun(
                "item-1", rerunBody, "admin-1", "header-rerun");
        Assert.assertEquals(false, first.get("reused"));
        long jobId = ((Number) first.get("jobId")).longValue();
        Assert.assertEquals("pending", first.get("status"));
        Assert.assertEquals("new", string("""
                SELECT processing_state FROM hotspot_article WHERE id = 'item-1'
                """));

        jdbc.update("UPDATE hotspot_article SET processing_state = 'analyzed' WHERE id = 'item-1'");
        java.util.Map<String, Object> replay = contentService.rerun(
                "item-1", rerunBody, "admin-1", "header-rerun");
        Assert.assertEquals(true, replay.get("reused"));
        Assert.assertEquals(jobId, ((Number) replay.get("jobId")).longValue());
        Assert.assertEquals("analyzed", string("""
                SELECT processing_state FROM hotspot_article WHERE id = 'item-1'
                """));

        jdbc.update("UPDATE runtime_work_items SET status = 'succeeded' WHERE legacy_id = ?", jobId);
        java.util.Map<String, Object> afterSuccess = contentService.rerun(
                "item-1", rerunBody, "admin-1", "header-rerun");
        Assert.assertEquals("succeeded", afterSuccess.get("status"));
        Assert.assertEquals(1L, count("""
                SELECT COUNT(*) FROM runtime_work_items
                WHERE queue = 'content.analyze'
                  AND dedupe_key = 'rerun:analyze:item-1:req-rerun'
                """));

        contentService.visibility("item-1", java.util.Map.of(
                        "visibility", "summary-only", "reason", "仅摘要", "version", 0),
                "admin-1", "req-summary-only");
        JsonNode summaryOnly = json(get("/api/hotspot/site/items/item-1"));
        Assert.assertEquals("summary-only", summaryOnly.path("readingMode").asText());
        Assert.assertFalse(summaryOnly.path("body").path("hasBody").asBoolean());
        Assert.assertFalse(get("/api/hotspot/feed.xml")
                .getContentAsString(StandardCharsets.UTF_8).contains("item-1"));
        Assert.assertFalse(sitePoolHasItem("模型原标题"));
        String summaryMcp = mcpLatest();
        Assert.assertFalse(summaryMcp.contains("item-1"));
        Assert.assertFalse(summaryMcp.contains("OpenAI 发布 GPT-5.2 正文"));

        contentService.visibility("item-1", java.util.Map.of(
                        "visibility", "withdrawn", "reason", "撤回", "version", 1),
                "admin-1", "req-withdraw");
        Assert.assertEquals(410, get("/api/hotspot/site/items/item-1").getStatus());
        Assert.assertFalse(apiHasItem("item-1"));
        Assert.assertFalse(get("/api/hotspot/feed.xml")
                .getContentAsString(StandardCharsets.UTF_8).contains("item-1"));
        Assert.assertFalse(sitePoolHasItem("模型原标题"));
        Assert.assertFalse(mcpHasItem("item-1"));
        JsonNode report = json(get("/api/hotspot/site/reports/daily/2026-12-22"));
        Assert.assertFalse(report.path("highlights").get(0).path("available").asBoolean());

        Assert.assertEquals(2L, count("""
                SELECT COUNT(*) FROM runtime_events WHERE event_kind = 'audit'
                WHERE action = 'article.visibility' AND actor = 'admin-1'
                """));
    }

    private static java.util.Map<String, Object> overrideBody(int version, String title,
                                                               String summary, int score) {
        return java.util.Map.of(
                "version", version,
                "fields", java.util.Map.of(
                        "title", title, "summary", summary, "score", score),
                "reason", "人工纠正");
    }

    private boolean sitePoolHasItem(String query) throws Exception {
        JsonNode pool = json(mockMvc.perform(MockMvcRequestBuilders
                        .get("/api/hotspot/site/pool")
                        .param("q", query)
                        .param("tab", "relevance"))
                .andReturn().getResponse());
        for (JsonNode item : pool.path("items")) {
            if ("item-1".equals(item.path("id").asText())) {
                return true;
            }
        }
        return false;
    }

    private boolean apiHasItem(String itemId) throws Exception {
        JsonNode response = json(get("/api/hotspot/v1/items?mode=all&limit=10"));
        for (JsonNode item : response.path("items")) {
            if (itemId.equals(item.path("id").asText())) {
                return true;
            }
        }
        return false;
    }

    private boolean mcpHasItem(String itemId) throws Exception {
        JsonNode response = mapper.readTree(mcpLatest());
        for (JsonNode item : response.path("result").path("structuredContent").path("items")) {
            if (itemId.equals(item.path("id").asText())) {
                return true;
            }
        }
        return false;
    }

    private String mcpLatest() throws Exception {
        return mcpCall(
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\","
                        + "\"params\":{\"name\":\"hotspot_get_latest\","
                        + "\"arguments\":{\"limit\":10}}}");
    }

    private MockHttpServletResponse get(String url) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.get(url)).andReturn().getResponse();
    }

    private String mcpCall(String body) throws Exception {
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
        return mapper.readTree(response.getContentAsByteArray());
    }

    private String string(String sql) {
        return jdbc.queryForObject(sql, String.class);
    }

    private long longValue(String sql) {
        Long value = jdbc.queryForObject(sql, Long.class);
        return value == null ? 0L : value;
    }

    private long count(String sql) {
        Long value = jdbc.queryForObject(sql, Long.class);
        return value == null ? 0L : value;
    }
}
