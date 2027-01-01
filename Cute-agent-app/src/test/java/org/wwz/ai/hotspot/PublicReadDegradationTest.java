package org.wwz.ai.hotspot;

import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DelegatingDataSource;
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
import org.wwz.ai.domain.hotspot.publication.HotspotResponseCachePort;
import org.wwz.ai.domain.hotspot.publication.HotspotResponseCachePort.CachedResponse;
import org.wwz.ai.domain.hotspot.site.HotspotSiteContent;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog;
import org.wwz.ai.infrastructure.hotspot.publication.HotspotPublicQueryRepositoryAdapter;
import org.wwz.ai.infrastructure.hotspot.search.HotspotSearchRepository;
import org.wwz.ai.trigger.http.hotspot.site.HotspotSiteController;
import org.wwz.ai.trigger.http.hotspot.support.HotspotPublicResponder;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import javax.sql.DataSource;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * T127：MySQL 短暂不可用时公开读回退 stale/L0 快照，没有快照才 503；恢复后自动回到正常读。
 */
public class PublicReadDegradationTest extends HotspotMySqlTestSupport {

    private static DataSource dataSource;
    private static JdbcTemplate jdbc;
    private static HotspotPublicDbFixture db;
    private static TogglingDataSource toggling;
    private static HotspotPublicQueryRepository repository;
    private static HotspotProperties props;
    private static HotspotIndustryPack pack;
    private static HotspotTopicCatalog catalog;
    private static HotspotSiteContent siteContent;

