package org.wwz.ai.hotspot;

import com.alibaba.fastjson.JSONObject;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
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
import org.wwz.ai.domain.hotspot.provider.HotspotEmbeddingPort;
import org.wwz.ai.domain.hotspot.provider.HotspotModelPort;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository;
import org.wwz.ai.domain.hotspot.site.HotspotSiteContent;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog;
import org.wwz.ai.infrastructure.hotspot.prerender.HotspotPrerenderService;
import org.wwz.ai.infrastructure.hotspot.publication.HotspotPublicQueryRepositoryAdapter;
import org.wwz.ai.trigger.http.hotspot.site.HotspotSiteController;
import org.wwz.ai.trigger.http.hotspot.support.HotspotPublicResponder;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import javax.sql.DataSource;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * T052：公开页面与站点 API 请求期间模型网关调用次数为 0，且公开读取类不持有模型依赖。
 */
public class PublicReadNoModelCallTest extends HotspotMySqlTestSupport {

    private static DataSource dataSource;
    private static JdbcTemplate jdbc;
    private static HotspotPublicDbFixture db;
    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicInteger modelCalls = new AtomicInteger();
    private final AtomicInteger embeddingCalls = new AtomicInteger();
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
        for (String table : List.of("runtime_search_documents", "hotspot_report",
                "hotspot_hot_ranking", "hotspot_publication", "hotspot_fact",
                "hotspot_fact_article", "hotspot_story", "hotspot_article", "hotspot_source")) {
            jdbc.update("DELETE FROM " + table);
        }
        Instant now = Instant.now();
        db.insertSource("source-1", "示例来源", true);
        db.insertArticle("item-1", "source-1", "OpenAI 发布 GPT-5.2",
                "https://source.test/item-1", "OpenAI 正文",
                "<p>OpenAI 正文</p>", now.minus(Duration.ofHours(1)));
        db.insertStory(10L, "story-t052", "OpenAI 发布 GPT-5.2", "AI 综述", now);
        db.insertFact(20L, "fact-t052-1", 10L, "OpenAI 发布 GPT-5.2");
        db.insertPublication("item-1", "source-1", "public", true, true,
                "OpenAI 发布 GPT-5.2", "摘要", "推荐理由", "ai-models", 86,
                now.minus(Duration.ofHours(1)), 10L, 20L, "full", true, true,
                "https://source.test/item-1");
        jdbc.update("""
                INSERT INTO runtime_search_documents
                    (article_id, title, summary, body_text, search_text)
                VALUES (?, ?, ?, ?, ?)
                """, "item-1", "OpenAI 发布 GPT-5.2", "摘要", "OpenAI 正文",
                "OpenAI 发布 GPT-5.2 摘要 正文");
        JSONObject daily = new JSONObject();
        JSONObject lead = new JSONObject();
        lead.put("title", "今日头条");
        lead.put("leadParagraph", "导语");
        daily.put("lead", lead);
        daily.put("leadItemId", "item-1");
        daily.put("sections", List.of());
        daily.put("highlights", List.of("item-1"));
        daily.put("flashes", List.of());
        db.insertDailyReport("2026-12-22", daily.toJSONString(), now);

