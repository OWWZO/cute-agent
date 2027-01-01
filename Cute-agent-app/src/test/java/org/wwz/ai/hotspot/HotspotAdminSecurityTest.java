package org.wwz.ai.hotspot;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.mockito.Mockito;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.testcontainers.DockerClientFactory;
import org.wwz.ai.application.auth.IAuthApplicationService;
import org.wwz.ai.application.auth.JwtTokenService;
import org.wwz.ai.application.hotspot.admin.HotspotAdminSourceService;
import org.wwz.ai.application.hotspot.admin.HotspotAuditService;
import org.wwz.ai.application.hotspot.admin.HotspotSettingService;
import org.wwz.ai.infrastructure.hotspot.admin.HotspotAdminRepositoryAdapter;
import org.wwz.ai.infrastructure.hotspot.dao.admin.HotspotAuditLogMapper;
import org.wwz.ai.infrastructure.hotspot.dao.admin.HotspotSettingMapper;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotAnalysisMapper;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotArticleMapper;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotEditorialOverrideMapper;
import org.wwz.ai.infrastructure.hotspot.dao.job.HotspotJobMapper;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotCacheVersionMapper;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotPublicationMapper;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotSearchDocumentMapper;
import org.wwz.ai.infrastructure.hotspot.dao.source.HotspotFetchRunMapper;
import org.wwz.ai.infrastructure.hotspot.dao.source.HotspotSourceMapper;
import org.wwz.ai.infrastructure.hotspot.job.HotspotJobQueue;
import org.wwz.ai.infrastructure.hotspot.publication.HotspotPublicationRepositoryAdapter;
import org.wwz.ai.infrastructure.hotspot.source.HotspotSourceRepositoryAdapter;
import org.wwz.ai.trigger.http.auth.AuthenticationFilter;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.List;
import java.util.Map;

public class HotspotAdminSecurityTest extends HotspotMySqlTestSupport {

    private static DataSource dataSource;
    private static SqlSessionTemplate session;
    private static JdbcTemplate jdbc;
    private HotspotAdminSourceService sourceService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeClass
    public static void startDatabase() {
        Assume.assumeTrue("Docker is required for MySQL 8.4 integration tests",
                DockerClientFactory.instance().isDockerAvailable());
        MYSQL.start();
        dataSource = newDataSource();
        applyMigrations(dataSource);
        session = newSqlSession(dataSource);
        jdbc = new JdbcTemplate(dataSource);
    }

    @AfterClass
    public static void stopDatabase() {
        if (MYSQL.isRunning()) {
            MYSQL.stop();
        }
    }

    @Before
    public void setUp() {
        for (String table : List.of("runtime_events", "user_preferences", "runtime_work_items",
                "hotspot_source", "runtime_derived_versions")) {
            jdbc.update("DELETE FROM " + table);
        }
        HotspotAdminRepositoryAdapter adminRepository = new HotspotAdminRepositoryAdapter(
                session.getMapper(HotspotAuditLogMapper.class),
                session.getMapper(HotspotSettingMapper.class), dataSource);
        HotspotPublicationRepositoryAdapter publications = new HotspotPublicationRepositoryAdapter(
                session.getMapper(HotspotArticleMapper.class),
                session.getMapper(HotspotSourceMapper.class),
                session.getMapper(HotspotAnalysisMapper.class),
                session.getMapper(HotspotEditorialOverrideMapper.class),
                session.getMapper(HotspotPublicationMapper.class),
                session.getMapper(HotspotSearchDocumentMapper.class),
                session.getMapper(HotspotCacheVersionMapper.class));
        HotspotSettingService settingService = new HotspotSettingService(adminRepository, publications);
        HotspotAuditService auditService = new HotspotAuditService(adminRepository);
        HotspotSourceRepositoryAdapter sourceRepository = new HotspotSourceRepositoryAdapter(
                session.getMapper(HotspotSourceMapper.class),
                session.getMapper(HotspotFetchRunMapper.class));
        HotspotJobQueue queue = new HotspotJobQueue(session.getMapper(HotspotJobMapper.class));
        sourceService = new HotspotAdminSourceService(adminRepository, sourceRepository,
                auditService, publications, queue, List.of());
    }

