package org.wwz.ai.domain.agent.runtime.tool.common.memory;

import org.wwz.ai.domain.agent.memory.file.MemoryIndexPort;
import org.wwz.ai.domain.agent.memory.ltm.LtmMemoryGuard;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolArgs;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * spec 034 第 4 批记忆工具组：memory_search / memory_get / memory_explain /
 * chat_read_messages / forget_plan / forget_confirm / ledger_sql。
 * 专用 memory 读写工具已退役；写入走通用 workspace 文件工具
 * 写 Home 记忆目录（规范见 LtmPromptGuidance）。owner 一律服务端注入。
 */
public final class MemoryTools {

    private MemoryTools() {
    }

    public static List<BaseTool> all() {
        return List.of(new MemorySearchTool(), new MemoryGetTool(),
                new MemoryExplainTool(), new ChatReadMessagesTool(),
                new ForgetPlanTool(), new ForgetConfirmTool(), new LedgerSqlTool());
    }

    abstract static class Base implements BaseTool {
        protected MemoryIndexPort port(AgentContext context) {
            if (context == null || context.getRuntimeDependencies() == null) {
                return null;
            }
            return context.getRuntimeDependencies().getOptionalMemoryIndexPort();
        }

        protected String owner(AgentContext context) {
            if (context == null) {
                return null;
            }
            if (context.getUserId() != null && !context.getUserId().isBlank()) {
                return context.getUserId().trim();
            }
            return context.getLtmOwner() == null ? null : context.getLtmOwner().getId();
        }

        protected ToolResultPayload run(AgentContext context,
                                        java.util.function.BiFunction<MemoryIndexPort, String, Map<String, Object>> fn) {
            MemoryIndexPort port = port(context);
            String owner = owner(context);
            if (port == null || owner == null || owner.isBlank()) {
                return ToolResultPayload.fromData(Map.of(
                        "tool", getName(), "ok", false,
                        "message", "memory service unavailable for this session"));
            }
            try {
                Map<String, Object> data = new LinkedHashMap<>(fn.apply(port, owner));
                data.putIfAbsent("tool", getName());
                data.putIfAbsent("ok", true);
                return ToolResultPayload.fromData(data);
            } catch (IllegalArgumentException e) {
                return ToolResultPayload.fromData(Map.of(
                        "tool", getName(), "ok", false, "message", e.getMessage()));
            }
        }

        protected static Map<String, Object> params(Map<String, Object> properties,
                                                    List<String> required) {
            Map<String, Object> parameters = new LinkedHashMap<>();
            parameters.put("type", "object");
            parameters.put("properties", properties);
            parameters.put("required", required);
            return parameters;
        }

        protected static Map<String, Object> prop(String type, String description) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("type", type);
            p.put("description", description);
            return p;
        }

        protected static int intArg(Map<String, Object> args, String key, int fallback) {
            Object v = args.get(key);
            if (v instanceof Number n) {
                return n.intValue();
            }
            try {
                return v == null ? fallback : Integer.parseInt(String.valueOf(v).trim());
            } catch (NumberFormatException e) {
                return fallback;
            }
        }

