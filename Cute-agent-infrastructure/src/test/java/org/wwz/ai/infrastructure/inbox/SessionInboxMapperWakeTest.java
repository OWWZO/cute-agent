package org.wwz.ai.infrastructure.inbox;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.Assert;
import org.junit.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxItem;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPayloads;
import org.wwz.ai.infrastructure.dao.cute.ISessionInboxDao;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class SessionInboxMapperWakeTest {

    @Test
    public void consumedClaimAckMakesOneWakeDeliveryAndUnackedClaimReleases() throws Exception {
        DataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:session_inbox_wake;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        createSchema(jdbc);

        try (SqlSession session = mapperFactory(dataSource).openSession(true)) {
            MyBatisSessionInboxPersistence inbox =
                    new MyBatisSessionInboxPersistence(session.getMapper(ISessionInboxDao.class));
            SessionInboxItem delivered = inbox.offer(userItem("client-wake-delivered", "通知一"));
            SessionInboxItem unacked = inbox.offer(userItem("client-wake-unacked", "通知二"));

            List<SessionInboxItem> claimed = inbox.claimPending(
                    "sess-inbox", "run-wake", SessionInboxItem.KIND_USER_MESSAGE, 10);
            Assert.assertEquals(2, claimed.size());

            Assert.assertEquals(1, inbox.ackDelivered(
                    "sess-inbox", List.of(delivered.getId()), "run-wake"));
            Assert.assertEquals("DELIVERED", stateById(jdbc, delivered.getId()));
            Assert.assertNotNull(deliveredAtById(jdbc, delivered.getId()));

            Assert.assertEquals(1, inbox.releaseClaims(
                    "sess-inbox", "run-wake", List.of(unacked.getId())));
            Assert.assertEquals("PENDING", stateById(jdbc, unacked.getId()));
            Assert.assertFalse(inbox.hasDeliverableKind("sess-inbox", SessionInboxItem.KIND_USER_MESSAGE));
            Assert.assertTrue(inbox.nextDeliverableAtMs(
                    "sess-inbox", SessionInboxItem.KIND_USER_MESSAGE) > System.currentTimeMillis());
            jdbc.update("UPDATE agent_message_mailbox SET next_attempt_at_ms = 0 WHERE legacy_id = ?",
                    unacked.getId());
            Assert.assertTrue(inbox.hasDeliverableKind("sess-inbox", SessionInboxItem.KIND_USER_MESSAGE));
        }
    }

    @Test
    public void failedDeliveryIsCappedAndCanBeRetriedByUser() throws Exception {
        DataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:session_inbox_retry_cap;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        createSchema(jdbc);

        try (SqlSession session = mapperFactory(dataSource).openSession(true)) {
            MyBatisSessionInboxPersistence inbox =
                    new MyBatisSessionInboxPersistence(session.getMapper(ISessionInboxDao.class));
            SessionInboxItem item = inbox.offer(userItem("client-wake-retry-cap", "重试上限"));

            for (int attempt = 1; attempt <= SessionInboxItem.USER_MESSAGE_MAX_ATTEMPTS; attempt++) {
                jdbc.update("UPDATE agent_message_mailbox SET next_attempt_at_ms = 0 WHERE legacy_id = ?",
                        item.getId());
                Assert.assertEquals(1, inbox.claimPending(
                        "sess-inbox", "run-" + attempt,
                        SessionInboxItem.KIND_USER_MESSAGE, 10).size());
                Assert.assertEquals(1, inbox.releaseClaims(
                        "sess-inbox", "run-" + attempt, List.of(item.getId())));
            }

            Assert.assertEquals("FAILED", stateById(jdbc, item.getId()));
            Assert.assertFalse(inbox.hasDeliverableKind(
                    "sess-inbox", SessionInboxItem.KIND_USER_MESSAGE));
            Assert.assertTrue(inbox.retryFailed("sess-inbox", item.getId()));
            Assert.assertEquals("PENDING", stateById(jdbc, item.getId()));
            Assert.assertEquals(0, attemptCountById(jdbc, item.getId()));
        }
    }

    @Test
    public void expiredClaimCanBeClaimedByAnotherRun() throws Exception {
        DataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:session_inbox_expired;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        createSchema(jdbc);

        try (SqlSession session = mapperFactory(dataSource).openSession(true)) {
            MyBatisSessionInboxPersistence inbox =
                    new MyBatisSessionInboxPersistence(session.getMapper(ISessionInboxDao.class));
            SessionInboxItem item = inbox.offer(userItem("client-wake-expired", "过期通知"));
            Assert.assertEquals(1, inbox.claimPending(
                    "sess-inbox", "run-old", SessionInboxItem.KIND_USER_MESSAGE, 10).size());
            jdbc.update("UPDATE agent_message_mailbox SET lease_until_ms = 0 WHERE legacy_id = ?", item.getId());

            Assert.assertTrue(inbox.hasDeliverableKind("sess-inbox", SessionInboxItem.KIND_USER_MESSAGE));
            List<SessionInboxItem> reclaimed = inbox.claimPending(
                    "sess-inbox", "run-new", SessionInboxItem.KIND_USER_MESSAGE, 10);
            Assert.assertEquals(1, reclaimed.size());
            Assert.assertEquals("run-new", reclaimed.get(0).getClaimedByRunId());
        }
    }

    @Test
    public void resumeHeldMessageResetsAttemptBudgetAndBackoff() throws Exception {
        DataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:session_inbox_resume_held;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        createSchema(jdbc);

        try (SqlSession session = mapperFactory(dataSource).openSession(true)) {
            MyBatisSessionInboxPersistence inbox =
                    new MyBatisSessionInboxPersistence(session.getMapper(ISessionInboxDao.class));
            SessionInboxItem item = inbox.offer(userItem("client-resume-held", "停止后继续"));

            for (int attempt = 1; attempt <= SessionInboxItem.USER_MESSAGE_MAX_ATTEMPTS; attempt++) {
                jdbc.update("UPDATE agent_message_mailbox SET next_attempt_at_ms = 0 WHERE legacy_id = ?",
                        item.getId());
                Assert.assertEquals(1, inbox.claimPending(
                        "sess-inbox", "run-" + attempt,
                        SessionInboxItem.KIND_USER_MESSAGE, 10).size());
                if (attempt < SessionInboxItem.USER_MESSAGE_MAX_ATTEMPTS) {
                    Assert.assertEquals(1, inbox.releaseClaims(
                            "sess-inbox", "run-" + attempt, List.of(item.getId())));
                }
            }
            Assert.assertEquals("最后一次尝试中用户 Stop 应进入 HELD",
                    1, inbox.holdPendingUserMessages("sess-inbox"));
            Assert.assertEquals("HELD", stateById(jdbc, item.getId()));
            Assert.assertFalse(inbox.hasDeliverableKind(
                    "sess-inbox", SessionInboxItem.KIND_USER_MESSAGE));

            Assert.assertEquals(1, inbox.releaseHeldUserMessages("sess-inbox", "client-resume-held"));
            Assert.assertEquals("PENDING", stateById(jdbc, item.getId()));
            Assert.assertEquals("显式继续必须重置尝试预算", 0, attemptCountById(jdbc, item.getId()));
            Assert.assertNull("显式继续必须清掉旧退避",
                    jdbc.queryForObject(
                            "SELECT next_attempt_at_ms FROM agent_message_mailbox WHERE legacy_id = ?",
                            Object.class, item.getId()));
            Assert.assertTrue(inbox.hasDeliverableKind(
                    "sess-inbox", SessionInboxItem.KIND_USER_MESSAGE));

            List<SessionInboxItem> claimed = inbox.claimPending(
                    "sess-inbox", "run-resumed", SessionInboxItem.KIND_USER_MESSAGE, 10);
            Assert.assertEquals(1, claimed.size());
            Assert.assertEquals(1, attemptCountById(jdbc, item.getId()));
        }
    }

    private static SessionInboxItem userItem(String key, String text) {
        return SessionInboxItem.builder()
                .sessionId("sess-inbox")
                .kind(SessionInboxItem.KIND_USER_MESSAGE)
                .visibility(SessionInboxItem.VISIBILITY_ALL)
                .state(SessionInboxItem.STATE_PENDING)
                .idempotencyKey(key)
                .payloadJson(SessionInboxPayloads.userMessage(text))
                .build();
    }

    private static SqlSessionFactory mapperFactory(DataSource dataSource) throws Exception {
        MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        factoryBean.setMapperLocations(new FileSystemResource(mapperXml()));
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        factoryBean.setConfiguration(configuration);
        return factoryBean.getObject();
    }

    private static Path mapperXml() {
        Path current = Path.of("").toAbsolutePath().normalize();
        while (current != null) {
            if (Files.isRegularFile(current.resolve("pom.xml"))
                    && Files.isRegularFile(current.resolve("Cute-agent-case/pom.xml"))) {
                return current.resolve(
                        "Cute-agent-app/src/main/resources/mybatis/mapper/session_inbox_mapper.xml");
            }
            current = current.getParent();
        }
        throw new IllegalStateException("无法定位 Cute-agent 仓库根目录");
    }

    private static String stateById(JdbcTemplate jdbc, Long id) {
        return jdbc.queryForObject(
                "SELECT state FROM agent_message_mailbox WHERE legacy_id = ?", String.class, id);
    }

    private static Object deliveredAtById(JdbcTemplate jdbc, Long id) {
        return jdbc.queryForObject(
                "SELECT delivered_at_ms FROM agent_message_mailbox WHERE legacy_id = ?", Object.class, id);
    }

    private static int attemptCountById(JdbcTemplate jdbc, Long id) {
        return jdbc.queryForObject(
                "SELECT attempt_count FROM agent_message_mailbox WHERE legacy_id = ?", Integer.class, id);
    }

    private static void createSchema(JdbcTemplate jdbc) {
        // spec 034 第 10 批：inbox 已收编 agent_message_mailbox，测试 DDL 与生产表同构（列子集）。
        jdbc.execute("CREATE TABLE agent_message_mailbox ("
                + "legacy_id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                + "submission_id VARCHAR(36) NOT NULL,"
                + "session_id VARCHAR(128) NOT NULL,"
                + "agent_id VARCHAR(128),"
                + "accepted_ordinal BIGINT NOT NULL DEFAULT 0,"
                + "submission_kind VARCHAR(32) NOT NULL,"
                + "routing_scope VARCHAR(32) NOT NULL DEFAULT 'session',"
                + "state VARCHAR(32) NOT NULL DEFAULT 'PENDING',"
                + "idempotency_key VARCHAR(160) NOT NULL,"
                + "payload_json VARCHAR(2000),"
                + "source_run_id VARCHAR(128),"
                + "claimed_by_run_id VARCHAR(128),"
                + "lease_until_ms BIGINT,"
                + "attempt_count INT NOT NULL DEFAULT 0,"
                + "next_attempt_at_ms BIGINT,"
                + "last_attempt_at_ms BIGINT,"
                + "last_error_code VARCHAR(64),"
                + "last_error_msg VARCHAR(1024),"
                + "created_at_ms BIGINT,"
                + "delivered_at_ms BIGINT,"
                + "accepted_at TIMESTAMP,"
                + "create_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                + "update_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                + "deleted TINYINT NOT NULL DEFAULT 0,"
                + "UNIQUE KEY uk_mailbox_idempotency (session_id, idempotency_key, deleted)"
                + ")");
    }
}
