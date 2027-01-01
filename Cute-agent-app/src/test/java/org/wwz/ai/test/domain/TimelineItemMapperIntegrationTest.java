package org.wwz.ai.test.domain;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Before;
import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.timeline.TimelineItem;
import org.wwz.ai.infrastructure.adapter.repository.TimelineItemRepository;
import org.wwz.ai.infrastructure.dao.cute.ITimelineItemDao;

import java.io.InputStream;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * spec 034 第 5 批：timeline 目录改 runtime_events 事件追加 + 投影折叠，
 * 旧目录表已删除。本测试在 H2（MySQL 模式）上走真实 mapper 与仓储。
 */
public class TimelineItemMapperIntegrationTest {

    private TimelineItemRepository repository;
    private SqlSession session;

    @Before
    public void setUp() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:timeline-" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE sessions ("
                    + "session_id VARCHAR(128) PRIMARY KEY, owner_user_id VARCHAR(64))");
            statement.execute("INSERT INTO sessions VALUES ('s1', 'u1')");
            statement.execute("CREATE TABLE runtime_events ("
                    + "event_seq BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "event_id CHAR(36) NOT NULL,"
                    + "owner_user_id VARCHAR(64),"
                    + "event_kind VARCHAR(32) NOT NULL,"
                    + "event_name VARCHAR(128) NOT NULL,"
                    + "visibility VARCHAR(32) NOT NULL,"
                    + "session_id VARCHAR(128),"
                    + "request_id VARCHAR(128),"
                    + "root_request_id VARCHAR(128),"
                    + "source VARCHAR(32) NOT NULL,"
                    + "idempotency_key VARCHAR(128),"
                    // H2 的 JSON 列经 JDBC setString 会存成 JSON 字符串而非对象，
                    // 与 MySQL 解析入参的语义不同；测试用 VARCHAR 承载同一文本。
                    + "payload_json VARCHAR(8192),"
                    + "created_at DATETIME(3) NOT NULL,"
                    + "UNIQUE KEY uk_events_owner_idempotency (owner_user_id, idempotency_key))");
        }
        Configuration configuration = new Configuration(new Environment(
                "test", new JdbcTransactionFactory(), dataSource));
        try (InputStream input = getClass().getClassLoader()
                .getResourceAsStream("mybatis/mapper/timeline_item_mapper.xml")) {
            assertNotNull("timeline_item_mapper.xml 应在 classpath", input);
            new XMLMapperBuilder(input, configuration,
                    "mybatis/mapper/timeline_item_mapper.xml",
                    configuration.getSqlFragments()).parse();
        }
        SqlSessionFactory factory = new SqlSessionFactoryBuilder().build(configuration);
        session = factory.openSession(true);
        repository = new TimelineItemRepository(session.getMapper(ITimelineItemDao.class));
    }

    private static TimelineItem item(String itemId, String phase, String status, long orderKey) {
        return TimelineItem.builder()
                .sessionId("s1")
                .runId("r1")
                .itemId(itemId)
                .kind("TOOL_CALL")
                .phase(phase)
                .status(status)
                .orderKey(orderKey)
                .subOrder(0)
                .sourceType("TOOL")
                .toolInvocationId(42L)
                .deleted(0)
                .build();
    }

    @Test
    public void upsertAppendsEventsAndFoldRebuilds() {
        repository.upsert(item("tool:a", "INTERMEDIATE", "RUNNING", 10));
        repository.upsert(item("tool:a", "SUMMARY", "COMPLETED", 10));
        // 终态粘性：迟到的 RUNNING 不能覆盖 COMPLETED，orderKey 首次非零不变
        repository.upsert(item("tool:a", "INTERMEDIATE", "RUNNING", 99));

        TimelineItem folded = repository.queryBySessionAndItemId("s1", "tool:a");
        assertNotNull(folded);
        assertEquals("COMPLETED", folded.getStatus());
        assertEquals(Long.valueOf(10L), folded.getOrderKey());
        assertEquals(Long.valueOf(42L), folded.getToolInvocationId());

        List<TimelineItem> byRun = repository.queryByRunIds(List.of("r1"));
        assertEquals(1, byRun.size());
        assertTrue(repository.maxEventSeq("s1") > 0);
    }

    @Test
    public void duplicateWriteIsIdempotent() {
        repository.upsert(item("tool:a", "INTERMEDIATE", "RUNNING", 10));
        long seqAfterFirst = repository.maxEventSeq("s1");
        repository.upsert(item("tool:a", "INTERMEDIATE", "RUNNING", 10));

        assertEquals(seqAfterFirst, repository.maxEventSeq("s1"));
        assertEquals(1, repository.queryByRunIds(List.of("r1")).size());
    }

    @Test
    public void unknownItemReturnsNull() {
        assertNull(repository.queryBySessionAndItemId("s1", "tool:missing"));
    }
}
