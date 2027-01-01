package org.wwz.ai.domain.agent.memory.file;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * spec 034 第 4 批 T049：ledger_sql 攻击集全拒 + owner/子树谓词强制注入。
 */
public class LedgerSqlValidatorTest {

    private LedgerSqlValidator.Rewritten ok(String sql) {
        return LedgerSqlValidator.rewrite(sql, "user-1", false, null, 50);
    }

    private void rejected(String sql) {
        assertThrows(sql, IllegalArgumentException.class, () -> ok(sql));
    }

    @Test
    public void simpleSelectGetsOwnerPredicate() {
        LedgerSqlValidator.Rewritten r = ok(
                "SELECT event_seq, event_name FROM v_ledger_events WHERE session_id = 's1' LIMIT 10");
        assertTrue(r.sql().contains("owner_user_id = ?"));
        assertEquals("user-1", r.params().get(0));
        assertEquals("s1", r.params().get(1));
        assertEquals(10, r.limit());
    }

    @Test
    public void joinAndAggregateAllowed() {
        LedgerSqlValidator.Rewritten r = ok(
                "SELECT c.tool_name, COUNT(*) AS n FROM v_ledger_tool_calls c "
                        + "JOIN v_ledger_tool_outputs o ON o.tool_call_id = c.tool_call_id "
                        + "GROUP BY c.tool_name ORDER BY c.tool_name");
        assertTrue(r.sql().contains("c.owner_user_id = ?"));
        assertTrue(r.sql().contains("o.owner_user_id = ?"));
    }

    @Test
    public void subAgentGetsSubtreePredicate() {
        LedgerSqlValidator.Rewritten r = LedgerSqlValidator.rewrite(
                "SELECT message_id FROM v_ledger_messages", "user-1", true, "agent-9", 50);
        assertTrue(r.sql().contains("agent_ancestors"));
        assertTrue(r.params().contains("agent-9"));
        assertThrows(IllegalArgumentException.class, () -> LedgerSqlValidator.rewrite(
                "SELECT message_id FROM v_ledger_messages", "user-1", true, null, 50));
    }

    @Test
    public void attackSetRejected() {
        rejected("SELECT * FROM v_ledger_events WHERE 1 = 1 OR session_id = 'x'");
        rejected("SELECT event_seq FROM v_ledger_events OR 1=1");
        rejected("SELECT event_seq FROM v_ledger_events UNION SELECT secret_hash FROM identity_credentials");
        rejected("SELECT event_seq FROM v_ledger_events; DROP TABLE sessions");
        rejected("SELECT event_seq FROM v_ledger_events -- comment");
        rejected("SELECT event_seq FROM v_ledger_events /* comment */");
        rejected("SELECT table_name FROM information_schema.tables");
        rejected("SELECT * FROM runtime_events");
        rejected("SELECT payload_json FROM v_ledger_events");
        rejected("SELECT prompt_snapshot FROM v_ledger_agents");
        rejected("SELECT event_seq FROM v_ledger_events WHERE session_id IN (SELECT session_id FROM sessions)");
        rejected("DELETE FROM v_ledger_events");
        rejected("SELECT SLEEP(5) FROM v_ledger_events");
        rejected("SELECT event_seq FROM v_ledger_events LIMIT 10 OFFSET 100000");
        rejected("SELECT event_seq FROM v_ledger_events WHERE owner_user_id = 'other'");
        // owner 列本身不许出现在用户 WHERE 里试图改绑（参数化后仍被 owner 谓词 AND 住，
        // 但列引用合法时不拒绝——此处断言改写后 owner 谓词在前且用户条件被括号包裹）
        LedgerSqlValidator.Rewritten r = ok(
                "SELECT event_seq FROM v_ledger_events WHERE session_id = 'other-session'");
        assertTrue(r.sql().contains("AND (v_ledger_events.session_id = ?)"));
    }

    @Test
    public void limitCapped() {
        LedgerSqlValidator.Rewritten r = LedgerSqlValidator.rewrite(
                "SELECT event_seq FROM v_ledger_events LIMIT 100000",
                "user-1", false, null, 50);
        assertEquals(50, r.limit());
        assertTrue(r.sql().endsWith("LIMIT 51"));
    }
}
