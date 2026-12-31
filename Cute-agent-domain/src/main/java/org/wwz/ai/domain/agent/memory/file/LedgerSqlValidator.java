package org.wwz.ai.domain.agent.memory.file;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * ledger_sql 严格白名单解析与改写（spec 034 第 4 批，contracts/ledger-sql.md）。
 * 无现成 SQL 解析依赖，手写分词 + 递归下降，只接受：
 * <pre>
 * SELECT &lt;列|聚合(列)|COUNT(*)&gt; [, ...] FROM &lt;安全视图&gt; [别名]
 *   [JOIN &lt;安全视图&gt; [别名] ON a.col = b.col]*
 *   [WHERE &lt;列 比较字面量 / IN / LIKE / IS NULL / BETWEEN，AND/OR/NOT/括号&gt;]
 *   [GROUP BY 列...] [ORDER BY 列 [ASC|DESC]...] [LIMIT n]
 * </pre>
 * 拒绝：多语句、注释、UNION、子查询、系统表、非白名单视图/列、危险函数、
 * 字面量恒真式（OR 1=1）、深分页 OFFSET。改写强制注入 owner 谓词
 * （参数绑定），子 Agent 再加 agent 子树谓词；用户 WHERE 整体括号包裹，
 * OR 无法逃出 owner 范围。错误信息统一模糊化。
 */
public final class LedgerSqlValidator {

    public static final int MAX_ROWS_CAP = 200;

    /** 安全视图白名单列（与迁移 v_ledger_* 定义一致）。 */
    public static final Map<String, Set<String>> VIEWS = new LinkedHashMap<>();

    static {
        VIEWS.put("v_ledger_events", Set.of("event_seq", "event_id", "owner_user_id",
                "event_kind", "event_name", "visibility", "session_id", "agent_id",
                "request_id", "root_request_id", "message_id", "source", "role", "created_at"));
        VIEWS.put("v_ledger_messages", Set.of("message_id", "owner_user_id", "session_id",
                "agent_id", "request_id", "run_id", "role", "message_kind", "is_final",
                "visibility", "body_text", "created_at"));
        VIEWS.put("v_ledger_tool_calls", Set.of("tool_call_legacy_id", "tool_call_id",
                "owner_user_id", "session_id", "agent_id", "request_id", "run_uid",
                "tool_name", "tool_provider", "status", "error_msg", "arguments_text",
                "started_at", "finished_at", "duration_ms", "created_at"));
        VIEWS.put("v_ledger_tool_outputs", Set.of("tool_output_id", "owner_user_id",
                "session_id", "agent_id", "tool_call_id", "status", "output_text",
                "error_text", "structured_output_type", "created_at"));
        VIEWS.put("v_ledger_llm_calls", Set.of("llm_call_legacy_id", "llm_call_id",
                "owner_user_id", "session_id", "agent_id", "request_id", "run_id",
                "invocation_seq", "retry_attempt", "step_no", "call_kind", "streaming",
                "model_name", "tool_call_count", "finish_reason", "failure_code",
                "failure_stage", "status", "error_text", "started_at", "first_token_at",
                "finished_at", "duration_ms", "created_at"));
        VIEWS.put("v_ledger_work_items", Set.of("work_id", "owner_user_id",
                "parent_work_id", "root_work_id", "session_id", "agent_id", "request_id",
                "source", "work_class", "state", "phase", "priority", "deadline_at",
                "heartbeat_at", "attempt_count", "terminal_reason", "terminal_detail",
                "created_at", "updated_at", "terminalized_at"));
        VIEWS.put("v_ledger_agents", Set.of("agent_id", "owner_user_id", "session_id",
                "root_session_id", "kind", "parent_agent_id", "depth", "agent_type",
                "status", "model_name", "created_at", "updated_at", "terminal_at"));
        VIEWS.put("v_ledger_run", Set.of("run_id", "owner_user_id", "session_id",
                "agent_id", "request_id", "turn_id", "entry_agent", "trigger_source",
                "state", "status", "query_text", "final_summary_text", "llm_call_count",
                "tool_call_count", "artifact_count", "prompt_tokens_total",
                "completion_tokens_total", "total_tokens_total", "error_code",
                "error_msg", "started_at", "finished_at", "duration_ms",
                "created_at", "updated_at"));
    }

