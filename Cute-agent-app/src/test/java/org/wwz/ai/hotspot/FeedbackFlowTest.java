package org.wwz.ai.hotspot;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.DockerClientFactory;
import org.wwz.ai.application.hotspot.admin.HotspotAdminFeedbackService;
import org.wwz.ai.application.hotspot.admin.HotspotAuditService;
import org.wwz.ai.application.hotspot.feedback.HotspotFeedbackService;
import org.wwz.ai.domain.hotspot.feedback.port.HotspotFeedbackRepository;
import org.wwz.ai.infrastructure.hotspot.admin.HotspotAdminRepositoryAdapter;
import org.wwz.ai.infrastructure.hotspot.dao.admin.HotspotAuditLogMapper;
import org.wwz.ai.infrastructure.hotspot.dao.admin.HotspotSettingMapper;
import org.wwz.ai.infrastructure.hotspot.feedback.HotspotFeedbackRepositoryAdapter;
import org.wwz.ai.trigger.http.hotspot.feedback.HotspotFeedbackController;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import javax.imageio.ImageIO;
import javax.sql.DataSource;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * T149：匿名反馈提交、幂等重试、限流封禁、后台处理和审计。
 */
public class FeedbackFlowTest extends HotspotMySqlTestSupport {

    private static DataSource dataSource;
    private static JdbcTemplate jdbc;
    private static AnnotationConfigApplicationContext context;
    private static MockMvc mockMvc;
    private static HotspotAdminFeedbackService adminFeedbackService;
    private static Path mediaDir;

