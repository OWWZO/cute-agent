package org.wwz.ai.hotspot;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.mybatis.spring.SqlSessionTemplate;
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
import org.wwz.ai.application.hotspot.publication.HotspotSearchService;
import org.wwz.ai.application.hotspot.publication.HotspotSelectedSyncService;
import org.wwz.ai.application.hotspot.publication.HotspotV1QueryService;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository;
import org.wwz.ai.infrastructure.hotspot.cache.HotspotCacheVersionPoller;
import org.wwz.ai.infrastructure.hotspot.cache.HotspotReadCache;
import org.wwz.ai.infrastructure.hotspot.cache.HotspotResponseCache;
import org.wwz.ai.infrastructure.hotspot.cache.HotspotSnapshotStore;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotCacheVersionMapper;
import org.wwz.ai.infrastructure.hotspot.publication.HotspotPublicQueryRepositoryAdapter;
import org.wwz.ai.trigger.http.hotspot.publicapi.HotspotV1Controller;
import org.wwz.ai.trigger.http.hotspot.support.HotspotPublicResponder;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public class PublicCacheInvalidationTest extends HotspotMySqlTestSupport {

    private static final String ITEMS_CACHE_KEY =
            "v1:items:selected|7d|timeline|null|null|10|null";

    private static DataSource dataSource;
    private static JdbcTemplate jdbc;
    private static HotspotPublicDbFixture db;
    private static HotspotCacheVersionMapper versionMapper;

    private final ObjectMapper mapper = new ObjectMapper();
    private HotspotResponseCache responseCache;
    private HotspotReadCache readCache;
    private HotspotCacheVersionPoller poller;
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
        SqlSessionTemplate session = newSqlSession(dataSource);
        versionMapper = session.getMapper(HotspotCacheVersionMapper.class);
    }

    @AfterClass
    public static void stopDatabase() {
        if (MYSQL.isRunning()) {
            MYSQL.stop();
        }
    }

    @Before
    public void setUp() {
        for (String table : List.of("hotspot_selected_ledger", "hotspot_selected_state",
                "hotspot_publication", "hotspot_fact", "hotspot_story",
                "hotspot_fact_article", "hotspot_article", "hotspot_source")) {
            jdbc.update("DELETE FROM " + table);
        }
        Instant now = Instant.now();
        db.insertSource("source-1", "示例来源", true);
        db.insertArticle("item-1", "source-1", "缓存前标题",
                "https://source.test/item-1", "正文", "<p>正文</p>", now.minusSeconds(600));
        db.insertPublication("item-1", "source-1", "public", true, true, "缓存前标题",
                "摘要", "推荐理由", "ai-models", 86, now.minusSeconds(600), null, null,
                "full", true, true, "https://source.test/item-1");

        HotspotProperties props = new HotspotProperties();
        props.setSiteUrl("https://hotspot.test");
        props.setSiteName("AI热点");
        props.getCache().setL0Enabled(true);
        props.getCache().setL0Dir(Path.of("target", "hotspot-t103-" + UUID.randomUUID())
                .toString());
        HotspotPublicQueryRepository repository =
                new HotspotPublicQueryRepositoryAdapter(dataSource, null);
        HotspotV1QueryService query = new HotspotV1QueryService(repository,
                new HotspotSearchService(), props, null);
        HotspotSelectedSyncService selected = new HotspotSelectedSyncService(repository, props);
        responseCache = new HotspotResponseCache(props, new HotspotSnapshotStore(props));
        readCache = new HotspotReadCache(props);
        poller = new HotspotCacheVersionPoller(versionMapper, readCache, responseCache);
        HotspotPublicResponder responder = new HotspotPublicResponder(responseCache, mapper);
        mockMvc = MockMvcBuilders.standaloneSetup(
                new HotspotV1Controller(query, selected, responder)).build();
        poller.poll();
    }

    @Test
    public void versionChangeInvalidatesPublicApiCacheWithoutExtendingAbsoluteExpiry()
            throws Exception {
        MockHttpServletResponse first = getItems();
        Assert.assertEquals(200, first.getStatus());
        Assert.assertTrue(first.getContentAsString(StandardCharsets.UTF_8)
                .contains("缓存前标题"));
        Assert.assertEquals(60, maxAge(first));

        Instant firstExpiry = responseCache.get(ITEMS_CACHE_KEY, Instant.now())
                .orElseThrow().expiresAt();
        jdbc.update("UPDATE hotspot_publication SET title = ? WHERE article_id = ?",
                "直接改库后的标题", "item-1");
        Thread.sleep(1200);

        MockHttpServletResponse second = getItems();
        Assert.assertTrue(second.getContentAsString(StandardCharsets.UTF_8)
                .contains("缓存前标题"));
        int secondMaxAge = maxAge(second);
        Assert.assertTrue("缓存读取不应延长 max-age，实际为 " + secondMaxAge,
                secondMaxAge < 60 && secondMaxAge > 0);
        Assert.assertEquals(firstExpiry,
                responseCache.get(ITEMS_CACHE_KEY, Instant.now()).orElseThrow().expiresAt());

        versionMapper.increment("lists");
        poller.poll();

        Assert.assertTrue(responseCache.get(ITEMS_CACHE_KEY, Instant.now()).isEmpty());
        MockHttpServletResponse third = getItems();
        Assert.assertEquals(200, third.getStatus());
        Assert.assertTrue(third.getContentAsString(StandardCharsets.UTF_8)
                .contains("直接改库后的标题"));
        Assert.assertEquals(60, maxAge(third));
    }

    private MockHttpServletResponse getItems() throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.get("/api/hotspot/v1/items?limit=10"))
                .andReturn().getResponse();
    }

    private static int maxAge(MockHttpServletResponse response) {
        String header = response.getHeader("Cache-Control");
        Assert.assertNotNull(header);
        for (String part : header.split(",")) {
            String trimmed = part.trim();
            if (trimmed.startsWith("max-age=")) {
                return Integer.parseInt(trimmed.substring("max-age=".length()));
            }
        }
        Assert.fail("Cache-Control 缺少 max-age: " + header);
        return 0;
    }
}