    private static final Set<String> AGGREGATES = Set.of("count", "sum", "avg", "min", "max");
    private static final Set<String> RESERVED = Set.of("select", "from", "where", "join",
            "inner", "left", "right", "on", "group", "order", "by", "limit", "offset",
            "union", "and", "or", "not", "in", "like", "is", "null", "between", "as",
            "asc", "desc", "having", "distinct", "case", "when", "then", "else", "end");

    private LedgerSqlValidator() {
    }

    public record Rewritten(String sql, List<Object> params, int limit) {
    }

    /**
     * 校验并改写。owner/subAgent 谓词以 {@code ?} 参数注入 params 头部
     * （子 Agent 子树谓词需要 agentId 参数，排在 owner 参数之后逐表一份）。
     *
     * @param agentId 子 Agent 自身 agent_id（subAgent 时必填，null 则拒绝）
     */
    public static Rewritten rewrite(String sql, String ownerUserId, boolean subAgent,
                                    String agentId, int maxRows) {
        if (sql == null || sql.isBlank() || ownerUserId == null || ownerUserId.isBlank()) {
            throw reject();
        }
        if (subAgent && (agentId == null || agentId.isBlank())) {
            throw reject();
        }
        String trimmed = sql.trim();
        if (trimmed.endsWith(";")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
        }
        if (trimmed.contains(";") || trimmed.contains("--") || trimmed.contains("/*")
                || trimmed.contains("#") || trimmed.contains("`")) {
            throw reject();
        }
        Parser parser = new Parser(tokenize(trimmed));
        return parser.parse(ownerUserId, subAgent, agentId,
                Math.max(1, Math.min(maxRows <= 0 ? 50 : maxRows, MAX_ROWS_CAP)));
    }

    private static IllegalArgumentException reject() {
        return new IllegalArgumentException("ledger_sql query rejected");
    }

    // ------------------------------------------------------------------ 分词

    private enum Kind {IDENT, STRING, NUMBER, SYMBOL}

    private record Token(Kind kind, String text) {
        boolean isKeyword(String kw) {
            return kind == Kind.IDENT && text.equalsIgnoreCase(kw);
        }
    }

    private static List<Token> tokenize(String sql) {
        List<Token> tokens = new ArrayList<>();
        int i = 0;
        while (i < sql.length()) {
            char c = sql.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (c == '\'') {
                StringBuilder sb = new StringBuilder();
                i++;
                boolean closed = false;
                while (i < sql.length()) {
                    if (sql.charAt(i) == '\'') {
                        if (i + 1 < sql.length() && sql.charAt(i + 1) == '\'') {
                            sb.append('\'');
                            i += 2;
                        } else {
                            closed = true;
                            i++;
                            break;
                        }
                    } else {
                        sb.append(sql.charAt(i++));
                    }
                }
                if (!closed) {
                    throw reject();
                }
                tokens.add(new Token(Kind.STRING, sb.toString()));
            } else if (Character.isDigit(c) || (c == '.' && i + 1 < sql.length()
                    && Character.isDigit(sql.charAt(i + 1)))) {
                int start = i;
                while (i < sql.length() && (Character.isDigit(sql.charAt(i))
                        || sql.charAt(i) == '.')) {
                    i++;
                }
                tokens.add(new Token(Kind.NUMBER, sql.substring(start, i)));
            } else if (Character.isLetter(c) || c == '_') {
                int start = i;
                while (i < sql.length() && (Character.isLetterOrDigit(sql.charAt(i))
                        || sql.charAt(i) == '_')) {
                    i++;
                }
                tokens.add(new Token(Kind.IDENT, sql.substring(start, i)));
            } else if ("(),.*=<>!".indexOf(c) >= 0) {
                if ((c == '<' || c == '>' || c == '!') && i + 1 < sql.length()
                        && sql.charAt(i + 1) == '=') {
                    tokens.add(new Token(Kind.SYMBOL, sql.substring(i, i + 2)));
                    i += 2;
                } else if (c == '<' && i + 1 < sql.length() && sql.charAt(i + 1) == '>') {
                    tokens.add(new Token(Kind.SYMBOL, "<>"));
                    i += 2;
                } else {
                    tokens.add(new Token(Kind.SYMBOL, String.valueOf(c)));
                    i++;
                }
            } else {
                throw reject();
            }
        }
        return tokens;
    }

    // ------------------------------------------------------------------ 解析

    private static final class Parser {
        private final List<Token> tokens;
        private int pos;
        /** alias -> view */
        private final Map<String, String> tables = new LinkedHashMap<>();
        private final List<Object> literalParams = new ArrayList<>();

