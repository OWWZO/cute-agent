package org.wwz.ai.domain.agent.runtime.tool.common.openui;

import lombok.extern.slf4j.Slf4j;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.cuteui.CuteUiResources;
import org.wwz.ai.domain.agent.runtime.prompt.UiProtocolMode;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * openui-lang 扩展组件目录查询工具。
 *
 * <p>常驻提示词里只有 15 个核心组件；需要 Map、Svg、HtmlView 这类扩展组件时，
 * 先调本工具拿索引（组件名 + 一行签名），需要完整签名再按 names/query/category 取子集。
 * 只读，无副作用。</p>
 */
@Slf4j
public class GetUiComponentsTool implements BaseTool {

    public static final String ALREADY_LOADED_OBSERVATION =
            "本会话已加载过 UI 组件目录，内容未变化，请复用之前的目录。";

    private final OpenUiCatalogLoadStateStore loadStateStore;

    public GetUiComponentsTool() {
        this(new OpenUiCatalogLoadStateStore());
    }

    public GetUiComponentsTool(OpenUiCatalogLoadStateStore loadStateStore) {
        this.loadStateStore = loadStateStore;
    }

    @Override
    public String getName() {
        return OpenUiToolNames.GET_UI_COMPONENTS;
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.readOnly(ToolSideEffectScope.NONE, true, true);
    }

    @Override
    public String getDescription() {
        return "Index the interactive UI components beyond the core set in your system prompt. "
                + "Call it with no arguments to get a compact index (name + one-line signature). "
                + "If one signature is enough, write the program directly. "
                + "For full definitions pass { names: [...] }, { category: \"<group>\" } or { query: \"...\" }. "
                + "Read-only, no side effects. Repeated no-argument calls return only an already-loaded notice.";
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("query", Map.of(
                "type", "string",
                "description", "Name or keyword; returns matching full definitions."));
        properties.put("category", Map.of(
                "type", "string",
                "description", "Group name from the index, e.g. Charts."));
        properties.put("names", Map.of(
                "type", "array",
                "items", Map.of("type", "string"),
                "description", "Exact component or @function names to return."));

        Map<String, Object> parameters = new HashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", List.of());
        parameters.put("additionalProperties", false);
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext context) {
        Map<String, Object> params = input instanceof Map<?, ?> map ? toStringMap(map) : Map.of();
        String query = text(params.get("query"));
        String category = text(params.get("category"));
        List<String> names = stringList(params.get("names"));
        UiProtocolMode mode = protocolMode(context);
        try {
            if (query == null && category == null && names.isEmpty()) {
                return indexPayload(context, mode);
            }
            String catalog = mode == UiProtocolMode.CUTEUI
                    ? CuteUiResources.componentsCatalog()
                    : OpenUiResources.componentsCatalog();
            String subset = select(catalog, query, category, names);
            if (subset.isBlank()) {
                return ToolResultPayload.failureFrom(
                        "No components matched " + describeQuery(query, category, names)
                                + ". Available groups: " + String.join(", ", groups(catalog))
                                + ". Call get_ui_components() with no arguments for the full index.",
                        null);
            }
            return fullPayload(subset);
        } catch (IllegalStateException e) {
            log.warn("get_ui_components 无法读取组件目录", e);
            return ToolResultPayload.failureFrom(e.getMessage(), null);
        }
    }

    private Object indexPayload(AgentContext context, UiProtocolMode mode) {
        // 纯文本索引：llmData 是 String 时序列化器原样返回，保留换行，模型读起来和提示词一致。
        String index = mode == UiProtocolMode.CUTEUI
                ? CuteUiResources.componentsIndex()
                : OpenUiResources.componentsIndex();
        if (context == null) {
            return fullPayload(index);
        }
        String version = OpenUiCatalogLoadStateStore.versionOf(index);
        loadStateStore.hydrate(context);
        if (version.equals(context.getLoadedOpenUiCatalogVersion())) {
            return stubPayload(index);
        }
        context.setLoadedOpenUiCatalogVersion(version);
        loadStateStore.persist(context, version);
        return fullPayload(index);
    }

    private static UiProtocolMode protocolMode(AgentContext context) {
        if (context == null) {
            return UiProtocolMode.OPENUI;
        }
        UiProtocolMode configured = UiProtocolMode.OPENUI;
        if (context.getRuntimeDependencies() != null) {
            CuteConfig config = context.getRuntimeDependencies().getCuteConfig();
            if (config != null) {
                configured = config.getUiProtocolMode();
            }
        }
        return UiProtocolMode.fromPrompt(context.getResolvedSystemPrompt(), configured);
    }

