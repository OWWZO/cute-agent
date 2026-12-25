package org.wwz.ai.test.domain;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;
import org.mockito.Mockito;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.wwz.ai.domain.agent.ledger.ExecutionLedgerRunSupport;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerWriteRepository;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;
import org.wwz.ai.domain.agent.ledger.impl.AgentExecutionRecorderImpl;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunStartRecord;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.LlmInvocationStartRecord;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationBatchStartRecord;
import org.wwz.ai.domain.agent.ledger.tooloutput.ToolOutputWriter;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.command.AgentExecutionCommand;
import org.wwz.ai.infrastructure.adapter.repository.ExecutionLedgerWriteRepository;
import org.wwz.ai.infrastructure.adapter.repository.ExecutionLedgerReadRepository;
import org.wwz.ai.infrastructure.dao.cute.IArtifactLedgerDao;
import org.wwz.ai.infrastructure.dao.cute.IDialogueRunLedgerDao;
import org.wwz.ai.infrastructure.dao.cute.IDialogueSessionLedgerDao;
import org.wwz.ai.infrastructure.dao.cute.ILlmInvocationLedgerDao;
import org.wwz.ai.infrastructure.dao.cute.IToolInvocationLedgerDao;
import org.wwz.ai.infrastructure.dao.cute.IWorkingMemoryCompactionReadDao;
import org.wwz.ai.infrastructure.dao.cute.ILtmForkExecutionReadDao;
import org.wwz.ai.infrastructure.dao.cute.IWorkingMemoryConversationReadDao;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 真实 MySQL + Connector/J 下的 run 身份幂等回归。
 *
 * <p>覆盖历史 bug 的驱动语义：同一 requestId 的创建不能依赖
 * {@code ON DUPLICATE KEY UPDATE} 受影响行数，而应先查询复用；重复调用不能重复累加
 * {@code session.run_count}。所有写入在同一事务内回滚，不污染开发库。</p>
 *
 * <p>本机没有可用 MySQL 时自动跳过；有 MySQL 时本测试会真实执行。</p>
 */
public class AgentExecutionRunIdentityMySqlIntegrationTest {