    private InMemoryCache cache;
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
        toggling = new TogglingDataSource(dataSource);
        props = new HotspotProperties();
        props.setSiteUrl("https://hotspot.test");
        props.setSiteName("AI热点");
        pack = new HotspotIndustryPackLoader(props).pack();
        HotspotTopicLoader loader = new HotspotTopicLoader();
        catalog = loader.catalog();
        siteContent = loader.siteContent();
        repository = new HotspotPublicQueryRepositoryAdapter(toggling, pack,
                new HotspotSearchRepository(toggling, catalog, pack));
    }

    @AfterClass
    public static void stopDatabase() {
        if (toggling != null) {
            toggling.healthy = true;
        }
        if (MYSQL.isRunning()) {
            MYSQL.stop();
        }
    }

    @Before
    public void setUp() {
        toggling.healthy = true;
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
        db.insertStory(10L, "story-t127", "OpenAI 发布 GPT-5.2", "AI 综述", now);
        db.insertFact(20L, "fact-t127-1", 10L, "OpenAI 发布 GPT-5.2");
        db.insertPublication("item-1", "source-1", "public", true, true,
                "OpenAI 发布 GPT-5.2", "摘要", "推荐理由", "ai-models", 86,
                now.minus(Duration.ofHours(1)), 10L, 20L, "full", true, true,
                "https://source.test/item-1");

        cache = new InMemoryCache();
        HotspotSiteQueryService site = new HotspotSiteQueryService(repository,
                new HotspotSearchService(), props, pack, catalog, siteContent);
        HotspotStoryQueryService stories = new HotspotStoryQueryService(repository, props, catalog);
        HotspotReportQueryService reports = new HotspotReportQueryService(repository, props, catalog);
        HotspotTopicService topics = new HotspotTopicService(repository, catalog, props);
        HotspotPublicResponder responder = new HotspotPublicResponder(cache,
                new com.fasterxml.jackson.databind.ObjectMapper());
        mockMvc = MockMvcBuilders.standaloneSetup(new HotspotSiteController(
                site, stories, reports, topics, responder, props)).build();
    }

    @Test
    public void databaseOutageServesLastSnapshotThenRecovers() throws Exception {
        MockHttpServletResponse first = get("/api/hotspot/site/stories");
        Assert.assertEquals(200, first.getStatus());
        Assert.assertNull(first.getHeader(HotspotPublicResponder.DEGRADED_HEADER));
        String body = first.getContentAsString(StandardCharsets.UTF_8);

        cache.expireAll();
        toggling.healthy = false;

        MockHttpServletResponse degraded = get("/api/hotspot/site/stories");
        Assert.assertEquals(200, degraded.getStatus());
        Assert.assertEquals("stale", degraded.getHeader(HotspotPublicResponder.DEGRADED_HEADER));
        Assert.assertEquals("public, max-age=0, must-revalidate",
                degraded.getHeader(HttpHeaders.CACHE_CONTROL));
        Assert.assertEquals(body, degraded.getContentAsString(StandardCharsets.UTF_8));

        toggling.healthy = true;

        MockHttpServletResponse recovered = get("/api/hotspot/site/stories");
        Assert.assertEquals(200, recovered.getStatus());
        Assert.assertNull(recovered.getHeader(HotspotPublicResponder.DEGRADED_HEADER));
    }

    @Test
    public void outageWithoutSnapshotReturnsProblem503() throws Exception {
        toggling.healthy = false;

        MockHttpServletResponse response = get("/api/hotspot/site/timeline?limit=5");
        Assert.assertEquals(503, response.getStatus());
        Assert.assertTrue(response.getContentType().startsWith("application/problem+json"));
        Assert.assertEquals("no-store", response.getHeader(HttpHeaders.CACHE_CONTROL));

        toggling.healthy = true;
        Assert.assertEquals(200, get("/api/hotspot/site/timeline?limit=5").getStatus());
    }

    @Test
    public void publicReadPathHasNoModelOrEmbeddingDependency() {
        for (Class<?> type : List.of(HotspotSiteQueryService.class,
                HotspotStoryQueryService.class, HotspotReportQueryService.class,
                HotspotTopicService.class)) {
            for (Field field : type.getDeclaredFields()) {
                Assert.assertFalse(type.getSimpleName() + " depends on " + field.getType().getName(),
                        HotspotModelPort.class.isAssignableFrom(field.getType())
                                || HotspotEmbeddingPort.class.isAssignableFrom(field.getType()));
            }
        }
    }

    private MockHttpServletResponse get(String url) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.get(url)).andReturn().getResponse();
    }

    /** 可切换故障的只读数据源，用来模拟 MySQL 短暂不可用。 */
    private static final class TogglingDataSource extends DelegatingDataSource {
        private volatile boolean healthy = true;

        private TogglingDataSource(DataSource target) {
            super(target);
        }

        @Override
        public Connection getConnection() throws SQLException {
            if (!healthy) {
                throw new SQLException("simulated database outage", "08006");
            }
            return super.getConnection();
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            if (!healthy) {
                throw new SQLException("simulated database outage", "08006");
            }
            return super.getConnection(username, password);
        }
    }

    /** 内存响应缓存：过期条目仍保留，用于验证 stale 回退。 */
    private static final class InMemoryCache implements HotspotResponseCachePort {
        private final Map<String, CachedResponse> store = new ConcurrentHashMap<>();
        private volatile boolean expired;

        void expireAll() {
            expired = true;
        }

        @Override
        public Optional<CachedResponse> get(String key, Instant now) {
            CachedResponse response = store.get(key);
            if (response == null || expired || !response.expiresAt().isAfter(now)) {
                return Optional.empty();
            }
            return Optional.of(response);
        }

        @Override
        public Optional<CachedResponse> getStale(String key, Instant now) {
            return Optional.ofNullable(store.get(key));
        }

        @Override
        public void put(CachedResponse response) {
            store.put(response.key(), response);
        }

        @Override
        public long remainingTtlSeconds(String key, Instant now) {
            CachedResponse response = store.get(key);
            if (response == null || !response.expiresAt().isAfter(now)) {
                return 0L;
            }
            return Math.max(0L, Duration.between(now, response.expiresAt()).getSeconds());
        }

        @Override
        public void invalidate(String key) {
            store.remove(key);
        }

        @Override
        public void invalidateScope(String scope) {
            store.entrySet().removeIf(entry -> scope == null || "all".equals(scope)
                    || scope.equals(entry.getValue().scope()));
        }
    }

}
