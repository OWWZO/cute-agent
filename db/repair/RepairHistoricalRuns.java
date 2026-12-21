import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一次性存量修复：只做「工作记忆重放」，不碰账本终态。
 *
 * <p>账本终态与子行关闭由 {@code 20261206_cleanup_orphan_runs_3054_3055.sql} 负责。
 * 本工具在结算前调用，规则与 {@code WorkingMemoryReplayService} 一致：</p>
 * <ul>
 *   <li>该 run 已有完整投影行 → 跳过；残缺投影 → 在同一事务内清掉重建；</li>
 *   <li>同一会话已有更新的 run → 跳过（避免把过期内容追加到新 run 之后）；</li>
 *   <li>否则按 llm/tool invocation 重建 user / assistant / tool 消息。</li>
 * </ul>
 *
 * 用法：{@code java -cp "db/repair;<mysql-connector-j.jar>" RepairHistoricalRuns 3054 3055 3057}
 */
public final class RepairHistoricalRuns {

    private static final String URL =
            System.getenv().getOrDefault("DB_URL",
                    "jdbc:mysql://127.0.0.1:3306/ai-agent-station"
                            + "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai");
    private static final String USER = System.getenv().getOrDefault("DB_USER", "root");
    private static final String PASSWORD = System.getenv().getOrDefault("DB_PASSWORD", "");

    private record RunRow(long id, String requestId, String sessionId, String entryAgent, String queryText) {
    }

    private record MessageRow(String role, String content, String reasoning,
                              String toolCallId, String toolCallsJson, String messageKind) {
    }

