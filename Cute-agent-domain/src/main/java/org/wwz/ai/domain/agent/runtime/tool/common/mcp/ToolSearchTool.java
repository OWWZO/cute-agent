package org.wwz.ai.domain.agent.runtime.tool.common.mcp;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;
import org.wwz.ai.domain.agent.runtime.tool.deferred.DeferredToolCatalog;
import org.wwz.ai.domain.agent.runtime.tool.deferred.DeferredToolEntry;
import org.wwz.ai.domain.agent.runtime.tool.deferred.DeferredToolCall;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 搜索延迟本地/MCP 工具目录。不激活、不改 tools[]。
 *
 * <p>eager 工具（已在 tools[] 里，如 exec_command / code_execution）不在延迟目录中；
 * 延迟目录 0 匹配时回查 eager 工具名/描述与常用同义词，命中时提示直接按名调用，
 * 避免模型把「目录里搜不到」误判成「工具不可用」。</p>
 *
 * <p>无状态实现：context 由 {@link #execute(Object, AgentContext)} 与
 * {@link #getDescription(AgentContext)} 显式传入。</p>
 */
@Slf4j
public class ToolSearchTool implements BaseTool {

    /**
     * 模型常用叫法到 eager 工具 canonical 名的同义词。只用于 0 匹配时的
     * already-loaded 提示，不参与工具注册、权限或执行分发。
     */
    private static final Map<String, String> EAGER_SYNONYMS = Map.of(
            "shell", "exec_command",
            "bash", "exec_command",
            "terminal", "exec_command",
            "终端", "exec_command",
            "命令行", "exec_command",
            "python", "code_execution");

    private static final Set<String> QUERY_STOP_WORDS = Set.of(
            "tool", "tools", "the", "a", "an", "for", "use", "using", "please");

    @Override
    public String getName() {
        return McpToolNames.TOOL_SEARCH;
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.readOnly(ToolSideEffectScope.NONE, true, true);
    }

    @Override
    public String getDescription() {
        return buildDescription(null);
    }

    /**
     * 描述里带延迟目录清单：清单内容来自本次请求的 ToolCollection，
     * 因此必须走带 context 的重载才能拿到。
     */
    @Override
    public String getDescription(AgentContext context) {
        return buildDescription(context);
    }

    private String buildDescription(AgentContext context) {
        DeferredToolCatalog catalog = resolveCatalog(context);
        int total = catalog == null ? 0 : catalog.size();
        StringBuilder desc = new StringBuilder();
        desc.append("Search ").append(total)
                .append(" additional local/MCP tools that are loaded on demand. ")
                .append("Returns name/source/description only (no parameter schema). ")
                .append("If you already see the exact name below, skip tool_search and call tool_describe. ")
                .append("Invoke deferred tools only via tool_call. ")
                .append("query is keywords or select:name1,name2. max_results default 5. ")
                .append("Eager tools already in your tool list are NOT in this deferred catalog ")
                .append("and must never be searched for here: for example exec_command ")
                .append("(shell/bash/terminal commands) and code_execution (Python), when present, ")
                .append("are called directly by name, not via tool_describe/tool_call.");
        if (catalog != null && catalog.size() > 0) {
            String listing = catalog.formatListingForToolSearchDescription(context);
            if (StringUtils.isNotBlank(listing)) {
                desc.append("\n\nEvery deferred capability is listed below. If a tool name appears here, ")
                        .append("do NOT claim it is unavailable — load it with tool_describe ")
                        .append("(skip tool_search when you already see the exact name).\n\n")
                        .append(listing);
            }
        }
        return desc.toString();
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> properties = new LinkedHashMap<>();
        Map<String, Object> query = new LinkedHashMap<>();
        query.put("type", "string");
        query.put("description", "Keywords describing the capability, or select:name1,name2");
        properties.put("query", query);

        Map<String, Object> maxResults = new LinkedHashMap<>();
        maxResults.put("type", "integer");
        maxResults.put("description", "Maximum number of results to return. Default 5.");
        properties.put("max_results", maxResults);

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", List.of("query"));
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext context) {
        try {
            DeferredToolCatalog catalog = resolveCatalog(context);
            Map<String, Object> args = DeferredToolCall.coerceMap(input);
            String query = String.valueOf(args.getOrDefault("query", "")).trim();
            if ("null".equals(query)) {
                query = "";
            }
            int maxResults = parseMaxResults(args.get("max_results"));
            if (catalog == null || catalog.size() == 0) {
                Map<String, Object> empty = new LinkedHashMap<>();
                empty.put("query", query);
                empty.put("total_available", 0);
                empty.put("matches", List.of());
                empty.put("message", "No deferred local/MCP tools in catalog");
                List<Map<String, Object>> alreadyLoaded =
                        searchAlreadyLoaded(query, maxResults, context);
                if (!alreadyLoaded.isEmpty()) {
                    empty.put("already_loaded_matches", alreadyLoaded);
                    empty.put("hint", alreadyLoadedHint(alreadyLoaded));
                } else {
                    empty.put("hint", "Eager tools already in your tool list (for example "
                            + "exec_command or code_execution, when present) are not in this "
                            + "catalog; call them directly by name instead of searching here.");
                }
                return ToolResultPayload.okData(McpToolNames.TOOL_SEARCH, empty);
            }

            List<DeferredToolEntry> found = catalog.search(query, maxResults);
            List<Map<String, Object>> matchRows = new ArrayList<>();
            for (DeferredToolEntry tool : found) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("name", tool.getName());
                row.put("source", tool.isLocal() ? "local" : "mcp");
                row.put("source_name", tool.getSourceName());
                String description = StringUtils.defaultString(tool.getDescription(context));
                if (description.length() > 400) {
                    description = description.substring(0, 400);
                }
                row.put("description", description);
                matchRows.add(row);
            }

            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("query", query);
            fields.put("total_available", catalog.size());
            fields.put("matches", matchRows);
            if (matchRows.isEmpty() && catalog.size() > 0) {
                List<Map<String, Object>> alreadyLoaded =
                        searchAlreadyLoaded(query, maxResults, context);
                if (!alreadyLoaded.isEmpty()) {
                    fields.put("already_loaded_matches", alreadyLoaded);
                    fields.put("hint", alreadyLoadedHint(alreadyLoaded));
                } else {
                    fields.put("available_sources", catalog.availableSources());
                    fields.put("hint", "No lexical match was found in the deferred catalog, but "
                            + "the sources above are connected and their tools remain available. "
                            + "Retry tool_search with the service name plus a concrete action, or "
                            + "tool_describe if you already know the exact deferred name. Eager "
                            + "tools already in your tool list (for example exec_command or "
                            + "code_execution, when present) are not in this catalog; call them "
                            + "directly by name instead of searching here.");
                }
            }
            return ToolResultPayload.okData(McpToolNames.TOOL_SEARCH, fields);
        } catch (Exception e) {
            log.warn("ToolSearch failed", e);
            String msg = "tool_search 失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            return ToolResultPayload.failureFrom(msg, null);
        }
    }


    private static String alreadyLoadedHint(List<Map<String, Object>> alreadyLoaded) {
        List<String> names = alreadyLoaded.stream()
                .map(row -> String.valueOf(row.get("name")))
                .toList();
        return "No deferred match, but " + String.join(", ", names)
                + " is already loaded in your tool list (eager, not in the deferred catalog). "
                + "Call it directly by name now; do not use tool_describe or tool_call for it, "
                + "and do not claim it is unavailable.";
    }

    /**
     * 延迟目录 0 匹配时回查 eager 工具（本地 toolMap + eager MCP）。
     * 只做名称/描述词面匹配与同义词映射，不激活、不改 tools[]。
     */
    private static List<Map<String, Object>> searchAlreadyLoaded(
            String query, int maxResults, AgentContext context) {
        if (context == null || context.getToolCollection() == null
                || StringUtils.isBlank(query)) {
            return List.of();
        }
        int limit = maxResults <= 0 ? 5 : Math.min(maxResults, 50);
        ToolCollection collection = context.getToolCollection();
        Set<String> whitelist = context.getToolDispatchWhitelist();
        boolean restricted = whitelist != null && !whitelist.isEmpty();

        List<EagerCandidate> candidates = new ArrayList<>();
        if (collection.getToolMap() != null) {
            for (BaseTool tool : collection.getToolMap().values()) {
                if (tool == null || StringUtils.isBlank(tool.getName())) {
                    continue;
                }
                if (restricted && !whitelist.contains(tool.getName())) {
                    continue;
                }
                String description = safeDescription(tool, context);
                candidates.add(new EagerCandidate(
                        tool.getName(), "eager_local", description, description));
            }
        }
        if (collection.getMcpToolMap() != null) {
            collection.getMcpToolMap().values().forEach(info -> {
                if (info == null || StringUtils.isBlank(info.getName())) {
                    return;
                }
                if (restricted && !whitelist.contains(info.getName())) {
                    return;
                }
                String description = StringUtils.defaultString(info.getDesc());
                String searchText = description + " "
                        + StringUtils.defaultString(info.getSearchHint()) + " "
                        + StringUtils.defaultString(info.getOriginalName());
                candidates.add(new EagerCandidate(
                        info.getName(), "eager_mcp", description, searchText));
            });
        }
        if (candidates.isEmpty()) {
            return List.of();
        }

        String normalizedQuery = query.trim().toLowerCase(Locale.ROOT);
        List<String> selectNames = List.of();
        if (normalizedQuery.startsWith("select:")) {
            selectNames = List.of(normalizedQuery.substring("select:".length())
                    .split("[,\\s]+"));
        }
        Set<String> tokens = new LinkedHashSet<>();
        for (String token : normalizedQuery.split("[^a-z0-9_]+")) {
            if (StringUtils.isNotBlank(token) && !QUERY_STOP_WORDS.contains(token)) {
                tokens.add(token);
            }
        }
        // 中文同义词没有空格分词，整串子串命中也要算。
        for (String synonym : EAGER_SYNONYMS.keySet()) {
            if (normalizedQuery.contains(synonym)) {
                tokens.add(synonym);
            }
        }

        List<ScoredEager> scored = new ArrayList<>();
        for (EagerCandidate candidate : candidates) {
            int score = eagerScore(candidate, normalizedQuery, selectNames, tokens);
            if (score > 0) {
                scored.add(new ScoredEager(candidate, score));
            }
        }
        scored.sort(Comparator.comparingInt(ScoredEager::score).reversed()
                .thenComparing(row -> row.candidate().name(), String.CASE_INSENSITIVE_ORDER));

        List<Map<String, Object>> rows = new ArrayList<>();
        for (ScoredEager row : scored) {
            if (rows.size() >= limit) {
                break;
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("name", row.candidate().name());
            out.put("source", row.candidate().source());
            String description = StringUtils.defaultString(row.candidate().description());
            out.put("description",
                    description.length() > 400 ? description.substring(0, 400) : description);
            rows.add(out);
        }
        return rows;
    }

    private static int eagerScore(EagerCandidate candidate, String normalizedQuery,
                                  List<String> selectNames, Set<String> tokens) {
        String name = candidate.name().toLowerCase(Locale.ROOT);
        String normalizedName = normalizeName(name);
        if (!selectNames.isEmpty()) {
            for (String selected : selectNames) {
                if (StringUtils.isBlank(selected)) {
                    continue;
                }
                if (selected.equals(name) || normalizeName(selected).equals(normalizedName)
                        || candidate.name().equals(EAGER_SYNONYMS.get(selected))) {
                    return 100;
                }
            }
            return 0;
        }
        int score = 0;
        for (String token : tokens) {
            if (candidate.name().equals(EAGER_SYNONYMS.get(token))) {
                score = Math.max(score, 100);
            } else if (token.equals(name) || normalizeName(token).equals(normalizedName)) {
                score = Math.max(score, 90);
            } else if (List.of(name.split("_")).contains(token)) {
                score = Math.max(score, 70);
            } else if (token.length() >= 3 && normalizedName.contains(normalizeName(token))) {
                score = Math.max(score, 50);
            } else if ((token.length() >= 3 || containsCjk(token))
                    && candidate.searchText().toLowerCase(Locale.ROOT).contains(token)) {
                score = Math.max(score, 30);
            }
        }
        if (score == 0 && containsCjk(normalizedQuery)
                && candidate.searchText().contains(normalizedQuery)) {
            score = 30;
        }
        return score;
    }

    private static String safeDescription(BaseTool tool, AgentContext context) {
        try {
            return StringUtils.defaultString(tool.getDescription(context));
        } catch (Exception ignored) {
            try {
                return StringUtils.defaultString(tool.getDescription());
            } catch (Exception ignoredAgain) {
                return "";
            }
        }
    }

    private static String normalizeName(String name) {
        return StringUtils.defaultString(name).toLowerCase(Locale.ROOT)
                .replace("_", "").replace("-", "").replace(" ", "");
    }

    private static boolean containsCjk(String text) {
        return text != null && text.codePoints().anyMatch(
                cp -> cp >= 0x4E00 && cp <= 0x9FFF);
    }

    private record EagerCandidate(String name, String source, String description,
                                  String searchText) {
    }

    private record ScoredEager(EagerCandidate candidate, int score) {
    }

    private static DeferredToolCatalog resolveCatalog(AgentContext context) {
        if (context == null || context.getToolCollection() == null) {
            return null;
        }
        return context.getToolCollection().getDeferredToolCatalog();
    }

    private static int parseMaxResults(Object maxRaw) {
        if (maxRaw instanceof Number number) {
            return number.intValue();
        }
        if (maxRaw != null && StringUtils.isNotBlank(String.valueOf(maxRaw))) {
            try {
                return Integer.parseInt(String.valueOf(maxRaw).trim());
            } catch (NumberFormatException ignored) {
                return 5;
            }
        }
        return 5;
    }
}