    /**
     * 从完整目录里筛出匹配项，并保留原有分组标题。
     * <p>
     * 目录是 {@code ## Components} / {@code ### Group} / 签名行三段结构；
     * 这里只回传命中行，避免把整包重新塞回上下文。
     * </p>
     */
    private static String select(String catalog, String query, String category, List<String> names) {
        String section = null;
        String group = null;
        Map<String, List<String>> matched = new LinkedHashMap<>();
        List<String> functions = new ArrayList<>();

        for (String rawLine : catalog.split("\n")) {
            String line = rawLine.strip();
            if (line.startsWith("## ")) {
                section = line.substring(3).strip();
                group = null;
                continue;
            }
            if (line.startsWith("### ")) {
                group = line.substring(4).strip();
                continue;
            }
            if (!isEntry(line) || !matches(line, group, query, category, names)) {
                continue;
            }
            if ("Functions".equalsIgnoreCase(section)) {
                functions.add(line);
            } else {
                matched.computeIfAbsent(group == null ? "Components" : group, key -> new ArrayList<>())
                        .add(line);
            }
        }

        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, List<String>> entry : matched.entrySet()) {
            out.append("### ").append(entry.getKey()).append('\n');
            entry.getValue().forEach(line -> out.append(line).append('\n'));
        }
        if (!functions.isEmpty()) {
            out.append("## Functions\n");
            functions.forEach(line -> out.append(line).append('\n'));
        }
        return out.toString().strip();
    }

    private static boolean matches(String line,
                                   String group,
                                   String query,
                                   String category,
                                   List<String> names) {
        String name = entryName(line);
        if (names.stream().anyMatch(candidate -> candidate.equalsIgnoreCase(name))) {
            return true;
        }
        if (category != null && group != null && group.equalsIgnoreCase(category)) {
            return true;
        }
        if (query != null) {
            String lowerQuery = query.toLowerCase();
            return name.toLowerCase().contains(lowerQuery) || line.toLowerCase().contains(lowerQuery);
        }
        return false;
    }

    private static boolean isEntry(String line) {
        if (line.isEmpty() || line.startsWith("#") || line.startsWith("-") || line.startsWith("(")) {
            return false;
        }
        int paren = line.indexOf('(');
        if (paren <= 0 || !line.endsWith(")") && !line.contains(") — ")) {
            return false;
        }
        char first = line.charAt(0);
        return Character.isUpperCase(first) || first == '@';
    }

    private static String entryName(String line) {
        int paren = line.indexOf('(');
        return paren <= 0 ? line : line.substring(0, paren);
    }

    private static List<String> groups(String catalog) {
        List<String> groups = new ArrayList<>();
        for (String rawLine : catalog.split("\n")) {
            String line = rawLine.strip();
            if (line.startsWith("### ")) {
                groups.add(line.substring(4).strip());
            }
        }
        return groups;
    }

    private static String describeQuery(String query, String category, List<String> names) {
        List<String> parts = new ArrayList<>();
        if (query != null) {
            parts.add("query='" + query + "'");
        }
        if (category != null) {
            parts.add("category='" + category + "'");
        }
        if (!names.isEmpty()) {
            parts.add("names=" + names);
        }
        return String.join(", ", parts);
    }

    private static Map<String, Object> toStringMap(Map<?, ?> map) {
        Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((key, value) -> {
            if (key != null) {
                result.put(String.valueOf(key), value);
            }
        });
        return result;
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).strip();
        return text.isEmpty() ? null : text;
    }

    private static List<String> stringList(Object raw) {
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return List.of();
        }
        List<String> values = new ArrayList<>(list.size());
        for (Object item : list) {
            String value = text(item);
            if (value != null) {
                values.add(value);
            }
        }
        return values;
    }

    private ToolResultPayload fullPayload(String catalog) {
        return ToolResultPayload.builder()
                .toolResult(catalog)
                .llmData(catalog)
                .modelContent(ModelContent.text(catalog))
                .failed(Boolean.FALSE)
                .build();
    }

    private ToolResultPayload stubPayload(String catalog) {
        return ToolResultPayload.builder()
                // 去重时返回值本身就是提示：落库、下发前端、喂给模型消费同一份数据。
                .toolResult(ALREADY_LOADED_OBSERVATION)
                .llmData(catalog)
                .modelContent(ModelContent.text(ALREADY_LOADED_OBSERVATION))
                .failed(Boolean.FALSE)
                .build();
    }
}