    @Test
    public void prebuiltRunIsBoundAndDuplicateCreateIsIdempotent() throws Exception {
        String url = System.getProperty(
                "cute.mysql.test.url",
                System.getenv().getOrDefault(
                        "CUTE_MYSQL_TEST_URL",
                        "jdbc:mysql://127.0.0.1:3306/ai-agent-station"
                                + "?useSSL=false&allowPublicKeyRetrieval=true"
                                + "&serverTimezone=Asia/Shanghai&characterEncoding=utf8"));
        String user = System.getProperty(
                "cute.mysql.test.user",
                System.getenv().getOrDefault("CUTE_MYSQL_TEST_USER", "root"));
        String password = System.getProperty(
                "cute.mysql.test.password",
                System.getenv().getOrDefault("CUTE_MYSQL_TEST_PASSWORD", "123456"));
        Assume.assumeTrue("MySQL 不可用，跳过真实数据库集成测试", mysqlAvailable(url, user, password));
        Assume.assumeTrue(
                "MySQL 账本 schema 未升级，请先执行 db/migrations/20261216_tool_model_content_reset.sql",
                ledgerSchemaReady(url, user, password));

        DriverManagerDataSource dataSource = new DriverManagerDataSource(url, user, password);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        SqlSessionFactory factory = mapperFactory(dataSource);
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String sessionId = "test-run-identity-" + suffix;
        String requestId = "test-run-identity-req-" + suffix;
        String failedRequestId = "test-run-identity-fail-" + suffix;
        LocalDateTime now = LocalDateTime.now().withNano(0);

        try (SqlSession session = factory.openSession(false)) {
            try {
                IDialogueRunLedgerDao runDao = session.getMapper(IDialogueRunLedgerDao.class);
                IDialogueSessionLedgerDao sessionDao = session.getMapper(IDialogueSessionLedgerDao.class);
                ILlmInvocationLedgerDao llmDao = session.getMapper(ILlmInvocationLedgerDao.class);
                IToolInvocationLedgerDao toolDao = session.getMapper(IToolInvocationLedgerDao.class);
                IArtifactLedgerDao artifactDao = session.getMapper(IArtifactLedgerDao.class);
                IExecutionLedgerWriteRepository writeRepository =
                        new ExecutionLedgerWriteRepository(runDao, sessionDao, llmDao, toolDao, artifactDao);
                IExecutionLedgerReadRepository readRepository = new ExecutionLedgerReadRepository(
                        runDao, sessionDao, llmDao, toolDao, artifactDao,
                        Mockito.mock(IWorkingMemoryCompactionReadDao.class),
                        Mockito.mock(ILtmForkExecutionReadDao.class),
                        Mockito.mock(IWorkingMemoryConversationReadDao.class));
                AgentExecutionRecorderImpl recorder = new AgentExecutionRecorderImpl(
                        readRepository, writeRepository, Mockito.mock(ToolOutputWriter.class));

                Long acceptedRunId = recorder.createRun(DialogueRunStartRecord.builder()
                        .runUid(requestId)
                        .requestId(requestId)
                        .turnId(requestId)
                        .sessionId(sessionId)
                        .userId("user-test")
                        .entryAgent(ExecutionLedgerConstants.ENTRY_AGENT_REACT)
                        .queryText("验证真实 MySQL 幂等")
                        .startedAt(now)
                        .build());
                Assert.assertNotNull("准入必须拿到真实非空 runId", acceptedRunId);

                AgentContext context = AgentContext.builder()
                        .requestId(requestId)
                        .sessionId(sessionId)
                        .userId("user-test")
                        .executionRecorder(recorder)
                        .build();
                AgentExecutionCommand command = AgentExecutionCommand.builder()
                        .requestId(requestId)
                        .sessionId(sessionId)
                        .userId("user-test")
                        .ledgerRunId(acceptedRunId)
                        .build();
                ExecutionLedgerRunSupport.initializeRun(
                        recorder, context, command, ExecutionLedgerConstants.ENTRY_AGENT_REACT);

                Assert.assertEquals(acceptedRunId, context.getAgentRunState().getRunId());
                Assert.assertTrue(context.hasActiveLedgerRun());
                assertRunAndCount(jdbc, sessionId, 1, 1);

                Long duplicateRunId = recorder.createRun(DialogueRunStartRecord.builder()
                        .runUid(requestId)
                        .requestId(requestId)
                        .turnId(requestId)
                        .sessionId(sessionId)
                        .userId("user-test")
                        .entryAgent(ExecutionLedgerConstants.ENTRY_AGENT_REACT)
                        .queryText("验证真实 MySQL 幂等")
                        .startedAt(now)
                        .build());
                Assert.assertEquals("重复 createRun 必须复用同一个 runId", acceptedRunId, duplicateRunId);
                assertRunAndCount(jdbc, sessionId, 1, 1);

                context.markExecutionPosition("react", 1);
                Long llmInvocationId = recorder.createLlmInvocation(LlmInvocationStartRecord.builder()
                        .runId(acceptedRunId)
                        .requestId(requestId)
                        .invocationSeq(context.getAgentRunState().nextInvocationSeq())
                        .agentName("react")
                        .stepNo(1)
                        .callKind(ExecutionLedgerConstants.CALL_KIND_ASK_TOOL)
                        .streaming(false)
                        .modelName("test-model")
                        .startedAt(now.plusSeconds(1))
                        .build());
                Assert.assertNotNull("主 run 必须能挂载 LLM 调用", llmInvocationId);

                Map<String, Long> toolIds = recorder.createToolInvocations(
                        ToolInvocationBatchStartRecord.builder()
                                .runId(acceptedRunId)
                                .requestId(requestId)
                                .llmInvocationId(llmInvocationId)
                                .agentName("react")
                                .stepNo(1)
                                .items(List.of(ToolInvocationBatchStartRecord.Item.builder()
                                        .toolCallId("call-" + suffix)
                                        .dispatchIndex(1)
                                        .toolName("bash")
                                        .toolProvider(ExecutionLedgerConstants.TOOL_PROVIDER_LOCAL)
                                        .inputJson("{\"command\":\"echo ok\"}")
                                        .startedAt(now.plusSeconds(2))
                                        .build()))
                                .build());
                Assert.assertEquals(1, toolIds.size());

                recorder.finishRun(DialogueRunFinishRecord.builder()
                        .runId(acceptedRunId)
                        .requestId(requestId)
                        .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                        .finalSummaryText("主轮完成")
                        .finishedAt(now.plusSeconds(3))
                        .build());
                DialogueRun finished = session.getMapper(IDialogueRunLedgerDao.class)
                        .queryByRequestId(requestId);
                Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_SUCCESS), finished.getStatus());
                Assert.assertEquals(Integer.valueOf(1), finished.getLlmCallCount());
                Assert.assertEquals(Integer.valueOf(1), finished.getToolCallCount());
                Assert.assertNotNull(finished.getFinishedAt());
                Assert.assertEquals(Integer.valueOf(1), jdbc.queryForObject(
                        "SELECT run_count FROM ai_agent_dialogue_session WHERE session_id = ?",
                        Integer.class, sessionId));

                Long failedRunId = recorder.createRun(DialogueRunStartRecord.builder()
                        .runUid(failedRequestId)
                        .requestId(failedRequestId)
                        .turnId(failedRequestId)
                        .sessionId(sessionId)
                        .userId("user-test")
                        .entryAgent(ExecutionLedgerConstants.ENTRY_AGENT_REACT)
                        .queryText("验证派发前失败收口")
                        .startedAt(now.plusSeconds(4))
                        .build());
                Assert.assertNotNull(failedRunId);
                ExecutionLedgerRunSupport.finishRun(
                        recorder,
                        failedRunId,
                        failedRequestId,
                        ExecutionLedgerConstants.STATUS_FAILED,
                        null,
                        "RUN_DISPATCH_FAILED",
                        "dispatch failed before context");
                DialogueRun failed = session.getMapper(IDialogueRunLedgerDao.class)
                        .queryByRequestId(failedRequestId);
                Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_FAILED), failed.getStatus());
                Assert.assertEquals("RUN_DISPATCH_FAILED", failed.getErrorCode());
                Assert.assertNotNull(failed.getFinishedAt());
                Assert.assertEquals(Integer.valueOf(2), jdbc.queryForObject(
                        "SELECT run_count FROM ai_agent_dialogue_session WHERE session_id = ?",
                        Integer.class, sessionId));
            } finally {
                session.rollback(true);
            }
        }
    }

    private static void assertRunAndCount(JdbcTemplate jdbc,
                                          String sessionId,
                                          int expectedRuns,
                                          int expectedSessionRunCount) {
        Assert.assertEquals(Integer.valueOf(expectedRuns), jdbc.queryForObject(
                "SELECT COUNT(*) FROM ai_agent_dialogue_run WHERE session_id = ? AND deleted = 0",
                Integer.class, sessionId));
        Assert.assertEquals(Integer.valueOf(expectedSessionRunCount), jdbc.queryForObject(
                "SELECT run_count FROM ai_agent_dialogue_session WHERE session_id = ? AND deleted = 0",
                Integer.class, sessionId));
    }

    private static boolean mysqlAvailable(String url, String user, String password) {
        DriverManager.setLoginTimeout(2);
        try (Connection ignored = DriverManager.getConnection(url, user, password)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean ledgerSchemaReady(String url, String user, String password) {
        try (Connection connection = DriverManager.getConnection(url, user, password);
             ResultSet columns = connection.getMetaData()
                     .getColumns(connection.getCatalog(), null, "ai_agent_tool_invocation", "model_content_json")) {
            return columns.next();
        } catch (Exception e) {
            return false;
        }
    }

    private static SqlSessionFactory mapperFactory(DataSource dataSource) throws Exception {
        MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        factoryBean.setMapperLocations(new PathMatchingResourcePatternResolver()
                .getResources("classpath:/mybatis/mapper/*_ledger_mapper.xml"));
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        factoryBean.setConfiguration(configuration);
        return factoryBean.getObject();
    }
}