    @BeforeClass
    public static void startContext() throws Exception {
        Assume.assumeTrue("Docker is required for MySQL 8.4 integration tests",
                DockerClientFactory.instance().isDockerAvailable());
        MYSQL.start();
        dataSource = newDataSource();
        applyMigrations(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        mediaDir = Files.createTempDirectory("hotspot-feedback-media");

        context = new AnnotationConfigApplicationContext(FeedbackConfig.class);
        mockMvc = MockMvcBuilders.standaloneSetup(
                context.getBean(HotspotFeedbackController.class)).build();
        adminFeedbackService = context.getBean(HotspotAdminFeedbackService.class);
    }

    @AfterClass
    public static void stopContext() {
        if (context != null) {
            context.close();
        }
        if (MYSQL.isRunning()) {
            MYSQL.stop();
        }
    }

    @Before
    public void cleanTables() {
        for (String table : List.of("feed_interactions", "feed_interaction_restrictions",
                "runtime_work_items", "runtime_events")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    @Test
    public void anonymousSubmitStoresHashedSourceAndDecodableScreenshot() throws Exception {
        byte[] png = png();
        MvcResult result = mockMvc.perform(MockMvcRequestBuilders.multipart("/api/hotspot/site/feedback")
                        .param("content", "首页加载有点慢，希望优化。")
                        .param("email", "reader@example.com")
                        .param("pageUrl", "/hotspot/all?q=OpenAI")
                        .file(new MockMultipartFile("screenshot", "shot.png", "image/png", png))
                        .header("X-Forwarded-For", "203.0.113.10")
                        .header(HttpHeaders.USER_AGENT, "Mozilla/5.0 (Windows NT 10.0) Chrome/120 Safari/537.36"))
                .andReturn();

        Assert.assertEquals(201, result.getResponse().getStatus());
        Assert.assertEquals("no-store", result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL));
        Map<?, ?> body = new ObjectMapper().readValue(
                result.getResponse().getContentAsByteArray(), Map.class);
        long id = ((Number) body.get("id")).longValue();

        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM feed_interactions WHERE id = ?", id);
        Assert.assertEquals("首页加载有点慢，希望优化。", row.get("content"));
        Assert.assertEquals("other", row.get("kind"));
        Assert.assertEquals("new", row.get("status"));
        Assert.assertEquals("/hotspot/all", row.get("surface_id"));
        String sourceHash = String.valueOf(row.get("source_hash"));
        Assert.assertEquals(24, sourceHash.length());
        Assert.assertFalse(sourceHash.contains("203.0.113.10"));
        String screenshotKey = String.valueOf(row.get("screenshot_key"));
        Assert.assertTrue(Files.isRegularFile(mediaDir.resolve("feedback").resolve(screenshotKey)));
    }

    @Test
    public void retryWithSameContentReturnsSameIdAndOneRow() throws Exception {
        MvcResult first = submit("同一条反馈内容", "198.51.100.7");
        MvcResult second = submit("同一条反馈内容", "198.51.100.7");
        long firstId = idOf(first);
        long secondId = idOf(second);

        Assert.assertEquals(firstId, secondId);
        Assert.assertEquals(Integer.valueOf(1), jdbc.queryForObject(
                "SELECT COUNT(*) FROM feed_interactions WHERE source_hash IS NOT NULL", Integer.class));
        Assert.assertEquals(Integer.valueOf(2), jdbc.queryForObject(
                "SELECT COUNT(*) FROM runtime_work_items WHERE work_class = 'feedback_submission'",
                Integer.class));
    }

    @Test
    public void fourthDistinctSubmissionTriggersRateLimitAndAutoBan() throws Exception {
        String ip = "198.51.100.20";
        for (int i = 0; i < 3; i++) {
            Assert.assertEquals(201, submit("不同的反馈内容 " + i, ip).getResponse().getStatus());
        }
        MvcResult limited = submit("第四条不同反馈", ip);
        Assert.assertEquals(429, limited.getResponse().getStatus());
        Assert.assertEquals("3600", limited.getResponse().getHeader(HttpHeaders.RETRY_AFTER));
        Assert.assertTrue(limited.getResponse().getContentAsString(StandardCharsets.UTF_8)
                .contains("\"code\":\"rate_limited\""));
        Assert.assertEquals(Integer.valueOf(1), jdbc.queryForObject(
                "SELECT COUNT(*) FROM feed_interaction_restrictions WHERE restriction_kind = 'feedback_ban' AND created_by = 'feedback-auto'",
                Integer.class));

        MvcResult banned = submit("封禁后再次提交", ip);
        Assert.assertEquals(429, banned.getResponse().getStatus());
        Assert.assertNotNull(banned.getResponse().getHeader(HttpHeaders.RETRY_AFTER));
    }

    @Test
    public void permanentBanReturnsForbiddenAndAdminTriageIsAudited() throws Exception {
        MvcResult first = submit("需要人工核对的内容", "198.51.100.30");
        Assert.assertEquals(201, first.getResponse().getStatus());
        long id = idOf(first);
        String sourceHash = jdbc.queryForObject(
                "SELECT source_hash FROM feed_interactions WHERE id = ?", String.class, id);

        Map<String, Object> banBody = new LinkedHashMap<>();
        banBody.put("sourceHash", sourceHash);
        banBody.put("reason", "确认灌水");
        adminFeedbackService.createBan(banBody, "admin", "req-ban");

        MvcResult blocked = submit("永久封禁后的提交", "198.51.100.30");
        Assert.assertEquals(403, blocked.getResponse().getStatus());
        Assert.assertTrue(blocked.getResponse().getContentAsString(StandardCharsets.UTF_8)
                .contains("\"code\":\"forbidden\""));

        adminFeedbackService.deleteBan(sourceHash, "admin", "req-unban");

        Map<String, Object> list = adminFeedbackService.list(Map.of("status", "new"));
        Assert.assertEquals(1L, ((Number) list.get("total")).longValue());
        Map<String, Object> feedback = jdbc.queryForMap(
                "SELECT id, updated_at FROM feed_interactions WHERE id = ?", id);
        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("status", "resolved");
        patch.put("note", "已确认并修复");
        patch.put("reason", "处理完成");
        patch.put("version", String.valueOf(instantOf(feedback.get("updated_at"))));
        adminFeedbackService.patch(id, patch, "admin", "req-patch");

        Assert.assertEquals("resolved", jdbc.queryForObject(
                "SELECT status FROM feed_interactions WHERE id = ?", String.class, id));
        Assert.assertEquals(Integer.valueOf(1), jdbc.queryForObject(
                "SELECT COUNT(*) FROM runtime_events WHERE event_kind = 'audit' AND action = 'feedback.update' "
                        + "AND subject = ? AND actor = 'admin'", Integer.class, "feedback:" + id));

        Map<String, Object> deleteBody = new LinkedHashMap<>();
        deleteBody.put("reason", "无痕删除测试");
        adminFeedbackService.delete(id, deleteBody, "admin", "req-delete");
        Assert.assertEquals(Integer.valueOf(0), jdbc.queryForObject(
                "SELECT COUNT(*) FROM feed_interactions WHERE source_hash IS NOT NULL AND id = ?", Integer.class, id));
        Assert.assertEquals(Integer.valueOf(1), jdbc.queryForObject(
                "SELECT COUNT(*) FROM runtime_events WHERE event_kind = 'audit' AND action = 'feedback.delete' "
                        + "AND actor = 'admin'", Integer.class));
    }

    @Test
    public void invalidInputIsRejectedBeforePersisting() throws Exception {
        MvcResult shortContent = mockMvc.perform(
                        MockMvcRequestBuilders.multipart("/api/hotspot/site/feedback")
                                .param("content", "a"))
                .andReturn();
        Assert.assertEquals(400, shortContent.getResponse().getStatus());

        MvcResult badImage = mockMvc.perform(
                        MockMvcRequestBuilders.multipart("/api/hotspot/site/feedback")
                                .param("content", "截图损坏的反馈")
                                .file(new MockMultipartFile("screenshot", "fake.png", "image/png",
                                        "not-an-image".getBytes(StandardCharsets.UTF_8))))
                .andReturn();
        Assert.assertEquals(400, badImage.getResponse().getStatus());
        Assert.assertEquals(Integer.valueOf(0), jdbc.queryForObject(
                "SELECT COUNT(*) FROM feed_interactions WHERE source_hash IS NOT NULL", Integer.class));
    }

    private static MvcResult submit(String content, String ip) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.multipart("/api/hotspot/site/feedback")
                        .param("content", content)
                        .header("X-Forwarded-For", ip)
                        .header(HttpHeaders.USER_AGENT, "Mozilla/5.0 (Windows NT 10.0) Chrome/120 Safari/537.36"))
                .andReturn();
    }