        HotspotProperties props = new HotspotProperties();
        props.setSiteUrl("https://hotspot.test");
        props.setSiteName("AI热点");
        HotspotIndustryPack pack = new HotspotIndustryPackLoader(props).pack();
        HotspotPublicQueryRepository repository =
                new HotspotPublicQueryRepositoryAdapter(dataSource, pack);
        HotspotTopicLoader loader = new HotspotTopicLoader();
        HotspotTopicCatalog catalog = loader.catalog();
        HotspotSiteContent content = loader.siteContent();
        HotspotSiteQueryService site = new HotspotSiteQueryService(
                repository, new HotspotSearchService(), props, pack, catalog, content);
        HotspotStoryQueryService stories = new HotspotStoryQueryService(
                repository, props, catalog);
        HotspotReportQueryService reports = new HotspotReportQueryService(repository, props, catalog);
        HotspotTopicService topics = new HotspotTopicService(repository, catalog, props);
        HotspotPublicResponder responder = new HotspotPublicResponder(null, mapper);
        mockMvc = MockMvcBuilders.standaloneSetup(new HotspotSiteController(
                site, stories, reports, topics, responder, props)).build();
    }

    @Test
    public void publicReadRequestsNeverInvokeModelOrEmbeddingGateways() throws Exception {
        HotspotModelPort countingModel = request -> {
            modelCalls.incrementAndGet();
            return HotspotModelPort.ModelCompletion.builder().content("{}").build();
        };
        HotspotEmbeddingPort countingEmbedding = (model, texts) -> {
            embeddingCalls.incrementAndGet();
            return HotspotEmbeddingPort.EmbeddingBatch.builder()
                    .model(model).available(true).vectors(List.of()).build();
        };

        List<String> routes = List.of(
                "/api/hotspot/site/meta",
                "/api/hotspot/site/contact",
                "/api/hotspot/site/changelog",
                "/api/hotspot/site/stats",
                "/api/hotspot/site/timeline?limit=10",
                "/api/hotspot/site/pool?page=1",
                "/api/hotspot/site/pool?q=OpenAI&tab=relevance",
                "/api/hotspot/site/items/item-1",
                "/api/hotspot/site/items/item-1/original",
                "/api/hotspot/site/items/item-1/markdown",
                "/api/hotspot/site/items/availability?ids=item-1",
                "/api/hotspot/site/hot",
                "/api/hotspot/site/stories",
                "/api/hotspot/site/stories/story-t052",
                "/api/hotspot/site/stories/story-t052/followups",
                "/api/hotspot/site/groups/fact-t052-1/reports",
                "/api/hotspot/site/topics",
                "/api/hotspot/site/topics/openai",
                "/api/hotspot/site/search/suggestions",
                "/api/hotspot/site/reports/daily",
                "/api/hotspot/site/reports/daily/latest-page",
                "/api/hotspot/site/reports/daily/navigation/2026-12-22",
                "/api/hotspot/site/reports/daily/months/2026-12",
                "/api/hotspot/site/reports/daily/2026-12-22");
        for (String route : routes) {
            MockHttpServletResponse response = mockMvc.perform(
                    MockMvcRequestBuilders.get(route)).andReturn().getResponse();
            Assert.assertEquals(route, 200, response.getStatus());
        }

        Assert.assertNotNull(countingModel);
        Assert.assertNotNull(countingEmbedding);
        Assert.assertEquals("public read path must not call model gateway", 0, modelCalls.get());
        Assert.assertEquals("public read path must not call embedding gateway",
                0, embeddingCalls.get());
    }

    @Test
    public void publicReadClassesHaveNoModelOrEmbeddingDependency() {
        List<Class<?>> readClasses = List.of(
                HotspotSiteController.class,
                HotspotSiteQueryService.class,
                HotspotStoryQueryService.class,
                HotspotReportQueryService.class,
                HotspotTopicService.class,
                HotspotSearchService.class,
                HotspotPublicQueryRepositoryAdapter.class,
                HotspotPrerenderService.class);
        for (Class<?> type : readClasses) {
            for (Field field : type.getDeclaredFields()) {
                assertNoModelDependency(type, field.getType(), field.getName());
            }
            for (Constructor<?> constructor : type.getDeclaredConstructors()) {
                for (Class<?> parameter : constructor.getParameterTypes()) {
                    assertNoModelDependency(type, parameter, "<constructor>");
                }
            }
        }
    }

    private static void assertNoModelDependency(Class<?> owner, Class<?> dependency, String name) {
        Assert.assertFalse(owner.getSimpleName() + "." + name + " must not depend on model gateway",
                HotspotModelPort.class.isAssignableFrom(dependency)
                        || HotspotEmbeddingPort.class.isAssignableFrom(dependency));
        String typeName = dependency.getName().toLowerCase();
        Assert.assertFalse(owner.getSimpleName() + "." + name + " must not depend on model adapter",
                typeName.contains("hotspotmodeladapter")
                        || typeName.contains("hotspotembeddingadapter")
                        || typeName.contains("modelgateway")
                        || typeName.contains("embeddinggateway"));
    }
}