        Parser(List<Token> tokens) {
            this.tokens = tokens;
        }

        Rewritten parse(String owner, boolean subAgent, String agentId, int maxRows) {
            expectKeyword("select");
            boolean distinct = acceptKeyword("distinct");
            List<String> selectItems = parseSelectItems();
            expectKeyword("from");
            String fromClause = parseTableRef();
            StringBuilder joins = new StringBuilder();
            while (peekKeyword("join") || peekKeyword("inner") || peekKeyword("left")) {
                boolean left = acceptKeyword("left");
                acceptKeyword("inner");
                expectKeyword("join");
                String ref = parseTableRef();
                expectKeyword("on");
                String leftCol = parseQualifiedColumn();
                expectSymbol("=");
                String rightCol = parseQualifiedColumn();
                joins.append(left ? " LEFT JOIN " : " JOIN ").append(ref)
                        .append(" ON ").append(leftCol).append(" = ").append(rightCol);
            }
            String userWhere = null;
            if (acceptKeyword("where")) {
                userWhere = parseExpr();
            }
            String groupBy = null;
            if (acceptKeyword("group")) {
                expectKeyword("by");
                groupBy = parseColumnList();
            }
            if (peekKeyword("having")) {
                throw reject();
            }
            String orderBy = null;
            if (acceptKeyword("order")) {
                expectKeyword("by");
                orderBy = parseOrderList();
            }
            int limit = maxRows;
            if (acceptKeyword("limit")) {
                Token n = next();
                if (n.kind() != Kind.NUMBER) {
                    throw reject();
                }
                try {
                    limit = Math.min(Integer.parseInt(n.text()), maxRows);
                } catch (NumberFormatException e) {
                    throw reject();
                }
                if (limit <= 0) {
                    throw reject();
                }
            }
            if (pos != tokens.size()) {
                throw reject();
            }
            validatePending(this);
            if (selectItems.contains("*")) {
                if (tables.size() != 1) {
                    throw reject();
                }
                Map.Entry<String, String> only = tables.entrySet().iterator().next();
                List<String> expanded = new ArrayList<>();
                for (String item : selectItems) {
                    if ("*".equals(item)) {
                        VIEWS.get(only.getValue()).stream().sorted()
                                .forEach(c -> expanded.add(only.getKey() + "." + c));
                    } else {
                        expanded.add(item);
                    }
                }
                selectItems = expanded;
            }

            List<Object> params = new ArrayList<>();
            StringBuilder where = new StringBuilder();
            for (Map.Entry<String, String> e : tables.entrySet()) {
                if (!where.isEmpty()) {
                    where.append(" AND ");
                }
                where.append(e.getKey()).append(".owner_user_id = ?");
                params.add(owner);
                if (subAgent) {
                    // 子树：自身 + agent_ancestors 中以自身为祖先的后代
                    where.append(" AND (").append(e.getKey()).append(".agent_id = ? OR ")
                            .append(e.getKey())
                            .append(".agent_id IN (SELECT agent_id FROM agent_ancestors WHERE ancestor_agent_id = ?))");
                    params.add(agentId);
                    params.add(agentId);
                }
            }
            if (userWhere != null) {
                where.append(" AND (").append(userWhere).append(")");
                params.addAll(literalParams);
            }
            StringBuilder out = new StringBuilder("SELECT ");
            if (distinct) {
                out.append("DISTINCT ");
            }
            out.append(String.join(", ", selectItems))
                    .append(" FROM ").append(fromClause).append(joins)
                    .append(" WHERE ").append(where);
            if (groupBy != null) {
                out.append(" GROUP BY ").append(groupBy);
            }
            if (orderBy != null) {
                out.append(" ORDER BY ").append(orderBy);
            }
            out.append(" LIMIT ").append(limit + 1);
            return new Rewritten(out.toString(), List.copyOf(params), limit);
        }

        private List<String> parseSelectItems() {
            List<String> items = new ArrayList<>();
            while (true) {
                if (acceptSymbol("*")) {
                    // 星号展开为白名单列（单表时）；多表拒绝避免歧义
                    items.add("*");
                } else {
                    Token t = peek();
                    if (t != null && t.kind() == Kind.IDENT
                            && AGGREGATES.contains(t.text().toLowerCase(Locale.ROOT))
                            && peekAt(1) != null && peekAt(1).text().equals("(")) {
                        String fn = next().text().toLowerCase(Locale.ROOT);
                        expectSymbol("(");
                        String arg;
                        if (acceptSymbol("*")) {
                            if (!"count".equals(fn)) {
                                throw reject();
                            }
                            arg = "*";
                        } else {
                            arg = parseColumnRef();
                        }
                        expectSymbol(")");
                        items.add(fn + "(" + arg + ")" + parseOptionalAlias());
                    } else {
                        items.add(parseColumnRef() + parseOptionalAlias());
                    }
                }
                if (!acceptSymbol(",")) {
                    break;
                }
            }
            if (items.isEmpty()) {
                throw reject();
            }
            return items;
        }

