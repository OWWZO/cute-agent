package org.wwz.ai.infrastructure.memory.file;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.memory.file.MemoryIndexPort;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;

import java.util.List;
import java.util.Map;

/**
 * 034 审计修复集成测试（H2 MySQL 模式）：
 * 终态结算置位 is_final 后蒸馏能取到 assistant 结论；
 * forget 确认脱敏事件 payload / 工具输出（含 typed payload 与错误列）/
 * LLM 请求·响应 JSON、响应正文与错误列等副本面。reasoning 隔离表后置未纳入。
 */
public class JdbcMemoryIndexFinalForgetIntegrationTest {

    private JdbcTemplate jdbc;
    private JdbcMemoryIndexService service;

    @Before
    public void setUp() {
        SingleConnectionDataSource ds = new SingleConnectionDataSource(
                "jdbc:h2:mem:finalforget" + System.nanoTime()
                        + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa", "", true);
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE memory_metadata (metadata_key VARCHAR(255) PRIMARY KEY,"
                + " owner_user_id VARCHAR(64), metadata_value_json CLOB, updated_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE runtime_messages (message_id VARCHAR(64) PRIMARY KEY,"
                + " owner_user_id VARCHAR(64), session_id VARCHAR(128), request_id VARCHAR(128),"
                + " role VARCHAR(32), message_kind VARCHAR(32), body_text CLOB,"
                + " is_final INT DEFAULT 0, visibility VARCHAR(32), event_seq BIGINT,"
                + " created_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE runtime_search_documents (search_document_id VARCHAR(64) PRIMARY KEY,"
                + " owner_user_id VARCHAR(64), owner_type VARCHAR(32), owner_key VARCHAR(128),"
                + " session_id VARCHAR(128), message_id VARCHAR(128), claim_id VARCHAR(64),"
                + " kind VARCHAR(32), role VARCHAR(32), title_text VARCHAR(512),"
                + " search_text CLOB, content_hash VARCHAR(64), source_path VARCHAR(512),"
                + " line_start INT, line_end INT, updated_at TIMESTAMP,"
                + " UNIQUE(owner_type, owner_key))");
        jdbc.execute("CREATE TABLE agent_agents (agent_id VARCHAR(64), session_id VARCHAR(128),"
                + " owner_user_id VARCHAR(64))");
        jdbc.execute("CREATE TABLE agent_session_memory_capture_deadlines ("
                + " deadline_id VARCHAR(64) PRIMARY KEY, owner_user_id VARCHAR(64),"
                + " session_id VARCHAR(128), agent_id VARCHAR(128), capture_kind VARCHAR(32),"
                + " watermark_event_seq BIGINT, deadline_at TIMESTAMP, state VARCHAR(32),"
                + " last_work_id VARCHAR(128), updated_at TIMESTAMP,"
                + " UNIQUE(session_id, capture_kind))");
        jdbc.execute("CREATE TABLE sessions (session_id VARCHAR(128) PRIMARY KEY,"
                + " owner_user_id VARCHAR(64), session_kind VARCHAR(32))");
        jdbc.execute("CREATE TABLE memory_claims (claim_id VARCHAR(64) PRIMARY KEY,"
                + " owner_user_id VARCHAR(64), claim_text CLOB, source_path VARCHAR(512),"
                + " source_message_id VARCHAR(64))");
        jdbc.execute("CREATE TABLE memory_entries (entry_id VARCHAR(64) PRIMARY KEY,"
                + " owner_user_id VARCHAR(64), body_text CLOB, source_path VARCHAR(512))");
        jdbc.execute("CREATE TABLE agent_context_items (context_item_id VARCHAR(64) PRIMARY KEY,"
                + " owner_user_id VARCHAR(64), message_id VARCHAR(64))");
        jdbc.execute("CREATE TABLE runtime_outbox (outbox_id VARCHAR(64) PRIMARY KEY,"
                + " owner_user_id VARCHAR(64), state VARCHAR(32), payload CLOB)");
        jdbc.execute("CREATE TABLE memory_embeddings (owner_user_id VARCHAR(64),"
                + " claim_id VARCHAR(64), entry_id VARCHAR(64))");
        jdbc.execute("CREATE TABLE runtime_summaries (summary_id VARCHAR(64) PRIMARY KEY,"
                + " owner_user_id VARCHAR(64), summary_kind VARCHAR(32), source_key VARCHAR(255),"
                + " summary_text CLOB, status VARCHAR(32), created_at TIMESTAMP,"
                + " UNIQUE(owner_user_id, summary_kind, source_key))");
        jdbc.execute("CREATE TABLE runtime_events (event_id VARCHAR(64) PRIMARY KEY,"
                + " event_seq BIGINT AUTO_INCREMENT, owner_user_id VARCHAR(64),"
                + " event_kind VARCHAR(32), event_name VARCHAR(128), visibility VARCHAR(32),"
                + " session_id VARCHAR(128), agent_id VARCHAR(128), request_id VARCHAR(128),"
                + " source VARCHAR(32), payload_json CLOB, created_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE runtime_tool_outputs (tool_output_id VARCHAR(64) PRIMARY KEY,"
                + " owner_user_id VARCHAR(64), output_text CLOB, model_content_json CLOB,"
                + " error_text CLOB)");
        jdbc.execute("CREATE TABLE runtime_llm_calls (llm_call_uuid VARCHAR(64) PRIMARY KEY,"
                + " owner_user_id VARCHAR(64), response_text CLOB,"
                + " `request` CLOB, `response` CLOB, error_text CLOB, `error` CLOB)");
        jdbc.execute("CREATE TABLE runtime_tool_output_payloads (payload_id VARCHAR(64) PRIMARY KEY,"
                + " owner_user_id VARCHAR(64), payload_json CLOB, error_msg CLOB)");
        jdbc.execute("CREATE TABLE runtime_work_items (work_id VARCHAR(128) PRIMARY KEY,"
                + " owner_user_id VARCHAR(64), session_id VARCHAR(128), agent_id VARCHAR(128),"
                + " request_id VARCHAR(128), source VARCHAR(32), work_class VARCHAR(32),"
                + " state VARCHAR(32), phase VARCHAR(64), priority INT, preemptibility VARCHAR(32),"
                + " heartbeat_at TIMESTAMP, attempt_count INT, diagnostic_json CLOB,"
                + " created_at TIMESTAMP, updated_at TIMESTAMP, terminalized_at TIMESTAMP,"
                + " deleted INT)");
        service = new JdbcMemoryIndexService(jdbc, emptyProvider());
    }

    private static <T> ObjectProvider<T> emptyProvider() {
        return new ObjectProvider<>() {
            @Override public T getObject(Object... args) { return null; }
            @Override public T getIfAvailable() { return null; }
            @Override public T getIfUnique() { return null; }
            @Override public T getObject() { return null; }
        };
    }

    private static <T> ObjectProvider<T> providerOf(T value) {
        return new ObjectProvider<>() {
            @Override public T getObject(Object... args) { return value; }
            @Override public T getIfAvailable() { return value; }
            @Override public T getIfUnique() { return value; }
            @Override public T getObject() { return value; }
        };
    }

    @Test
    public void settlementMarksFinalAndDistillReadsAssistantConclusion() {
        jdbc.update("INSERT INTO runtime_messages VALUES "
                + "('m1','owner-1','sess-1','req-1','user','input','记住结论',0,'visible',1,NOW())");
        jdbc.update("INSERT INTO runtime_messages VALUES "
                + "('m2','owner-1','sess-1','req-1','assistant','intermediate','中间过程',0,'visible',2,NOW())");
        jdbc.update("INSERT INTO runtime_messages VALUES "
                + "('m3','owner-1','sess-1','req-1','assistant','intermediate','最终结论是采用方案甲',0,'visible',3,NOW())");

        service.indexRunMessages("owner-1", "sess-1", "req-1", "记住结论", "最终结论是采用方案甲");

        Map<String, Object> finalRow = jdbc.queryForMap(
                "SELECT is_final, message_kind FROM runtime_messages WHERE message_id = 'm3'");
        Assert.assertEquals(1, ((Number) finalRow.get("is_final")).intValue());
        Assert.assertEquals("final", finalRow.get("message_kind"));
        Assert.assertEquals(0, jdbc.queryForObject(
                "SELECT is_final FROM runtime_messages WHERE message_id = 'm2'", Integer.class).intValue());

        // 蒸馏到期处理：应取到用户输入 + 最终结论并落摘要
        jdbc.update("UPDATE agent_session_memory_capture_deadlines "
                + "SET deadline_at = DATEADD('MINUTE', -1, NOW())");
        MemoryDistillScheduler scheduler = new MemoryDistillScheduler(jdbc,
                emptyProvider(), providerOf((MemoryIndexPort) service),
                JdbcMemoryIndexFinalForgetIntegrationTest.<CuteRuntimeDependencies>emptyProvider());
        scheduler.distillDue(false);

        String summary = jdbc.queryForObject(
                "SELECT summary_text FROM runtime_summaries WHERE owner_user_id = 'owner-1'",
                String.class);
        Assert.assertTrue(summary, summary.contains("最终结论是采用方案甲"));
        Assert.assertFalse(summary, summary.contains("中间过程"));
    }

    @Test
    public void forgetConfirmRedactsEventToolAndLlmCopies() {
        jdbc.update("INSERT INTO runtime_events (event_id, owner_user_id, event_kind, event_name,"
                + " visibility, session_id, source, payload_json, created_at) VALUES "
                + "('e1','owner-1','message','assistant_final','visible','sess-1','system',"
                + " '{\"text\":\"秘密词在此\"}', NOW())");
        jdbc.update("INSERT INTO runtime_tool_outputs VALUES "
                + "('t1','owner-1','工具输出含秘密词','{\"x\":\"秘密词\"}',NULL)");
        jdbc.update("INSERT INTO runtime_llm_calls (llm_call_uuid, owner_user_id, response_text)"
                + " VALUES ('l1','owner-1','模型响应含秘密词')");
        jdbc.update("INSERT INTO runtime_messages VALUES "
                + "('m1','owner-1','sess-1','req-1','assistant','final','原文含秘密词',1,'visible',1,NOW())");

        Map<String, Object> plan = service.forgetPlan("owner-1", "秘密词");
        Assert.assertEquals(List.of("e1"), plan.get("event_payloads"));
        Assert.assertEquals(List.of("t1"), plan.get("tool_outputs"));
        Assert.assertEquals(List.of("l1"), plan.get("llm_responses"));

        Map<String, Object> report = service.forgetConfirm(
                "owner-1", String.valueOf(plan.get("plan_id")), "sess-1");
        Assert.assertEquals(1, report.get("event_payloads_redacted"));
        Assert.assertEquals(1, report.get("tool_outputs_redacted"));
        Assert.assertEquals(1, report.get("llm_responses_redacted"));

        String payload = jdbc.queryForObject(
                "SELECT CAST(payload_json AS VARCHAR) FROM runtime_events WHERE event_id = 'e1'",
                String.class);
        Assert.assertFalse(payload, payload.contains("秘密词"));
        Assert.assertNull(jdbc.queryForObject(
                "SELECT output_text FROM runtime_tool_outputs WHERE tool_output_id = 't1'",
                String.class));
        Assert.assertNull(jdbc.queryForObject(
                "SELECT response_text FROM runtime_llm_calls WHERE llm_call_uuid = 'l1'",
                String.class));
        Assert.assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM runtime_messages WHERE message_id = 'm1'",
                Integer.class).intValue());
    }

    @Test
    public void forgetConfirmRedactsRequestResponsePayloadAndToolSideColumns() {
        // 四面残留：仅 request JSON / 仅 response JSON / 仅 payload_json /
        // 仅 model_content_json 或 error_text 含被遗忘词，都须被计划命中并脱敏；
        // 他人同词行带 owner 条件排除、原样保留。
        jdbc.update("INSERT INTO runtime_llm_calls (llm_call_uuid, owner_user_id, response_text,"
                + " `request`, `response`, error_text) VALUES ('l-req','owner-1','干净响应',"
                + " '{\"messages\":[\"秘密词在请求里\"]}','{\"ok\":true}','含秘密词的错误')");
        jdbc.update("INSERT INTO runtime_llm_calls (llm_call_uuid, owner_user_id, response_text,"
                + " `request`, `response`) VALUES ('l-resp','owner-1','干净响应',"
                + " '{\"ok\":true}','{\"text\":\"秘密词在响应里\"}')");
        jdbc.update("INSERT INTO runtime_llm_calls (llm_call_uuid, owner_user_id, response_text,"
                + " `request`) VALUES ('l-other','owner-2','干净响应','{\"x\":\"秘密词\"}')");
        jdbc.update("INSERT INTO runtime_tool_outputs VALUES "
                + "('t-model','owner-1','干净输出','{\"x\":\"秘密词在模型内容里\"}',NULL)");
        jdbc.update("INSERT INTO runtime_tool_outputs VALUES "
                + "('t-err','owner-1','干净输出',NULL,'秘密词在错误里')");
        jdbc.update("INSERT INTO runtime_tool_outputs VALUES "
                + "('t-other','owner-2','含秘密词',NULL,NULL)");
        jdbc.update("INSERT INTO runtime_tool_output_payloads VALUES "
                + "('p1','owner-1','{\"data\":\"秘密词在载荷里\"}','含秘密词的错误')");
        jdbc.update("INSERT INTO runtime_tool_output_payloads VALUES "
                + "('p-other','owner-2','{\"data\":\"秘密词\"}',NULL)");

        Map<String, Object> plan = service.forgetPlan("owner-1", "秘密词");
        List<?> llmPlan = (List<?>) plan.get("llm_responses");
        Assert.assertEquals(2, llmPlan.size());
        Assert.assertTrue(llmPlan.contains("l-req") && llmPlan.contains("l-resp"));
        List<?> toolPlan = (List<?>) plan.get("tool_outputs");
        Assert.assertEquals(2, toolPlan.size());
        Assert.assertTrue(toolPlan.contains("t-model") && toolPlan.contains("t-err"));
        Assert.assertEquals(List.of("p1"), plan.get("tool_output_payloads"));

        Map<String, Object> report = service.forgetConfirm(
                "owner-1", String.valueOf(plan.get("plan_id")), "sess-1");
        Assert.assertEquals(2, report.get("llm_responses_redacted"));
        Assert.assertEquals(2, report.get("tool_outputs_redacted"));
        Assert.assertEquals(1, report.get("tool_output_payloads_redacted"));

        for (String id : List.of("l-req", "l-resp")) {
            Map<String, Object> row = jdbc.queryForMap(
                    "SELECT response_text, `request`, `response`, error_text"
                            + " FROM runtime_llm_calls WHERE llm_call_uuid = ?", id);
            Assert.assertNull(row.get("response_text"));
            Assert.assertNull(row.get("request"));
            Assert.assertNull(row.get("response"));
            Assert.assertNull(row.get("error_text"));
        }
        Assert.assertNull(jdbc.queryForObject(
                "SELECT model_content_json FROM runtime_tool_outputs WHERE tool_output_id = 't-model'",
                String.class));
        Assert.assertNull(jdbc.queryForObject(
                "SELECT error_text FROM runtime_tool_outputs WHERE tool_output_id = 't-err'",
                String.class));
        Map<String, Object> payloadRow = jdbc.queryForMap(
                "SELECT payload_json, error_msg FROM runtime_tool_output_payloads"
                        + " WHERE payload_id = 'p1'");
        Assert.assertNull(payloadRow.get("payload_json"));
        Assert.assertNull(payloadRow.get("error_msg"));

        // 他人行未被触碰
        Assert.assertTrue(jdbc.queryForObject(
                "SELECT `request` FROM runtime_llm_calls WHERE llm_call_uuid = 'l-other'",
                String.class).contains("秘密词"));
        Assert.assertTrue(jdbc.queryForObject(
                "SELECT output_text FROM runtime_tool_outputs WHERE tool_output_id = 't-other'",
                String.class).contains("秘密词"));
        Assert.assertTrue(jdbc.queryForObject(
                "SELECT payload_json FROM runtime_tool_output_payloads WHERE payload_id = 'p-other'",
                String.class).contains("秘密词"));
    }

    @Test
    public void forgetPlanMatchesErrorOnlyColumns() {
        // 仅错误列含被遗忘词（正文/JSON/载荷全干净）也须被计划命中并脱敏：
        // runtime_llm_calls.error_text、`error` 与
        // runtime_tool_output_payloads.error_msg；他人同词行原样保留。
        jdbc.update("INSERT INTO runtime_llm_calls (llm_call_uuid, owner_user_id, response_text,"
                + " `request`, `response`, error_text, `error`) VALUES"
                + " ('l-errtext','owner-1','干净响应','{\"ok\":true}','{\"ok\":true}',"
                + "'秘密词只在 error_text',NULL)");
        jdbc.update("INSERT INTO runtime_llm_calls (llm_call_uuid, owner_user_id, response_text,"
                + " `request`, `response`, error_text, `error`) VALUES"
                + " ('l-error','owner-1','干净响应','{\"ok\":true}','{\"ok\":true}',"
                + "NULL,'秘密词只在 error')");
        jdbc.update("INSERT INTO runtime_llm_calls (llm_call_uuid, owner_user_id, response_text,"
                + " error_text) VALUES ('l-err-other','owner-2','干净响应','秘密词')");
        jdbc.update("INSERT INTO runtime_tool_output_payloads VALUES"
                + " ('p-err','owner-1','{\"data\":\"干净载荷\"}','秘密词只在 error_msg')");
        jdbc.update("INSERT INTO runtime_tool_output_payloads VALUES"
                + " ('p-err-other','owner-2','{\"data\":\"干净载荷\"}','秘密词')");

        Map<String, Object> plan = service.forgetPlan("owner-1", "秘密词");
        List<?> llmPlan = (List<?>) plan.get("llm_responses");
        Assert.assertEquals(2, llmPlan.size());
        Assert.assertTrue(llmPlan.contains("l-errtext") && llmPlan.contains("l-error"));
        Assert.assertEquals(List.of("p-err"), plan.get("tool_output_payloads"));

        Map<String, Object> report = service.forgetConfirm(
                "owner-1", String.valueOf(plan.get("plan_id")), "sess-1");
        Assert.assertEquals(2, report.get("llm_responses_redacted"));
        Assert.assertEquals(1, report.get("tool_output_payloads_redacted"));

        Assert.assertNull(jdbc.queryForObject(
                "SELECT error_text FROM runtime_llm_calls WHERE llm_call_uuid = 'l-errtext'",
                String.class));
        Assert.assertNull(jdbc.queryForObject(
                "SELECT `error` FROM runtime_llm_calls WHERE llm_call_uuid = 'l-error'",
                String.class));
        Assert.assertNull(jdbc.queryForObject(
                "SELECT error_msg FROM runtime_tool_output_payloads WHERE payload_id = 'p-err'",
                String.class));

        // 他人行未被触碰
        Assert.assertTrue(jdbc.queryForObject(
                "SELECT error_text FROM runtime_llm_calls WHERE llm_call_uuid = 'l-err-other'",
                String.class).contains("秘密词"));
        Assert.assertTrue(jdbc.queryForObject(
                "SELECT error_msg FROM runtime_tool_output_payloads"
                        + " WHERE payload_id = 'p-err-other'",
                String.class).contains("秘密词"));
    }
}