    private RepairHistoricalRuns() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            System.err.println("usage: RepairHistoricalRuns <runId> [runId...]");
            System.exit(2);
        }
        Class.forName("com.mysql.cj.jdbc.Driver");
        try (Connection connection = DriverManager.getConnection(URL, USER, PASSWORD)) {
            for (String raw : args) {
                long runId = Long.parseLong(raw.trim());
                repair(connection, runId);
            }
        }
    }

    private static void repair(Connection connection, long runId) throws SQLException {
        // 每个 run 独立事务：turn 与 messages 要么一起落库，要么一起回滚；
        // 中途失败不会留下残缺投影，重跑也不会因为“已有投影”而跳过。
        connection.setAutoCommit(false);
        try {
            repairInTransaction(connection, runId);
            connection.commit();
        } catch (SQLException | RuntimeException e) {
            connection.rollback();
            throw e;
        } finally {
            connection.setAutoCommit(true);
        }
    }

    private static void repairInTransaction(Connection connection, long runId) throws SQLException {
        RunRow run = loadRun(connection, runId);
        if (run == null) {
            System.out.println("run " + runId + ": not found, skip");
            return;
        }
        if (count(connection,
                "SELECT COUNT(*) FROM ai_agent_dialogue_run WHERE session_id = ? AND id > ? AND deleted = 0",
                run.sessionId(), runId) > 0) {
            System.out.println("run " + runId + ": session has newer run, skip replay");
            return;
        }

        List<MessageRow> messages = buildMessages(connection, run);
        if (messages.isEmpty()) {
            System.out.println("run " + runId + ": ledger has no messages, skip replay");
            return;
        }
        Long existingTurnId = findTurnId(connection, runId);
        int existingMessages = count(connection,
                "SELECT COUNT(*) FROM ai_agent_working_memory_message "
                        + "WHERE run_id = ? AND memory_scope = 'main' AND deleted = 0",
                runId);
        if (existingTurnId != null && existingMessages == messages.size()) {
            System.out.println("run " + runId + ": working memory already complete, skip replay");
            return;
        }
        if (existingTurnId != null || existingMessages > 0) {
            // 旧版本非事务写入留下的残缺投影：清掉重建，而不是因为“存在行”就跳过。
            deletePartialProjection(connection, runId);
            System.out.println("run " + runId + ": repairing partial working memory projection");
        }
        long turnId = insertTurn(connection, run, messages.size());
        insertMessages(connection, run, turnId, messages);
        System.out.println("run " + runId + ": replayed " + messages.size()
                + " messages into turn " + turnId);
    }

    private static Long findTurnId(Connection connection, long runId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT id FROM ai_agent_working_memory_turn "
                        + "WHERE run_id = ? AND memory_scope = 'main' AND deleted = 0 "
                        + "ORDER BY id DESC LIMIT 1")) {
            statement.setLong(1, runId);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    private static void deletePartialProjection(Connection connection, long runId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "DELETE FROM ai_agent_working_memory_message "
                        + "WHERE run_id = ? AND memory_scope = 'main'")) {
            statement.setLong(1, runId);
            statement.executeUpdate();
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "DELETE FROM ai_agent_working_memory_turn "
                        + "WHERE run_id = ? AND memory_scope = 'main'")) {
            statement.setLong(1, runId);
            statement.executeUpdate();
        }
    }

    private static RunRow loadRun(Connection connection, long runId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT id, request_id, session_id, entry_agent, query_text "
                        + "FROM ai_agent_dialogue_run WHERE id = ? AND deleted = 0")) {
            statement.setLong(1, runId);
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new RunRow(rs.getLong("id"), rs.getString("request_id"),
                        rs.getString("session_id"), rs.getString("entry_agent"),
                        rs.getString("query_text"));
            }
        }
    }

    private static List<MessageRow> buildMessages(Connection connection, RunRow run) throws SQLException {
        List<MessageRow> messages = new ArrayList<>();
        if (run.queryText() != null && !run.queryText().isBlank()) {
            messages.add(new MessageRow("USER", run.queryText(), null, null, null, "query"));
        }
        Map<Long, List<ToolRow>> toolsByInvocation = loadTools(connection, run.id());
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT id, response_text, reasoning_content FROM ai_agent_llm_invocation "
                        + "WHERE run_id = ? AND deleted = 0 ORDER BY invocation_seq ASC, id ASC")) {
            statement.setLong(1, run.id());
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    long invocationId = rs.getLong("id");
                    String response = rs.getString("response_text");
                    String reasoning = rs.getString("reasoning_content");
                    List<ToolRow> tools = toolsByInvocation.getOrDefault(invocationId, List.of());
                    if (isBlank(response) && isBlank(reasoning) && tools.isEmpty()) {
                        continue;
                    }
                    messages.add(new MessageRow("ASSISTANT", nullToEmpty(response), reasoning,
                            null, toolCallsJson(tools), "assistant"));
                    for (ToolRow tool : tools) {
                        messages.add(new MessageRow("TOOL", tool.observation(), null,
                                tool.toolCallId(), null, "tool_observation"));
                    }
                }
            }
        }
        return messages;
    }

    private record ToolRow(String toolCallId, String toolName, String inputJson, String observation) {
    }

    private static Map<Long, List<ToolRow>> loadTools(Connection connection, long runId) throws SQLException {
        Map<Long, List<ToolRow>> grouped = new LinkedHashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT llm_invocation_id, tool_call_id, tool_name, input_json, tool_result, model_content_json "
                        + "FROM ai_agent_tool_invocation WHERE run_id = ? AND deleted = 0 "
                        + "ORDER BY llm_invocation_id ASC, dispatch_index ASC, id ASC")) {
            statement.setLong(1, runId);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    long invocationId = rs.getLong("llm_invocation_id");
                    String observation = firstNonBlank(
                            rs.getString("tool_result"),
                            rs.getString("model_content_json"),
                            "（该工具调用在停止前未完成）");
                    grouped.computeIfAbsent(invocationId, ignored -> new ArrayList<>())
                            .add(new ToolRow(rs.getString("tool_call_id"), rs.getString("tool_name"),
                                    nullToEmpty(rs.getString("input_json")), observation));
                }
            }
        }
        return grouped;
    }

    private static long insertTurn(Connection connection, RunRow run, int messageCount) throws SQLException {
        int turnSeq = count(connection,
                "SELECT IFNULL(MAX(turn_seq), 0) + 1 FROM ai_agent_working_memory_turn "
                        + "WHERE session_id = ? AND memory_scope = 'main' AND deleted = 0",
                run.sessionId());
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO ai_agent_working_memory_turn "
                        + "(session_id, memory_scope, request_id, run_id, turn_seq, entry_agent, status, "
                        + " schema_version, message_count, token_estimate, started_at, finished_at, deleted) "
                        + "VALUES (?, 'main', ?, ?, ?, ?, 1, 1, ?, 0, NOW(3), NOW(3), 0)",
                Statement.RETURN_GENERATED_KEYS)) {
            statement.setString(1, run.sessionId());
            statement.setString(2, run.requestId() + ":run:" + run.id());
            statement.setLong(3, run.id());
            statement.setInt(4, turnSeq);
            statement.setString(5, defaultIfBlank(run.entryAgent(), "react"));
            statement.setInt(6, messageCount);
            statement.executeUpdate();
            try (ResultSet keys = statement.getGeneratedKeys()) {
                if (!keys.next()) {
                    throw new SQLException("turn id not generated");
                }
                return keys.getLong(1);
            }
        }
    }

    private static void insertMessages(Connection connection, RunRow run, long turnId,
                                       List<MessageRow> messages) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO ai_agent_working_memory_message "
                        + "(session_id, memory_scope, turn_id, request_id, origin_message_key, run_id, seq_no, "
                        + " role, content, reasoning_content, tool_call_id, tool_calls_json, message_kind, "
                        + " visibility, token_estimate, deleted) "
                        + "VALUES (?, 'main', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ALL', 0, 0)")) {
            for (int seq = 0; seq < messages.size(); seq++) {
                MessageRow message = messages.get(seq);
                statement.setString(1, run.sessionId());
                statement.setLong(2, turnId);
                statement.setString(3, run.requestId() + ":run:" + run.id());
                statement.setString(4, run.requestId() + ":" + seq);
                statement.setLong(5, run.id());
                statement.setInt(6, seq);
                statement.setString(7, message.role());
                statement.setString(8, message.content());
                statement.setString(9, message.reasoning());
                statement.setString(10, message.toolCallId());
                statement.setString(11, message.toolCallsJson());
                statement.setString(12, message.messageKind());
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private static String toolCallsJson(List<ToolRow> tools) {
        if (tools == null || tools.isEmpty()) {
            return null;
        }
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < tools.size(); i++) {
            ToolRow tool = tools.get(i);
            if (i > 0) {
                json.append(',');
            }
            json.append("{\"id\":\"").append(escape(tool.toolCallId()))
                    .append("\",\"type\":\"function\",\"function\":{\"name\":\"")
                    .append(escape(tool.toolName())).append("\",\"arguments\":\"")
                    .append(escape(tool.inputJson())).append("\"}}");
        }
        return json.append(']').toString();
    }

    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(value.length() + 16);
        for (char ch : value.toCharArray()) {
            switch (ch) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (ch < 0x20) {
                        out.append(String.format("\\u%04x", (int) ch));
                    } else {
                        out.append(ch);
                    }
                }
            }
        }
        return out.toString();
    }

    private static int count(Connection connection, String sql, Object... params) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                statement.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String defaultIfBlank(String value, String fallback) {
        return isBlank(value) ? fallback : value;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (!isBlank(value)) {
                return value;
            }
        }
        return "";
    }
}