        protected static double doubleArg(Map<String, Object> args, String key, double fallback) {
            Object v = args.get(key);
            if (v instanceof Number n) {
                return n.doubleValue();
            }
            try {
                return v == null ? fallback : Double.parseDouble(String.valueOf(v).trim());
            } catch (NumberFormatException e) {
                return fallback;
            }
        }
    }

    public static final class MemorySearchTool extends Base {
        @Override
        public String getName() {
            return "memory_search";
        }

        @Override
        public ToolContract contract(AgentContext context) {
            return ToolContracts.readOnly(ToolSideEffectScope.SESSION, true, null);
        }

        @Override
        public String getDescription() {
            return "Search long-term memory (1-3 queries in parallel). Refined conclusions "
                    + "(claims/entries from MEMORY.md and memory/**) come first, then raw "
                    + "transcript snippets (user input + final replies only; tool results "
                    + "never match). Default only active conclusions; superseded/expired "
                    + "do not match. Use before asking the user to repeat past context.";
        }

        @Override
        public Map<String, Object> toParams() {
            Map<String, Object> queries = prop("array", "1-3 search queries");
            queries.put("items", prop("string", "one query"));
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put("queries", queries);
            properties.put("maxResults", prop("integer", "max results per layer (default 8)"));
            properties.put("minScore", prop("number", "minimum relevance 0-1 (default 0)"));
            return params(properties, List.of("queries"));
        }

        @Override
        public Object execute(Object input, AgentContext context) {
            Map<String, Object> args = ToolArgs.map(input);
            List<String> queries = new ArrayList<>();
            Object raw = args.get("queries");
            if (raw instanceof List<?> list) {
                for (Object item : list) {
                    if (item != null && !String.valueOf(item).isBlank()) {
                        queries.add(String.valueOf(item).trim());
                    }
                }
            } else if (raw != null && !String.valueOf(raw).isBlank()) {
                queries.add(String.valueOf(raw).trim());
            }
            if (queries.isEmpty() || queries.size() > 3) {
                return ToolResultPayload.fromData(Map.of("tool", getName(), "ok", false,
                        "message", "queries must contain 1-3 non-empty strings"));
            }
            int maxResults = intArg(args, "maxResults", 8);
            double minScore = doubleArg(args, "minScore", 0);
            return run(context, (port, owner) -> port.search(owner, queries, maxResults, minScore));
        }
    }

    public static final class MemoryGetTool extends Base {
        @Override
        public String getName() {
            return "memory_get";
        }

        @Override
        public ToolContract contract(AgentContext context) {
            return ToolContracts.readOnly(ToolSideEffectScope.SESSION, true, null);
        }

        @Override
        public String getDescription() {
            return "Read a memory file segment. Only MEMORY.md and memory/**/*.md "
                    + "(topics/people/groups/daily notes/side-chats) are allowed; "
                    + "path traversal is rejected.";
        }

        @Override
        public Map<String, Object> toParams() {
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put("path", prop("string", "MEMORY.md or memory/.../*.md"));
            properties.put("from", prop("integer", "first line, 1-based (default 1)"));
            properties.put("lines", prop("integer", "line count (default 200)"));
            return params(properties, List.of("path"));
        }

        @Override
        public Object execute(Object input, AgentContext context) {
            Map<String, Object> args = ToolArgs.map(input);
            String path = ToolArgs.str(args.get("path"));
            int from = intArg(args, "from", 1);
            int lines = intArg(args, "lines", 200);
            return run(context, (port, owner) -> port.get(owner, path, from, lines));
        }
    }

    public static final class MemoryExplainTool extends Base {
        @Override
        public String getName() {
            return "memory_explain";
        }

        @Override
        public ToolContract contract(AgentContext context) {
            return ToolContracts.readOnly(ToolSideEffectScope.SESSION, true, null);
        }

        @Override
        public String getDescription() {
            return "Explain a memory conclusion: who said it, original quote, first seen, "
                    + "last reinforced, confidence, whether sources still hold, supersede "
                    + "chain, file path and line. Target is a claim ID, memory:// URI, "
                    + "or MEMORY.md#L7 style reference.";
        }

        @Override
        public Map<String, Object> toParams() {
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put("target", prop("string", "claim ID / memory:// URI / path#Lline"));
            return params(properties, List.of("target"));
        }

        @Override
        public Object execute(Object input, AgentContext context) {
            String target = ToolArgs.str(ToolArgs.map(input).get("target"));
            return run(context, (port, owner) -> port.explain(owner, target));
        }
    }

    public static final class ChatReadMessagesTool extends Base {
        @Override
        public String getName() {
            return "chat_read_messages";
        }

        @Override
        public ToolContract contract(AgentContext context) {
            return ToolContracts.readOnly(ToolSideEffectScope.SESSION, true, null);
        }

        @Override
        public String getDescription() {
            return "Read visible chat turns around a message_id, or page a chat_id history. "
                    + "Only user/assistant visible turns; no tool inputs/results or sub-agent "
                    + "private reports. Other accounts' chats return empty.";
        }

        @Override
        public Map<String, Object> toParams() {
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put("message_id", prop("string", "anchor message id"));
            properties.put("chat_id", prop("string", "chat/session id to page"));
            properties.put("before", prop("integer", "turns before anchor (default 5)"));
            properties.put("after", prop("integer", "turns after anchor (default 5)"));
            return params(properties, List.of());
        }

        @Override
        public Object execute(Object input, AgentContext context) {
            Map<String, Object> args = ToolArgs.map(input);
            String messageId = ToolArgs.str(args.get("message_id"));
            String chatId = ToolArgs.str(args.get("chat_id"));
            int before = intArg(args, "before", 5);
            int after = intArg(args, "after", 5);
            return run(context, (port, owner) -> port.chatReadMessages(
                    owner, messageId.isBlank() ? null : messageId,
                    chatId.isBlank() ? null : chatId, before, after));
        }
    }

    public static final class ForgetPlanTool extends Base {
        @Override
        public String getName() {
            return "forget_plan";
        }

        @Override
        public ToolContract contract(AgentContext context) {
            return ToolContracts.readOnly(ToolSideEffectScope.SESSION, false, null);
        }

        @Override
        public String getDescription() {
            return "Plan forgetting: list memory file segments, claims, entries, search "
                    + "documents and raw messages matching the query. Nothing is deleted "
                    + "until forget_confirm with the returned plan_id after user confirmation.";
        }

        @Override
        public Map<String, Object> toParams() {
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put("query", prop("string", "what to forget"));
            return params(properties, List.of("query"));
        }

        @Override
        public Object execute(Object input, AgentContext context) {
            if (LtmMemoryGuard.isSkipMemory(context)) {
                return ToolResultPayload.fromData(Map.of("tool", getName(), "ok", false,
                        "message", LtmMemoryGuard.deniedMessage()));
            }
            String query = ToolArgs.str(ToolArgs.map(input).get("query"));
            return run(context, (port, owner) -> port.forgetPlan(owner, query));
        }
    }

    public static final class ForgetConfirmTool extends Base {
        @Override
        public String getName() {
            return "forget_confirm";
        }

        @Override
        public ToolContract contract(AgentContext context) {
            return ToolContracts.mutating(ToolSideEffectScope.SESSION, true, false, null);
        }

        @Override
        public String getDescription() {
            return "Execute a forget_plan after explicit user confirmation: cleans memory "
                    + "file segments, claims, entries, search documents, embeddings and raw "
                    + "messages, and writes an audit event. Expired plans are void.";
        }

        @Override
        public Map<String, Object> toParams() {
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put("plan_id", prop("string", "plan id from forget_plan"));
            return params(properties, List.of("plan_id"));
        }

        @Override
        public Object execute(Object input, AgentContext context) {
            if (LtmMemoryGuard.isSkipMemory(context)) {
                return ToolResultPayload.fromData(Map.of("tool", getName(), "ok", false,
                        "message", LtmMemoryGuard.deniedMessage()));
            }
            String planId = ToolArgs.str(ToolArgs.map(input).get("plan_id"));
            return run(context, (port, owner) -> port.forgetConfirm(owner, planId,
                    context == null ? null : context.getSessionId()));
        }
    }

    public static final class LedgerSqlTool extends Base {
        @Override
        public String getName() {
            return "ledger_sql";
        }

        @Override
        public ToolContract contract(AgentContext context) {
            return ToolContracts.readOnly(ToolSideEffectScope.SESSION, true, null);
        }

        @Override
        public String getDescription() {
            return "Restricted execution-ledger query over safe views only: v_ledger_events, "
                    + "v_ledger_messages, v_ledger_tool_calls, v_ledger_tool_outputs, "
                    + "v_ledger_llm_calls, v_ledger_work_items, v_ledger_agents, v_ledger_run. "
                    + "Single SELECT, whitelisted columns, optional JOIN ... ON a.col=b.col, "
                    + "WHERE/GROUP BY/ORDER BY/LIMIT. Owner is bound server-side; sub-agents "
                    + "only see their own subtree. Use memory_search for 'what was discussed', "
                    + "ledger_sql for 'what happened in an execution'.";
        }

        @Override
        public Map<String, Object> toParams() {
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put("sql", prop("string", "single SELECT over v_ledger_* views"));
            properties.put("max_rows", prop("integer", "row cap (default 50, max 200)"));
            return params(properties, List.of("sql"));
        }

        @Override
        public Object execute(Object input, AgentContext context) {
            Map<String, Object> args = ToolArgs.map(input);
            String sql = ToolArgs.str(args.get("sql"));
            int maxRows = intArg(args, "max_rows", 50);
            boolean subAgent = context != null
                    && ((context.getDelegationDepth() != null && context.getDelegationDepth() > 0)
                    || (context.getParentAgentId() != null && !context.getParentAgentId().isBlank()));
            String sessionId = context == null ? null : context.getSessionId();
            return run(context, (port, owner) ->
                    port.ledgerSql(owner, sessionId, subAgent, sql, maxRows));
        }
    }
}