    private static long idOf(MvcResult result) throws Exception {
        Map<?, ?> body = new ObjectMapper().readValue(
                result.getResponse().getContentAsByteArray(), Map.class);
        return ((Number) body.get("id")).longValue();
    }

    private static Instant instantOf(Object value) {
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof java.time.LocalDateTime time) {
            return time.toInstant(java.time.ZoneOffset.UTC);
        }
        throw new IllegalStateException("unexpected timestamp value: " + value);
    }

    private static byte[] png() throws Exception {
        BufferedImage image = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    @Configuration
    @EnableTransactionManagement
    static class FeedbackConfig {

        @Bean("hotspotDataSource")
        DataSource hotspotDataSource() {
            return dataSource;
        }

        @Bean("hotspotTransactionManager")
        PlatformTransactionManager hotspotTransactionManager(
                @Qualifier("hotspotDataSource") DataSource ds) {
            return new DataSourceTransactionManager(ds);
        }

        @Bean
        HotspotProperties hotspotProperties() {
            HotspotProperties properties = new HotspotProperties();
            properties.setSiteUrl("https://hotspot.example.com");
            properties.setFeedbackHashSecret("test-feedback-secret");
            properties.getMedia().setCacheDir(mediaDir.toString());
            return properties;
        }

        @Bean
        HotspotFeedbackRepository hotspotFeedbackRepository(
                @Qualifier("hotspotDataSource") DataSource ds) {
            return new HotspotFeedbackRepositoryAdapter(ds);
        }

        @Bean
        HotspotFeedbackService hotspotFeedbackService(HotspotFeedbackRepository repository,
                                                      HotspotProperties properties) {
            return new HotspotFeedbackService(repository, properties, null);
        }

        @Bean
        HotspotAdminRepositoryAdapter hotspotAdminRepositoryAdapter(
                @Qualifier("hotspotDataSource") DataSource ds) {
            SqlSessionTemplate session = newSqlSession(ds);
            return new HotspotAdminRepositoryAdapter(
                    session.getMapper(HotspotAuditLogMapper.class),
                    session.getMapper(HotspotSettingMapper.class), ds);
        }

        @Bean
        HotspotAuditService hotspotAuditService(HotspotAdminRepositoryAdapter admin) {
            return new HotspotAuditService(admin);
        }

        @Bean
        HotspotAdminFeedbackService hotspotAdminFeedbackService(
                HotspotAdminRepositoryAdapter admin, HotspotAuditService audit,
                HotspotProperties properties) {
            return new HotspotAdminFeedbackService(admin, audit, properties);
        }

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        HotspotFeedbackController hotspotFeedbackController(HotspotFeedbackService service,
                                                            ObjectMapper mapper) {
            return new HotspotFeedbackController(service, mapper);
        }
    }
}