    @Test
    public void filterRejectsAnonymousAndNonAdmin() throws Exception {
        IAuthApplicationService auth = Mockito.mock(IAuthApplicationService.class);
        AuthenticationFilter filter = new AuthenticationFilter(auth, objectMapper);

        MockHttpServletRequest anonymous = new MockHttpServletRequest("GET", "/api/hotspot/admin/sources");
        MockHttpServletResponse anonymousResponse = new MockHttpServletResponse();
        filter.doFilter(anonymous, anonymousResponse, new MockFilterChain());
        Assert.assertEquals(401, anonymousResponse.getStatus());
        Assert.assertNull(anonymous.getAttribute(AuthenticationFilter.AUTHENTICATION_ATTRIBUTE));

        Instant now = Instant.now();
        JwtTokenService.AuthenticatedAccount user = new JwtTokenService.AuthenticatedAccount(
                "user-1", "s-1", "USER", now, now.plusSeconds(60));
        Mockito.when(auth.verifyAccessToken("token-user")).thenReturn(user);
        MockHttpServletRequest nonAdmin = new MockHttpServletRequest("GET", "/api/hotspot/admin/sources");
        nonAdmin.addHeader("Authorization", "Bearer token-user");
        MockHttpServletResponse forbiddenResponse = new MockHttpServletResponse();
        filter.doFilter(nonAdmin, forbiddenResponse, new MockFilterChain());
        Assert.assertEquals(403, forbiddenResponse.getStatus());
        Assert.assertNull(nonAdmin.getAttribute(AuthenticationFilter.AUTHENTICATION_ATTRIBUTE));

        JwtTokenService.AuthenticatedAccount admin = new JwtTokenService.AuthenticatedAccount(
                "admin-1", "s-2", "ADMIN", now, now.plusSeconds(60));
        Mockito.when(auth.verifyAccessToken("token-admin")).thenReturn(admin);
        MockHttpServletRequest adminRequest = new MockHttpServletRequest("GET", "/api/hotspot/admin/sources");
        adminRequest.addHeader("Authorization", "Bearer token-admin");
        MockHttpServletResponse okResponse = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(adminRequest, okResponse, chain);
        Assert.assertEquals(200, okResponse.getStatus());
        Assert.assertEquals(admin, adminRequest.getAttribute(AuthenticationFilter.AUTHENTICATION_ATTRIBUTE));
        Assert.assertNotNull(chain.getRequest());
    }

    @Test
    public void adminWritesAuditAndStaleVersionConflicts() {
        Map<String, Object> create = Map.of(
                "id", "rss-test", "name", "测试源", "kind", "rss",
                "config", Map.of("feedUrl", "https://example.com/feed.xml"),
                "reason", "新建");
        var created = sourceService.create(create, "admin-1", "req-create");
        Assert.assertEquals("rss-test", created.getId());

        Map<String, Object> audit = jdbc.queryForMap(
                "SELECT actor, action, subject, reason FROM runtime_events WHERE action = 'source.create'");
        Assert.assertEquals("admin-1", audit.get("actor"));
        Assert.assertEquals("source:rss-test", audit.get("subject"));
        Assert.assertEquals("新建", audit.get("reason"));

        Instant staleVersion = created.getUpdatedAt();
        Map<String, Object> firstPatch = Map.of(
                "version", staleVersion.toString(), "reason", "改频率",
                "patch", Map.of("intervalMinutes", 60));
        var updated = sourceService.patch("rss-test", firstPatch, "admin-1", "req-patch-1");
        Assert.assertEquals(60, updated.getIntervalMinutes());
        Assert.assertNotEquals(staleVersion, updated.getUpdatedAt());

        try {
            sourceService.patch("rss-test", firstPatch, "admin-2", "req-patch-2");
            Assert.fail("stale version should conflict");
        } catch (HotspotException e) {
            Assert.assertEquals(HotspotErrorCode.VERSION_CONFLICT, e.getErrorCode());
        }
        long conflicts = jdbc.queryForObject(
                "SELECT COUNT(*) FROM runtime_events WHERE event_kind = 'audit' AND action = 'source.update'", Long.class);
        Assert.assertEquals(1L, conflicts);

        Map<String, Object> forbiddenDelete = Map.of("reason", "清理");
        jdbc.update("""
                INSERT INTO hotspot_article (id, source_id, identity_key, url, title, media,
                    discovered_at, timeline_at)
                VALUES (?,?,?,?,?,?,NOW(3),NOW(3))
                """, "a1", "rss-test", "k1", "https://example.com/a", "标题", "[]");
        try {
            sourceService.delete("rss-test", forbiddenDelete, "admin-1", "req-del");
            Assert.fail("source with history must not be deleted");
        } catch (HotspotException e) {
            Assert.assertEquals(HotspotErrorCode.CONFLICT, e.getErrorCode());
        }
    }
}
