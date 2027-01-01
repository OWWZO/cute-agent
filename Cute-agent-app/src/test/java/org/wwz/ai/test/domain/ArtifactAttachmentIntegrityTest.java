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
import org.wwz.ai.domain.agent.ledger.entity.ArtifactRecord;
import org.wwz.ai.infrastructure.dao.cute.IArtifactLedgerDao;

import java.io.InputStream;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

/**
 * spec 034 第 5 批：产物登记进 runtime_resources 后，
 * runtime_message_attachments 引用完整（resource 对得上、顺序稳定）。
 */
public class ArtifactAttachmentIntegrityTest {

    private IArtifactLedgerDao dao;

    @Before
    public void setUp() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:artifact-" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE runtime_work_items ("
                    + "legacy_id BIGINT PRIMARY KEY, work_class VARCHAR(32),"
                    + "owner_user_id VARCHAR(64))");
            statement.execute("INSERT INTO runtime_work_items VALUES (7, 'run', 'u1')");
            statement.execute("CREATE TABLE runtime_resources ("
                    + "legacy_id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "resource_id CHAR(36) NOT NULL,"
                    + "owner_user_id VARCHAR(64), purpose VARCHAR(32) NOT NULL,"
                    + "session_id VARCHAR(128), home_path VARCHAR(1024),"
                    + "storage_key VARCHAR(512), file_name VARCHAR(512),"
                    + "mime_type VARCHAR(128), byte_len BIGINT, sha256 VARCHAR(128),"
                    + "status VARCHAR(32) NOT NULL, metadata_json JSON,"
                    + "run_id BIGINT, request_id VARCHAR(128),"
                    + "tool_invocation_id BIGINT, tool_call_id VARCHAR(128),"
                    + "artifact_role VARCHAR(16), visibility VARCHAR(16),"
                    + "source_type VARCHAR(32), source_name VARCHAR(128),"
                    + "download_url VARCHAR(1024), preview_url VARCHAR(1024),"
                    + "deleted TINYINT NOT NULL DEFAULT 0,"
                    + "created_at DATETIME(3) NOT NULL, updated_at DATETIME(3) NOT NULL)");
            statement.execute("CREATE TABLE runtime_message_attachments ("
                    + "attachment_id CHAR(36) PRIMARY KEY,"
                    + "owner_user_id VARCHAR(64), message_id VARCHAR(128) NOT NULL,"
                    + "resource_id CHAR(36) NOT NULL, resource_legacy_id BIGINT,"
                    + "ordinal BIGINT NOT NULL, attachment_kind VARCHAR(32) NOT NULL,"
                    + "request_id VARCHAR(128), run_id BIGINT,"
                    + "created_at DATETIME(3) NOT NULL,"
                    + "UNIQUE KEY uk_attachments_message_ordinal (message_id, ordinal))");
        }
        Configuration configuration = new Configuration(new Environment(
                "test", new JdbcTransactionFactory(), dataSource));
        try (InputStream input = getClass().getClassLoader()
                .getResourceAsStream("mybatis/mapper/artifact_ledger_mapper.xml")) {
            assertNotNull("artifact_ledger_mapper.xml 应在 classpath", input);
            new XMLMapperBuilder(input, configuration,
                    "mybatis/mapper/artifact_ledger_mapper.xml",
                    configuration.getSqlFragments()).parse();
        }
        SqlSessionFactory factory = new SqlSessionFactoryBuilder().build(configuration);
        SqlSession session = factory.openSession(true);
        dao = session.getMapper(IArtifactLedgerDao.class);
    }

    @Test
    public void batchInsertThenAttachmentReferencesResolve() {
        ArtifactRecord record = ArtifactRecord.builder()
                .runId(7L)
                .requestId("req-1")
                .toolInvocationId(11L)
                .toolCallId("call-1")
                .artifactRole("output")
                .visibility("visible")
                .sourceType("tool_output")
                .sourceName("shell")
                .fileName("report.md")
                .storageKey("workspace/report.md")
                .mimeType("text/markdown")
                .fileSize(123L)
                .fileHash("abc")
                .build();

        dao.batchInsertArtifacts(List.of(record));
        assertNotNull("legacy_id 应回填到 ArtifactRecord.id", record.getId());

        dao.insertAttachmentForArtifact(record);
        // 幂等：重复登记不产生第二条引用
        dao.insertAttachmentForArtifact(record);

        List<Map<String, Object>> attachments = dao.queryAttachmentsByRequestId("req-1");
        assertEquals(1, attachments.size());
        // H2 会把未加引号的别名小写化，键名按小写归一后断言
        Map<String, Object> attachment = new java.util.HashMap<>();
        attachments.get(0).forEach((k, v) -> attachment.put(k.toLowerCase(), v));
        assertEquals("req-1", String.valueOf(attachment.get("messageid")));
        assertEquals(record.getId().longValue(),
                ((Number) attachment.get("resourcelegacyid")).longValue());
        assertNotNull(attachment.get("resourceid"));

        List<ArtifactRecord> byRun = dao.queryByRunId(7L);
        assertEquals(1, byRun.size());
        assertEquals("report.md", byRun.get(0).getFileName());
        assertEquals(Long.valueOf(123L), byRun.get(0).getFileSize());
    }
}