        private String parseOptionalAlias() {
            if (acceptKeyword("as")) {
                Token alias = next();
                if (alias.kind() != Kind.IDENT || RESERVED.contains(
                        alias.text().toLowerCase(Locale.ROOT))) {
                    throw reject();
                }
                return " AS " + alias.text();
            }
            return "";
        }

        /** 返回 "view alias" 并登记 tables；列校验在引用时按别名查。 */
        private String parseTableRef() {
            Token view = next();
            if (view.kind() != Kind.IDENT
                    || !VIEWS.containsKey(view.text().toLowerCase(Locale.ROOT))) {
                throw reject();
            }
            String viewName = view.text().toLowerCase(Locale.ROOT);
            String alias = viewName;
            Token maybeAlias = peek();
            if (maybeAlias != null && maybeAlias.kind() == Kind.IDENT
                    && !RESERVED.contains(maybeAlias.text().toLowerCase(Locale.ROOT))) {
                alias = next().text();
            } else if (acceptKeyword("as")) {
                Token a = next();
                if (a.kind() != Kind.IDENT) {
                    throw reject();
                }
                alias = a.text();
            }
            if (tables.putIfAbsent(alias, viewName) != null) {
                throw reject();
            }
            return viewName + " " + alias;
        }

        /** 列引用：alias.col 或裸列（须在已登记表中唯一命中）。返回规范化引用。 */
        private String parseColumnRef() {
            Token first = next();
            if (first.kind() != Kind.IDENT
                    || RESERVED.contains(first.text().toLowerCase(Locale.ROOT))) {
                throw reject();
            }
            if (acceptSymbol(".")) {
                Token col = next();
                if (col.kind() != Kind.IDENT) {
                    throw reject();
                }
                return qualified(first.text(), col.text());
            }
            String col = first.text().toLowerCase(Locale.ROOT);
            String foundAlias = null;
            for (Map.Entry<String, String> e : tables.entrySet()) {
                if (VIEWS.get(e.getValue()).contains(col)) {
                    if (foundAlias != null) {
                        throw reject();
                    }
                    foundAlias = e.getKey();
                }
            }
            // SELECT 列在 FROM 之前解析，tables 尚空：先原样保留，FROM 后统一复核
            if (foundAlias == null) {
                pendingColumns.add(col);
                return col;
            }
            return foundAlias + "." + col;
        }

        private final List<String> pendingColumns = new ArrayList<>();

        private String qualified(String alias, String col) {
            String view = tables.get(alias);
            String normalized = col.toLowerCase(Locale.ROOT);
            if (view == null) {
                pendingQualified.add(alias + "." + normalized);
                return alias + "." + normalized;
            }
            if (!VIEWS.get(view).contains(normalized)) {
                throw reject();
            }
            return alias + "." + normalized;
        }

        private final List<String> pendingQualified = new ArrayList<>();

        private String parseQualifiedColumn() {
            String ref = parseColumnRef();
            if (!ref.contains(".")) {
                throw reject();
            }
            return ref;
        }

        private String parseColumnList() {
            List<String> cols = new ArrayList<>();
            while (true) {
                cols.add(parseColumnRef());
                if (!acceptSymbol(",")) {
                    break;
                }
            }
            return String.join(", ", cols);
        }

        private String parseOrderList() {
            List<String> parts = new ArrayList<>();
            while (true) {
                String col = parseColumnRef();
                String dir = "";
                if (acceptKeyword("desc")) {
                    dir = " DESC";
                } else {
                    acceptKeyword("asc");
                }
                parts.add(col + dir);
                if (!acceptSymbol(",")) {
                    break;
                }
            }
            return String.join(", ", parts);
        }

        // WHERE 表达式：OR < AND < NOT < 原子；字面量参数化
        private String parseExpr() {
            String left = parseAnd();
            while (acceptKeyword("or")) {
                left = left + " OR " + parseAnd();
            }
            return left;
        }

        private String parseAnd() {
            String left = parseNot();
            while (acceptKeyword("and")) {
                left = left + " AND " + parseNot();
            }
            return left;
        }

        private String parseNot() {
            if (acceptKeyword("not")) {
                return "NOT " + parseNot();
            }
            return parseAtom();
        }

        private String parseAtom() {
            if (acceptSymbol("(")) {
                // 括号内若是 SELECT 即子查询，拒绝
                if (peekKeyword("select")) {
                    throw reject();
                }
                String inner = parseExpr();
                expectSymbol(")");
                return "(" + inner + ")";
            }
            String col = parseColumnRef();
            if (col.equals("owner_user_id") || col.endsWith(".owner_user_id")) {
                // owner 由服务端绑定，用户条件不许引用 owner 列试图改绑
                throw reject();
            }
            if (acceptKeyword("is")) {
                boolean not = acceptKeyword("not");
                expectKeyword("null");
                return col + (not ? " IS NOT NULL" : " IS NULL");
            }
            if (acceptKeyword("in")) {
                expectSymbol("(");
                if (peekKeyword("select")) {
                    throw reject();
                }
                List<String> placeholders = new ArrayList<>();
                while (true) {
                    literalParams.add(parseLiteral());
                    placeholders.add("?");
                    if (!acceptSymbol(",")) {
                        break;
                    }
                }
                expectSymbol(")");
                return col + " IN (" + String.join(", ", placeholders) + ")";
            }
            if (acceptKeyword("like")) {
                literalParams.add(parseLiteral());
                return col + " LIKE ?";
            }
            if (acceptKeyword("between")) {
                literalParams.add(parseLiteral());
                expectKeyword("and");
                literalParams.add(parseLiteral());
                return col + " BETWEEN ? AND ?";
            }
            Token op = next();
            if (op.kind() != Kind.SYMBOL || !Set.of("=", "<>", "!=", "<", "<=", ">", ">=")
                    .contains(op.text())) {
                throw reject();
            }
            literalParams.add(parseLiteral());
            return col + " " + op.text() + " ?";
        }

        private Object parseLiteral() {
            Token t = next();
            if (t.kind() == Kind.STRING) {
                return t.text();
            }
            if (t.kind() == Kind.NUMBER) {
                try {
                    return t.text().contains(".")
                            ? (Object) Double.parseDouble(t.text())
                            : (Object) Long.parseLong(t.text());
                } catch (NumberFormatException e) {
                    throw reject();
                }
            }
            throw reject();
        }

        // -------------------------------------------------------------- 游标

        private Token peek() {
            return pos < tokens.size() ? tokens.get(pos) : null;
        }

        private Token peekAt(int offset) {
            return pos + offset < tokens.size() ? tokens.get(pos + offset) : null;
        }

        private Token next() {
            Token t = peek();
            if (t == null) {
                throw reject();
            }
            pos++;
            return t;
        }

        private boolean peekKeyword(String kw) {
            Token t = peek();
            return t != null && t.isKeyword(kw);
        }

        private boolean acceptKeyword(String kw) {
            if (peekKeyword(kw)) {
                pos++;
                return true;
            }
            return false;
        }

        private void expectKeyword(String kw) {
            if (!acceptKeyword(kw)) {
                throw reject();
            }
        }

        private boolean acceptSymbol(String sym) {
            Token t = peek();
            if (t != null && t.kind() == Kind.SYMBOL && t.text().equals(sym)) {
                pos++;
                return true;
            }
            return false;
        }

        private void expectSymbol(String sym) {
            if (!acceptSymbol(sym)) {
                throw reject();
            }
        }
    }

    /**
     * SELECT 列在 FROM 前解析的待复核列校验：rewrite 完成后由调用方在执行前
     * 通过 {@link #validatePending} 复核——此处在 parse 末尾内部完成，
     * 见 Parser.parse 中 tables 登记后的复核钩子（pendingColumns）。
     */
    static void validatePending(Parser parser) {
        for (String col : parser.pendingColumns) {
            long hits = parser.tables.values().stream()
                    .filter(v -> VIEWS.get(v).contains(col)).count();
            if (hits != 1) {
                throw reject();
            }
        }
        for (String qualified : parser.pendingQualified) {
            int dot = qualified.indexOf('.');
            String view = parser.tables.get(qualified.substring(0, dot));
            if (view == null || !VIEWS.get(view).contains(qualified.substring(dot + 1))) {
                throw reject();
            }
        }
    }
}
