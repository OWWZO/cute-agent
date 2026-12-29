package org.wwz.ai.domain.agent.conversation.display;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.parser.Feature;
import com.alibaba.fastjson.serializer.SerializerFeature;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolNameAliases;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 工具结果 → 前端展示事实的唯一投影器。
 *
 * <p>只读 {@code toolName/input/toolResult/artifacts/stage}，不读
 * {@code llmObservation}；输出字段是封闭集合，不会把内部传输字段透传到卡片。</p>
 */
public final class ToolDisplayProjector {

    private static final int MAX_TEXT = 16_000;
    private static final int MAX_SNIPPET = 4_000;
    private static final int MAX_PATCH = 12_000;
    private static final int TAIL_LINES = 12;
    private static final int MAX_FILES = 50;
    private static final int MAX_STEPS = 30;
    private static final int MAX_QUERIES = 20;
    private static final int MAX_CHAPTERS = 40;
    private static final int MAX_SOURCES = 30;
    /** 迭代过程的展示上限：历史轮次与片段都必须有界，避免实时帧膨胀。 */
    private static final int MAX_ITERATIONS = 10;
    private static final int MAX_ITERATION_GAPS = 5;
    private static final int MAX_ITERATION_QUERIES = 5;
    private static final int MAX_ITERATION_SOURCES = 10;
    private static final int MAX_ITERATION_OPS = 5;
    private static final int MAX_ITERATION_TEXT = 200;
    private static final int MAX_LIST_ITEMS = 50;
    private static final int MAX_SCHEMA_COLUMNS = 120;
    private static final int MAX_SCHEMA_METRICS = 30;
    private static final int MAX_SCHEMA_HINTS = 20;
    private static final String TOOL_DESCRIPTION_KEY = "__toolDescription";
    /** grep content 行 {@code path:line:text}，非贪婪取第一个行号段。 */
    private static final java.util.regex.Pattern GREP_CONTENT_LINE =
            java.util.regex.Pattern.compile("^(.+?):(\\d+):(.*)$");
    private static final String MCP_SERVER_NAME_KEY = "__mcpServerName";

    private static final Set<String> READ_TOOLS = Set.of("workspace_read", "read");
    private static final Set<String> WRITE_TOOLS = Set.of(
            "workspace_edit", "workspace_write", "edit", "write", "multi_edit"
    );
    private static final String EXEC_COMMAND_TOOL = "exec_command";
    private static final String WRITE_STDIN_TOOL = "write_stdin";
    private static final String CODE_EXECUTION_TOOL = "code_execution";
    private static final String CODE_MODE_TOOL = "code_mode";
    private static final String HOST_CLI_TOOL = "host_cli";
    private static final Set<String> SEARCH_TOOLS = Set.of(
            "workspace_glob", "workspace_grep", "workspace_list",
            "glob", "grep", "list", "ls",
            "web_search"
    );
    private static final Set<String> WEB_SEARCH_TOOLS = Set.of(
            "web_search"
    );
    private static final Set<String> WEB_FETCH_TOOLS = Set.of(
            "web_fetch"
    );
    private static final Set<String> TODO_TOOLS = Set.of(
            "todo_write", "update_plan"
    );
    private static final Set<String> TASK_STOP_TOOLS = Set.of("task_stop");
    private static final Set<String> SEND_MESSAGE_TOOLS = Set.of("send_message");
    private static final Set<String> ENTER_PLAN_MODE_TOOLS = Set.of("enter_plan_mode");
    private static final Set<String> EXIT_PLAN_MODE_TOOLS = Set.of("exit_plan_mode");
    private static final Set<String> ASK_USER_TOOLS = Set.of("ask_user_question");
    private static final Set<String> SKILL_TOOLS = Set.of("skill_view", "skillview", "skill");
    private static final Set<String> ARTIFACT_TOOLS = Set.of(
            "image_generation", "image_ocr", "canvas_publish",
            "code_interpreter", "data_analysis", "document_generate"
    );
    private static final Set<String> AGENT_DISPATCH_TOOLS = Set.of("agent", "task");
    private static final Set<String> BROWSER_TOOLS = Set.of(
            "browser", "agent_browser", "code_mode.browser"
    );
    private static final Set<String> AGENT_LIST_TOOLS = Set.of("agent_list");
    private static final Set<String> SKILL_SEARCH_TOOLS = Set.of("skills_search", "skillssearch");
    private static final Set<String> DATA_SOURCE_TOOLS = Set.of(
            "list_data_sources", "listdatasources"
    );
    private static final Set<String> RECALL_SCHEMA_TOOLS = Set.of(
            "recall_schema", "recallschema"
    );
    private static final Set<String> MODEL_SCHEMA_TOOLS = Set.of(
            "get_model_schema", "getmodelschema"
    );
    private static final Set<String> TOOL_SEARCH_TOOLS = Set.of(
            "tool_search"
    );
    private static final Set<String> TOOL_DESCRIBE_TOOLS = Set.of(
            "tool_describe"
    );
    private static final Set<String> MCP_RESOURCE_LIST_TOOLS = Set.of(
            "list_mcp_resources"
    );
    private static final Set<String> MCP_RESOURCE_TEMPLATE_LIST_TOOLS = Set.of(
            "list_mcp_resource_templates"
    );
    private static final Set<String> READ_MCP_RESOURCE_TOOLS = Set.of(
            "read_mcp_resource"
    );
    private static final Set<String> MEMORY_TOOLS = Set.of("memory");
    private static final Set<String> SESSION_SEARCH_TOOLS = Set.of(
            "session_search", "sessionsearch"
    );
    private static final Set<String> RUN_SQL_TOOLS = Set.of("run_sql", "runsql");
    private static final Set<String> UI_COMPONENTS_TOOLS = Set.of(
            "get_ui_components", "getuicomponents"
    );
    // 展示信封字段不进工具卡文本：ok/failed 是内部判定口径，
    // 用户看到的是状态色与人话错误，不是一行 ok=false。
    private static final Set<String> ENVELOPE_KEYS = Set.of(
            "ok", "failed", "tool_ok", "tool", "requestId", "sessionId",
            "toolCallId", "duration", "duration_ms"
    );
    private static final Set<String> FILE_CONTAINER_KEYS = Set.of(
            "files", "produced_files", "fileInfo", "artifactRefs", "fileRefs", "filesInfo"
    );
    private static final Set<String> FILE_URL_KEYS = Set.of(
            "url", "previewUrl", "downloadUrl", "domainUrl", "ossUrl"
    );

    private ToolDisplayProjector() {
    }

    public record Projection(ToolDisplay display, String text, boolean truncated) {
    }

    public static Projection project(String toolName,
                                     Object input,
                                     Object result,
                                     Object artifacts,
                                     Map<String, Object> stage,
                                     boolean running,
                                     boolean failed) {
        String name = StringUtils.defaultString(toolName).trim();
        String normalized = normalize(name);
        Map<String, Object> inputMap = firstNonNull(asMap(input));
        Map<String, Object> resultMap = firstNonNull(asMap(result));
        Map<String, Object> stageMap = stage == null ? Map.of() : stage;

        String text = cleanOutput(result);
        boolean truncated = text.length() > MAX_TEXT;
        if (truncated) {
            text = text.substring(0, MAX_TEXT);
        }

        ToolDisplay display;
        if (StringUtils.isBlank(name)) {
            display = new ToolDisplay.Text("", text);
        } else if (name.startsWith("mcp__")) {
            display = mcp(name, input, inputMap, resultMap, text, truncated);
        } else if ("deep_search".equals(normalized)) {
            display = deepSearch(inputMap, resultMap, stageMap, running, text);
        } else if (BROWSER_TOOLS.contains(normalized)
                || normalized.startsWith("code_mode.browser")) {
            display = browser(inputMap, resultMap, stageMap, text, failed);
        } else if (AGENT_LIST_TOOLS.contains(normalized)) {
            display = agentList(resultMap);
        } else if (SKILL_SEARCH_TOOLS.contains(normalized)) {
            display = skillSearch(inputMap, resultMap);
        } else if (DATA_SOURCE_TOOLS.contains(normalized)) {
            display = dataSources(inputMap, resultMap);
        } else if (RECALL_SCHEMA_TOOLS.contains(normalized)) {
            display = recallSchema(resultMap);
        } else if (MODEL_SCHEMA_TOOLS.contains(normalized)) {
            display = modelSchema(resultMap);
        } else if (TOOL_SEARCH_TOOLS.contains(normalized)) {
            display = toolSearch(inputMap, resultMap);
        } else if (TOOL_DESCRIBE_TOOLS.contains(normalized)) {
            display = toolDescribe(inputMap, resultMap);
        } else if (MCP_RESOURCE_LIST_TOOLS.contains(normalized)) {
            display = mcpResourceList(resultMap);
        } else if (MCP_RESOURCE_TEMPLATE_LIST_TOOLS.contains(normalized)) {
            display = mcpResourceTemplateList(resultMap);
        } else if (READ_MCP_RESOURCE_TOOLS.contains(normalized)) {
            display = readMcpResource(inputMap, resultMap);
        } else if (MEMORY_TOOLS.contains(normalized)) {
            display = memory(inputMap, resultMap, text);
        } else if (SESSION_SEARCH_TOOLS.contains(normalized)) {
            display = sessionSearch(inputMap, resultMap, text);
        } else if (RUN_SQL_TOOLS.contains(normalized)) {
            display = runSql(inputMap, resultMap, text, artifacts, failed);
        } else if (UI_COMPONENTS_TOOLS.contains(normalized)) {
            display = uiComponents(resultMap, text);
        } else if (READ_TOOLS.contains(normalized)) {
            ToolDisplay.Read read = read(inputMap, resultMap, text);
            display = read == null
                    ? new ToolDisplay.Text(text.isEmpty() ? "读取文件" : firstLine(text), text)
                    : read;
        } else if (WRITE_TOOLS.contains(normalized)) {
            display = fileDiff(inputMap, resultMap, text, truncated);
        } else if (EXEC_COMMAND_TOOL.equals(normalized) || "bash".equals(normalized)) {
            display = execCommand(inputMap, resultMap, text, failed);
        } else if (WRITE_STDIN_TOOL.equals(normalized)) {
            display = writeStdin(inputMap, resultMap, text, failed);
        } else if (CODE_EXECUTION_TOOL.equals(normalized)) {
            display = codeExecution(inputMap, resultMap, text, failed);
        } else if (CODE_MODE_TOOL.equals(normalized)) {
            display = codeMode(inputMap, resultMap, text, failed);
        } else if (HOST_CLI_TOOL.equals(normalized)) {
            display = hostCli(inputMap, resultMap, text, failed);
        } else if (WEB_SEARCH_TOOLS.contains(normalized)) {
            display = webSearch(inputMap, resultMap);
        } else if (WEB_FETCH_TOOLS.contains(normalized)) {
            display = webFetch(inputMap, resultMap);
        } else if (SEARCH_TOOLS.contains(normalized)) {
            display = search(normalized, inputMap, resultMap);
        } else if (TODO_TOOLS.contains(normalized)) {
            display = todo(inputMap, resultMap);
        } else if (TASK_STOP_TOOLS.contains(normalized)) {
            display = taskStop(inputMap, resultMap);
        } else if (SEND_MESSAGE_TOOLS.contains(normalized)) {
            display = message(inputMap, resultMap, running, failed);
        } else if (ENTER_PLAN_MODE_TOOLS.contains(normalized)) {
            display = planGuidance(resultMap, text);
        } else if (EXIT_PLAN_MODE_TOOLS.contains(normalized)) {
            display = plan(inputMap, resultMap, text);
        } else if (ASK_USER_TOOLS.contains(normalized)) {
            display = askUser(inputMap, resultMap, running, failed);
        } else if (SKILL_TOOLS.contains(normalized)) {
            display = skill(inputMap, resultMap, text);
        } else if (AGENT_DISPATCH_TOOLS.contains(normalized)) {
            ToolDisplay agent = agentDispatch(
                    inputMap, resultMap, statusValue(resultMap, running, failed), failed);
            display = agent == null
                    ? new ToolDisplay.Text(summary(resultMap, text), text)
                    : agent;
        } else if (ARTIFACT_TOOLS.contains(normalized)) {
            display = artifacts(normalized, inputMap, artifacts, resultMap, text);
        } else {
            display = new ToolDisplay.Text(summary(resultMap, text), text);
        }
        if (CODE_MODE_TOOL.equals(normalized)
                && display instanceof ToolDisplay.CodeMode codeMode
                && StringUtils.isNotBlank(codeMode.result())) {
            text = codeMode.result();
        }
        if (display instanceof ToolDisplay.ExecCommand execCommand) {
            text = StringUtils.defaultString(execCommand.output());
        }
        if (BROWSER_TOOLS.contains(normalized)
                && display instanceof ToolDisplay.Text
                && text.stripLeading().startsWith("{")) {
            text = "";
        }
        if (BROWSER_TOOLS.contains(normalized)
                && display instanceof ToolDisplay.Browser browser
                && StringUtils.isNotBlank(browser.output())) {
            text = browser.output();
        }
        if (ARTIFACT_TOOLS.contains(normalized)
                && display instanceof ToolDisplay.Artifacts artifactDisplay) {
            text = StringUtils.defaultString(artifactDisplay.text());
        }
        return new Projection(display, text, truncated);
    }

    private static Map<String, Object> firstNonNull(Map<String, Object> value) {
        return value == null ? new LinkedHashMap<>() : value;
    }

    private static ToolDisplay.Text text(String summary, String text) {
        return new ToolDisplay.Text(summary, text);
    }

    private static ToolDisplay agentList(Map<String, Object> result) {
        List<Map<String, Object>> rawAgents = listOfMaps(result.get("agents"));
        boolean truncated = bool(result.get("truncated"))
                || rawAgents.size() > MAX_LIST_ITEMS;
        List<ToolDisplay.ListItem> items = new ArrayList<>();
        for (int i = 0; i < Math.min(rawAgents.size(), MAX_LIST_ITEMS); i++) {
            Map<String, Object> agent = rawAgents.get(i);
            String title = firstText(
                    agent.get("description"),
                    agent.get("agentType"),
                    agent.get("agentId"),
                    "子智能体"
            );
            String type = firstText(agent.get("agentType"));
            String phase = firstText(agent.get("phase"));
            String status = firstText(agent.get("status"), phase);
            String meta = bool(agent.get("canResume"))
                    ? "可恢复"
                    : bool(agent.get("canMessage")) ? "可继续对话" : null;
            items.add(new ToolDisplay.ListItem(
                    title,
                    type != null && !type.equals(title) ? type : phase,
                    firstText(agent.get("errorMsg")),
                    status,
                    meta
            ));
        }
        String summary = items.isEmpty() ? "暂无子智能体" : items.size() + " 个子智能体";
        return new ToolDisplay.ListView(
                summary,
                "暂无子智能体",
                items.isEmpty() ? "当前 Agent 还没有直接派发的子智能体。" : null,
                items,
                truncated ? Boolean.TRUE : null
        );
    }

    private static ToolDisplay skillSearch(Map<String, Object> input,
                                           Map<String, Object> result) {
        String query = firstText(input.get("query"), result.get("query"));
        List<Map<String, Object>> rawItems = listOfMaps(result.get("items"));
        boolean truncated = rawItems.size() > MAX_LIST_ITEMS;
        List<ToolDisplay.ListItem> items = new ArrayList<>();
        for (int i = 0; i < Math.min(rawItems.size(), MAX_LIST_ITEMS); i++) {
            Map<String, Object> hit = rawItems.get(i);
            String name = firstText(hit.get("name"), hit.get("id"), "技能");
            String category = firstText(hit.get("category"));
            String tags = joinValues(hit.get("tags"), 6);
            items.add(new ToolDisplay.ListItem(
                    name,
                    category,
                    capText(firstText(hit.get("description")), MAX_SNIPPET),
                    null,
                    tags
            ));
        }
        Integer totalRaw = integer(result.get("total"));
        int total = totalRaw == null ? items.size() : totalRaw;
        String summary = "搜索技能"
                + (query == null ? "" : " · " + capText(query, 80))
                + " · " + total + " 个结果";
        return new ToolDisplay.ListView(
                summary,
                "未找到匹配技能",
                items.isEmpty() ? "换个关键词，或先查看全部技能。" : null,
                items,
                truncated ? Boolean.TRUE : null
        );
    }

    private static ToolDisplay dataSources(Map<String, Object> input,
                                           Map<String, Object> result) {
        Object raw = result.get("dataSources");
        if (raw == null) {
            raw = result.get("data_sources");
        }
        List<Map<String, Object>> rawModels = listOfMaps(raw);
        boolean truncated = bool(result.get("hasMore"))
                || rawModels.size() > MAX_LIST_ITEMS;
        List<ToolDisplay.ListItem> items = new ArrayList<>();
        for (int i = 0; i < Math.min(rawModels.size(), MAX_LIST_ITEMS); i++) {
            Map<String, Object> model = rawModels.get(i);
            String code = firstText(model.get("modelCode"), model.get("code"));
            String name = firstText(model.get("modelName"), model.get("name"), code);
            int columnCount = number(model.get("columnCount"));
            List<Map<String, Object>> columns = listOfMaps(model.get("columns"));
            String columnNames = joinValues(columnIds(columns), 5);
            String description = firstText(model.get("description"));
            if (columnNames != null) {
                description = description == null
                        ? "字段：" + columnNames
                        : description + " · 字段：" + columnNames;
            }
            String meta = columnCount > 0
                    ? columnCount + " 列"
                    : columns.isEmpty() ? null : columns.size() + " 列";
            items.add(new ToolDisplay.ListItem(
                    name,
                    code,
                    capText(description, 240),
                    null,
                    meta
            ));
        }
        Integer totalRaw = integer(result.get("total"));
        int total = totalRaw == null ? items.size() : totalRaw;
        String query = firstText(input.get("query"));
        String summary = "数据目录"
                + (query == null ? "" : " · " + capText(query, 80))
                + " · " + total + " 个模型";
        return new ToolDisplay.ListView(
                summary,
                "没有匹配的数据模型",
                items.isEmpty() ? "换个关键词，或直接查看表结构。" : null,
                items,
                truncated ? Boolean.TRUE : null
        );
    }

    private static ToolDisplay recallSchema(Map<String, Object> result) {
        List<Map<String, Object>> rawModels = listOfMaps(result.get("models"));
        boolean truncated = bool(result.get("truncated"))
                || rawModels.size() > MAX_LIST_ITEMS;
        List<ToolDisplay.ListItem> items = new ArrayList<>();
        for (int i = 0; i < Math.min(rawModels.size(), MAX_LIST_ITEMS); i++) {
            Map<String, Object> model = rawModels.get(i);
            String code = firstText(model.get("modelCode"), model.get("code"));
            String name = firstText(model.get("modelName"), model.get("name"), code);
            List<Map<String, Object>> columns = listOfMaps(model.get("columns"));
            String columnNames = joinValues(columnIds(columns), 6);
            items.add(new ToolDisplay.ListItem(
                    name,
                    code,
                    columnNames == null ? null : "字段：" + columnNames,
                    null,
                    columns.isEmpty() ? null : columns.size() + " 列"
            ));
        }
        String summary = items.isEmpty()
                ? "没有召回匹配的数据模型"
                : "召回表结构 · " + items.size() + " 张表";
        return new ToolDisplay.ListView(
                summary,
                "没有召回匹配的数据模型",
                items.isEmpty() ? "换一种更具体的问法，或改用数据目录找表。" : null,
                items,
                truncated ? Boolean.TRUE : null
        );
    }

    private static ToolDisplay modelSchema(Map<String, Object> result) {
        List<Map<String, Object>> rawModels = listOfMaps(result.get("models"));
        List<ToolDisplay.SchemaModel> models = new ArrayList<>();
        for (int i = 0; i < Math.min(rawModels.size(), 8); i++) {
            Map<String, Object> model = rawModels.get(i);
            String code = firstText(model.get("modelCode"), model.get("code"));
            String name = firstText(model.get("modelName"), model.get("name"), code);
            List<ToolDisplay.SchemaColumn> columns = new ArrayList<>();
            List<Map<String, Object>> rawColumns = listOfMaps(model.get("columns"));
            for (int j = 0; j < Math.min(rawColumns.size(), MAX_SCHEMA_COLUMNS); j++) {
                Map<String, Object> column = rawColumns.get(j);
                String id = firstText(column.get("id"), column.get("columnId"));
                columns.add(new ToolDisplay.SchemaColumn(
                        id,
                        firstText(column.get("name"), column.get("columnName"), id),
                        firstText(column.get("type"), column.get("dataType")),
                        bool(column.get("metric")) ? Boolean.TRUE : null,
                        firstText(column.get("formula")),
                        bool(column.get("timeField")) ? Boolean.TRUE : null,
                        firstText(column.get("comment"), column.get("description"))
                ));
            }
            List<ToolDisplay.SchemaMetric> metrics = new ArrayList<>();
            List<Map<String, Object>> rawMetrics = listOfMaps(model.get("metrics"));
            for (int j = 0; j < Math.min(rawMetrics.size(), MAX_SCHEMA_METRICS); j++) {
                Map<String, Object> metric = rawMetrics.get(j);
                metrics.add(new ToolDisplay.SchemaMetric(
                        firstText(metric.get("code"), metric.get("metricCode")),
                        firstText(metric.get("name"), metric.get("displayName")),
                        firstText(metric.get("formula"))
                ));
            }
            models.add(new ToolDisplay.SchemaModel(
                    code,
                    name,
                    columns,
                    metrics,
                    cappedStrings(model.get("joinHints"), MAX_SCHEMA_HINTS),
                    cappedStrings(model.get("defaultFilters"), MAX_SCHEMA_HINTS)
            ));
        }
        List<String> missing = cappedStrings(result.get("missing"), MAX_SCHEMA_HINTS);
        String summary;
        if (models.isEmpty()) {
            summary = "未找到表结构";
        } else if (models.size() == 1) {
            ToolDisplay.SchemaModel only = models.get(0);
            summary = "表结构 · " + firstText(only.name(), only.code(), "1 个模型");
        } else {
            summary = "表结构 · " + models.size() + " 个模型";
        }
        String hint = missing.isEmpty()
                ? firstText(result.get("hint"))
                : "未找到模型：" + String.join("、", missing);
        return new ToolDisplay.Schema(summary, models, missing, hint);
    }

    private static ToolDisplay toolSearch(Map<String, Object> input,
                                          Map<String, Object> result) {
        String query = firstText(input.get("query"), result.get("query"));
        List<Map<String, Object>> rawMatches = listOfMaps(result.get("matches"));
        boolean truncated = rawMatches.size() > MAX_LIST_ITEMS;
        List<ToolDisplay.ListItem> items = new ArrayList<>();
        for (int i = 0; i < Math.min(rawMatches.size(), MAX_LIST_ITEMS); i++) {
            Map<String, Object> match = rawMatches.get(i);
            String source = firstText(match.get("source"));
            items.add(new ToolDisplay.ListItem(
                    firstText(match.get("name"), "工具"),
                    firstText(match.get("source_name"), source),
                    capText(firstText(match.get("description")), MAX_SNIPPET),
                    null,
                    source
            ));
        }
        String summary = "搜索工具"
                + (query == null ? "" : " · " + capText(query, 80))
                + " · " + items.size() + " 个匹配";
        return new ToolDisplay.ListView(
                summary,
                "没有找到匹配工具",
                items.isEmpty() ? "可以换一个更具体的工具名或服务名。" : null,
                items,
                truncated ? Boolean.TRUE : null
        );
    }

    private static ToolDisplay toolDescribe(Map<String, Object> input,
                                            Map<String, Object> result) {
        String name = firstText(result.get("name"), input.get("name"), "工具");
        Object parameters = result.get("parameters");
        return new ToolDisplay.Describe(
                name,
                firstText(result.get("source")),
                firstText(result.get("source_name")),
                capText(firstText(result.get("description")), MAX_TEXT),
                parameters
        );
    }

    private static ToolDisplay mcpResourceList(Map<String, Object> result) {
        List<Map<String, Object>> rawResources = listOfMaps(result.get("resources"));
        boolean truncated = bool(result.get("truncated"))
                || rawResources.size() > MAX_LIST_ITEMS;
        List<ToolDisplay.ListItem> items = new ArrayList<>();
        for (int i = 0; i < Math.min(rawResources.size(), MAX_LIST_ITEMS); i++) {
            Map<String, Object> resource = rawResources.get(i);
            items.add(new ToolDisplay.ListItem(
                    firstText(resource.get("title"), resource.get("name"), resource.get("uri")),
                    firstText(resource.get("server")),
                    capText(firstText(resource.get("description")), MAX_SNIPPET),
                    null,
                    firstText(resource.get("mimeType"))
            ));
        }
        String summary = items.isEmpty()
                ? "没有可用的 MCP 资源"
                : "MCP 资源 · " + items.size() + " 个";
        return new ToolDisplay.ListView(
                summary,
                "没有可用的 MCP 资源",
                items.isEmpty() ? "确认 MCP 服务已连接，或换一个服务再试。" : null,
                items,
                truncated ? Boolean.TRUE : null
        );
    }

    private static ToolDisplay mcpResourceTemplateList(Map<String, Object> result) {
        List<Map<String, Object>> rawTemplates = listOfMaps(result.get("resourceTemplates"));
        boolean truncated = bool(result.get("truncated"))
                || rawTemplates.size() > MAX_LIST_ITEMS;
        List<ToolDisplay.ListItem> items = new ArrayList<>();
        for (int i = 0; i < Math.min(rawTemplates.size(), MAX_LIST_ITEMS); i++) {
            Map<String, Object> template = rawTemplates.get(i);
            String uriTemplate = firstText(template.get("uriTemplate"));
            String description = firstText(template.get("description"));
            String detail = uriTemplate == null
                    ? description
                    : (description == null ? uriTemplate : uriTemplate + " · " + description);
            items.add(new ToolDisplay.ListItem(
                    firstText(template.get("title"), template.get("name"), uriTemplate),
                    firstText(template.get("server")),
                    capText(detail, MAX_SNIPPET),
                    null,
                    firstText(template.get("mimeType"))
            ));
        }
        String summary = items.isEmpty()
                ? "没有可用的 MCP 资源模板"
                : "MCP 资源模板 · " + items.size() + " 个";
        return new ToolDisplay.ListView(
                summary,
                "没有可用的 MCP 资源模板",
                items.isEmpty() ? "确认 MCP 服务已连接并开放 resources，或换一个服务再试。" : null,
                items,
                truncated ? Boolean.TRUE : null
        );
    }

    private static ToolDisplay readMcpResource(Map<String, Object> input,
                                               Map<String, Object> result) {
        String uri = firstText(result.get("uri"), input.get("uri"));
        String content = firstText(result.get("content"), result.get("text"));
        if (content == null) {
            content = firstText(result.get("message"), result.get("error"));
        }
        if (content == null) {
            return new ToolDisplay.Read(uri, null, "资源内容为空");
        }
        if (looksLikeResourceError(content)) {
            return new ToolDisplay.Read(uri, null, capText(content, MAX_SNIPPET));
        }
        return new ToolDisplay.Read(uri, capText(content, MAX_TEXT), null);
    }

    private static boolean looksLikeResourceError(String content) {
        String lower = content.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("resource read error")
                || lower.startsWith("error:")
                || lower.contains("does not provide the resources capability")
                || lower.contains("resource not found");
    }

    private static ToolDisplay memory(Map<String, Object> input,
                                      Map<String, Object> result,
                                      String text) {
        List<Map<String, Object>> batch = listOfMaps(result.get("results"));
        List<Map<String, Object>> operations = listOfMaps(input.get("operations"));
        if (!batch.isEmpty()) {
            List<ToolDisplay.ListItem> items = new ArrayList<>();
            boolean allOk = true;
            for (int i = 0; i < Math.min(batch.size(), MAX_LIST_ITEMS); i++) {
                Map<String, Object> one = batch.get(i);
                Map<String, Object> op = i < operations.size() ? operations.get(i) : Map.of();
                boolean ok = bool(one.get("success"));
                allOk &= ok;
                String action = memoryAction(firstText(op.get("action")));
                String target = memoryTarget(firstText(op.get("target")));
                String message = memoryMessage(firstText(one.get("message")));
                items.add(new ToolDisplay.ListItem(
                        action == null ? "记忆操作" : action,
                        target,
                        message,
                        ok ? "success" : "failed",
                        memoryUsage(one)
                ));
            }
            return new ToolDisplay.ListView(
                    (allOk ? "批量记忆" : "批量记忆 · 部分失败") + " · " + items.size() + " 项",
                    "没有执行任何记忆操作",
                    null,
                    items,
                    batch.size() > MAX_LIST_ITEMS ? Boolean.TRUE : null
            );
        }
        String action = memoryAction(firstText(input.get("action")));
        String target = memoryTarget(firstText(input.get("target")));
        boolean success = result.containsKey("success")
                ? bool(result.get("success"))
                : (!result.containsKey("ok") || bool(result.get("ok")));
        String rawMessage = firstText(result.get("message"));
        String message = memoryMessage(rawMessage);
        String summary;
        if (!success) {
            summary = "记忆操作失败" + (rawMessage == null ? "" : " · " + capText(rawMessage, 120));
        } else {
            summary = joinSummary(action, target, message);
            if (summary == null) {
                summary = "记忆已更新";
            }
        }
        List<ToolDisplay.KeyValueField> fields = new ArrayList<>();
        if (action != null) {
            fields.add(new ToolDisplay.KeyValueField("操作", action, null, null));
        }
        if (target != null) {
            fields.add(new ToolDisplay.KeyValueField("目标", target, null, null));
        }
        if (message != null) {
            fields.add(new ToolDisplay.KeyValueField(
                    "结果", message, null, success ? null : "danger"));
        }
        String usage = memoryUsage(result);
        if (usage != null) {
            fields.add(new ToolDisplay.KeyValueField("用量", usage, null, null));
        }
        if (bool(result.get("staged"))) {
            fields.add(new ToolDisplay.KeyValueField("状态", "已暂存，等待确认后生效", null, "warning"));
        } else if (bool(result.get("no_change"))) {
            fields.add(new ToolDisplay.KeyValueField("状态", "内容无变化", null, null));
        }
        if (fields.isEmpty()) {
            return text(summary(result, text), text);
        }
        return new ToolDisplay.KeyValue(summary, fields, null);
    }

    private static String memoryAction(String action) {
        if (action == null) {
            return null;
        }
        return switch (action.toLowerCase(Locale.ROOT)) {
            case "add" -> "新增记忆";
            case "replace" -> "替换记忆";
            case "remove" -> "删除记忆";
            default -> action;
        };
    }

    private static String memoryTarget(String target) {
        if (target == null) {
            return null;
        }
        return switch (target.toLowerCase(Locale.ROOT)) {
            case "user" -> "用户画像";
            case "curated" -> "Agent 笔记";
            default -> target;
        };
    }

    private static String memoryMessage(String message) {
        if (message == null) {
            return null;
        }
        return switch (message.toLowerCase(Locale.ROOT)) {
            case "added" -> "已新增";
            case "replaced" -> "已替换";
            case "removed" -> "已删除";
            case "no_change" -> "内容无变化";
            default -> capText(message, 200);
        };
    }

    private static String memoryUsage(Map<String, Object> result) {
        Integer used = integer(result.get("used_chars"));
        Integer limit = integer(result.get("limit_chars"));
        if (used == null) {
            return null;
        }
        return limit == null ? used + " 字符" : used + " / " + limit + " 字符";
    }

    private static String joinSummary(String... parts) {
        List<String> values = new ArrayList<>();
        for (String part : parts) {
            if (part != null && !part.isBlank()) {
                values.add(part);
            }
        }
        return values.isEmpty() ? null : String.join(" · ", values);
    }

    private static ToolDisplay sessionSearch(Map<String, Object> input,
                                             Map<String, Object> result,
                                             String text) {
        String query = firstText(result.get("query"), input.get("query"));
        List<Map<String, Object>> messages = listOfMaps(result.get("messages"));
        if (!messages.isEmpty()) {
            List<ToolDisplay.ListItem> items = new ArrayList<>();
            for (int i = 0; i < Math.min(messages.size(), MAX_LIST_ITEMS); i++) {
                Map<String, Object> message = messages.get(i);
                String role = sessionRole(firstText(message.get("role")));
                String id = firstText(message.get("id"));
                boolean anchor = bool(message.get("anchor"));
                items.add(new ToolDisplay.ListItem(
                        role == null ? "消息" : role,
                        id == null ? null : "#" + id + (anchor ? " · 定位点" : ""),
                        capText(firstText(message.get("content")), MAX_SNIPPET),
                        anchor ? "in_progress" : null,
                        null
                ));
            }
            return new ToolDisplay.ListView(
                    "会话消息 · " + items.size() + " 条",
                    "没有可展示的消息",
                    null,
                    items,
                    messages.size() > MAX_LIST_ITEMS ? Boolean.TRUE : null
            );
        }
        List<Map<String, Object>> results = listOfMaps(result.get("results"));
        if (!results.isEmpty()) {
            String mode = firstText(result.get("mode"));
            List<ToolDisplay.ListItem> items = new ArrayList<>();
            for (int i = 0; i < Math.min(results.size(), MAX_LIST_ITEMS); i++) {
                Map<String, Object> hit = results.get(i);
                String title = firstText(hit.get("title"), hit.get("session_id"), "会话");
                String sessionId = firstText(hit.get("session_id"));
                String snippet = firstText(
                        hit.get("snippet"),
                        hit.get("preview"),
                        hit.get("content")
                );
                String meta = firstText(
                        hit.get("last_active_at"),
                        hit.get("search_score") == null ? null : "相关度 " + hit.get("search_score")
                );
                items.add(new ToolDisplay.ListItem(
                        title,
                        sessionId != null && !sessionId.equals(title) ? sessionId : null,
                        capText(snippet, MAX_SNIPPET),
                        null,
                        meta
                ));
            }
            boolean browse = "browse".equalsIgnoreCase(mode);
            String summary;
            if (browse) {
                summary = "最近会话 · " + items.size() + " 个";
            } else {
                summary = "搜索会话"
                        + (query == null ? "" : " · " + capText(query, 80))
                        + " · " + items.size() + " 条";
            }
            return new ToolDisplay.ListView(
                    summary,
                    browse ? "没有历史会话" : "没有找到匹配的会话记录",
                    items.isEmpty() ? (browse ? "开始新对话后这里会出现历史记录。" : "换一个更短或更具体的关键词再试。") : null,
                    items,
                    results.size() > MAX_LIST_ITEMS ? Boolean.TRUE : null
            );
        }
        String message = firstText(result.get("message"), result.get("error"));
        if (message != null) {
            return new ToolDisplay.ListView(
                    "会话检索 · 未完成",
                    message,
                    null,
                    List.of(),
                    null
            );
        }
        if (result.isEmpty() && !text.isBlank()) {
            return text(firstLine(text), text);
        }
        return new ToolDisplay.ListView(
                query == null ? "会话检索 · 0 条" : "搜索会话 · " + capText(query, 80) + " · 0 条",
                "没有找到匹配的会话记录",
                "换一个更短或更具体的关键词再试。",
                List.of(),
                null
        );
    }

    private static String sessionRole(String role) {
        if (role == null) {
            return null;
        }
        return switch (role.toLowerCase(Locale.ROOT)) {
            case "user" -> "用户";
            case "assistant" -> "助手";
            case "tool" -> "工具";
            case "system" -> "系统";
            default -> role;
        };
    }

    private static ToolDisplay runSql(Map<String, Object> input,
                                      Map<String, Object> result,
                                      String text,
                                      Object artifacts,
                                      boolean failed) {
        String sql = firstText(result.get("sql"), input.get("sql"));
        boolean dryRun = bool(result.get("dryRun"));
        String hint = firstText(result.get("hint"));
        if (failed && !dryRun && listOfMaps(result.get("columns")).isEmpty()) {
            String message = firstText(result.get("message"), result.get("error"));
            return text(message == null ? summary(result, text) : firstLine(message), text);
        }
        if (dryRun) {
            List<String> planRows = cappedStrings(result.get("planRows"), 20);
            String summary = hint == null ? "执行计划已生成" : capText(hint, 160);
            return new ToolDisplay.Table(
                    summary,
                    List.of(),
                    List.of(),
                    planRows.size(),
                    bool(result.get("planTruncated")) ? Boolean.TRUE : null,
                    null,
                    hint,
                    planRows.isEmpty() ? null : planRows
            );
        }
        List<Map<String, Object>> rawColumns = listOfMaps(result.get("columns"));
        List<ToolDisplay.TableColumn> columns = new ArrayList<>();
        List<String> columnNames = new ArrayList<>();
        for (int i = 0; i < Math.min(rawColumns.size(), 12); i++) {
            Map<String, Object> column = rawColumns.get(i);
            String name = firstText(column.get("name"), column.get("id"), "列" + (i + 1));
            columns.add(new ToolDisplay.TableColumn(
                    name,
                    firstText(column.get("type"), column.get("dataType"))
            ));
            columnNames.add(name);
        }
        List<Map<String, Object>> rawRows = listOfMaps(result.get("rows"));
        List<List<String>> rows = new ArrayList<>();
        for (int i = 0; i < Math.min(rawRows.size(), 8); i++) {
            Map<String, Object> row = rawRows.get(i);
            List<String> cells = new ArrayList<>(columnNames.size());
            for (String name : columnNames) {
                cells.add(cellText(row.get(name)));
            }
            rows.add(cells);
        }
        Integer rowCount = integer(result.get("rowCount"));
        if (rowCount == null) {
            rowCount = rawRows.size();
        }
        boolean truncated = bool(result.get("truncated"));
        String csvPath = firstText(result.get("csvPath"), result.get("csv_path"));
        ToolDisplay.FileRef file = null;
        if (csvPath != null) {
            file = new ToolDisplay.FileRef(baseName(csvPath), csvPath, "text/csv", null, null);
        } else if (artifacts != null) {
            List<ToolDisplay.FileRef> refs = fileRefs(artifacts);
            if (!refs.isEmpty()) {
                file = refs.get(0);
            }
        }
        if (columns.isEmpty() && file == null && hint == null && sql == null) {
            return text(summary(result, text), text);
        }
        String summary;
        if (rowCount == 0) {
            summary = "查询成功 · 没有数据";
        } else {
            summary = "查询成功 · " + rowCount + " 行"
                    + (truncated ? " · 已截断" : "");
        }
        return new ToolDisplay.Table(
                summary,
                columns,
                rows,
                rowCount,
                truncated ? Boolean.TRUE : null,
                file,
                hint,
                null
        );
    }

    private static String cellText(Object value) {
        if (value == null) {
            return "—";
        }
        String text;
        if (value instanceof CharSequence chars) {
            text = chars.toString();
        } else if (value instanceof Number || value instanceof Boolean) {
            text = String.valueOf(value);
        } else {
            try {
                text = JSON.toJSONString(value);
            } catch (RuntimeException ignored) {
                text = String.valueOf(value);
            }
        }
        text = text.replace('\n', ' ').trim();
        return text.length() > 80 ? text.substring(0, 79) + "…" : text;
    }

    private static ToolDisplay uiComponents(Map<String, Object> result, String text) {
        List<ToolDisplay.ListItem> items = new ArrayList<>();
        String category = null;
        for (String rawLine : text.split("\n")) {
            String line = rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("#")) {
                category = line.replaceFirst("^#+\\s*", "").trim();
                continue;
            }
            if (!line.contains("(")) {
                continue;
            }
            String name = line.substring(0, line.indexOf('(')).trim();
            if (name.isEmpty()) {
                continue;
            }
            items.add(new ToolDisplay.ListItem(
                    name,
                    category,
                    capText(line, MAX_SNIPPET),
                    null,
                    null
            ));
            if (items.size() >= MAX_LIST_ITEMS) {
                break;
            }
        }
        if (items.isEmpty()) {
            return text(summary(result, text), text);
        }
        return new ToolDisplay.ListView(
                "UI 组件目录 · " + items.size() + " 个组件",
                "暂无可用组件",
                null,
                items,
                null
        );
    }

    private static List<String> columnIds(List<Map<String, Object>> columns) {
        List<String> ids = new ArrayList<>();
        for (Map<String, Object> column : columns) {
            String id = firstText(column.get("id"), column.get("name"), column.get("columnId"));
            if (id != null) {
                ids.add(id);
            }
        }
        return ids;
    }

    private static String joinValues(Object raw, int limit) {
        List<String> values = cappedStrings(raw, limit);
        return values.isEmpty() ? null : String.join("、", values);
    }

    private static List<String> cappedStrings(Object raw, int limit) {
        List<String> values = new ArrayList<>();
        if (raw == null) {
            return values;
        }
        Iterable<?> iterable = raw instanceof Iterable<?> items ? items : List.of(raw);
        for (Object item : iterable) {
            if (item == null) {
                continue;
            }
            String value = String.valueOf(item).trim();
            if (!value.isEmpty()) {
                values.add(value);
            }
            if (values.size() >= limit) {
                break;
            }
        }
        return values;
    }

    private static ToolDisplay.Read read(Map<String, Object> input,
                                         Map<String, Object> result,
                                         String text) {
        // 文件身份统一 homePath（Home 相对逻辑路径）；filePath 是 cwd 相对
        // 的 Agent 可见路径，只作旧结果回放兜底，展示层不拿它拼 URL/猜目录。
        String path = firstText(
                result.get("homePath"),
                result.get("filePath"),
                input.get("file_path")
        );
        String content = firstText(result.get("content"), result.get("text"));
        String message = firstText(result.get("message"), result.get("notice"),
                "image".equals(firstText(result.get("type"))) ? result.get("mimeType") : null);
        String snippet = content == null ? null : cap(content, MAX_SNIPPET);
        String notice = snippet == null ? message : null;
        if (path == null && snippet == null && notice == null) {
            return null;
        }
        return new ToolDisplay.Read(path, snippet, notice);
    }

    private static ToolDisplay fileDiff(Map<String, Object> input,
                                        Map<String, Object> result,
                                        String text,
                                        boolean truncated) {
        String path = firstText(
                result.get("homePath"),
                result.get("filePath"),
                input.get("file_path")
        );
        String patch = null;
        Object structuredPatch = result.get("structuredPatch");
        if (structuredPatch instanceof List<?> hunks && !hunks.isEmpty()) {
            patch = org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceStructuredPatch
                    .toUnifiedDiff(StringUtils.defaultString(path, "file"), hunks);
        }
        if (patch == null && "create".equals(firstText(result.get("type")))) {
            patch = syntheticWritePatch(path, result);
        }
        if (patch == null && path == null) {
            return text(summary(result, text), text);
        }
        int additions = number(result.get("additions"), result.get("added"));
        int deletions = number(result.get("deletions"), result.get("removed"));
        if (additions == 0 && deletions == 0 && patch != null) {
            for (String line : patch.split("\n")) {
                if (line.startsWith("+") && !line.startsWith("+++")) {
                    additions++;
                } else if (line.startsWith("-") && !line.startsWith("---")) {
                    deletions++;
                }
            }
        }
        boolean patchTruncated = truncated
                || (patch != null && patch.length() > MAX_PATCH);
        if (patch != null && patch.length() > MAX_PATCH) {
            patch = patch.substring(0, MAX_PATCH);
        }
        return new ToolDisplay.FileDiff(path, additions, deletions, patch, patchTruncated);
    }

    private static String syntheticWritePatch(String path, Map<String, Object> result) {
        if (path == null) {
            return null;
        }
        String content = firstText(result.get("content"));
        if (content == null) {
            return null;
        }
        String[] lines = content.split("\n", -1);
        StringBuilder patch = new StringBuilder();
        patch.append("--- a/").append(path).append('\n');
        patch.append("+++ b/").append(path).append('\n');
        patch.append("@@ -0,0 +1,").append(lines.length).append(" @@\n");
        for (String line : lines) {
            patch.append('+').append(line).append('\n');
        }
        return patch.toString();
    }

    private static ToolDisplay execCommand(Map<String, Object> input,
                                           Map<String, Object> result,
                                           String text,
                                           boolean failed) {
        String command = firstText(
                input.get("command"), input.get("cmd"), input.get("script"), result.get("command")
        );
        String output = shellOutput(result, text, failed);
        boolean truncated = shellTruncated(result, output);
        boolean bufferTruncated = bool(result.get("buffer_truncated"));
        output = capOutput(output);
        return new ToolDisplay.ExecCommand(
                command,
                output,
                firstText(result.get("session_id"), result.get("sessionId")),
                firstText(result.get("status")),
                exitCode(result),
                firstText(input.get("cwd"), result.get("cwd")),
                bool(result.get("pty")) || bool(input.get("tty")) ? Boolean.TRUE : null,
                truncated || bufferTruncated ? Boolean.TRUE : null,
                bufferTruncated ? Boolean.TRUE : null
        );
    }

    private static ToolDisplay writeStdin(Map<String, Object> input,
                                          Map<String, Object> result,
                                          String text,
                                          boolean failed) {
        String output = shellOutput(result, text, failed);
        boolean truncated = shellTruncated(result, output);
        boolean bufferTruncated = bool(result.get("buffer_truncated"));
        output = capOutput(output);
        return new ToolDisplay.WriteStdin(
                firstText(input.get("session_id"), result.get("session_id"), result.get("sessionId")),
                firstText(input.get("command_id"), result.get("command_id"), result.get("commandId")),
                rawText(input.get("chars")),
                output,
                firstText(result.get("status")),
                exitCode(result),
                truncated || bufferTruncated ? Boolean.TRUE : null,
                bufferTruncated ? Boolean.TRUE : null
        );
    }

    private static ToolDisplay codeExecution(Map<String, Object> input,
                                             Map<String, Object> result,
                                             String text,
                                             boolean failed) {
        String stdout = finalDisplayText(firstText(result.get("stdout"), result.get("output")));
        String stderr = finalDisplayText(firstText(result.get("stderr"), result.get("error")));
        String resultText = finalDisplayText(result.get("result"));
        if (stderr == null && stdout == null && resultText == null) {
            // 结果只剩 observation 文本时也要有详情输出；业务结果（断言失败）
            // 不再是 failed，不能只在 failed 时回退文本，否则详情显示“没有输出”。
            stderr = finalDisplayText(firstText(result.get("message"),
                    text != null && !text.stripLeading().startsWith("{") ? text : null));
        }
        boolean truncated = bool(result.get("truncated"))
                || bool(result.get("timed_out"))
                || anyLong(rawText(input.get("source")), stdout, stderr, resultText);
        Integer exitCode = integer(
                result.get("exit_code"), result.get("returncode"), result.get("exitCode"));
        if (exitCode == null && "error".equals(firstText(result.get("status")))) {
            // 历史行没有退出码字段：status=error 的业务结果按 1 展示中性退出码。
            String errorType = firstText(result.get("error_type"), result.get("errorType"));
            if (errorType == null || "runtime".equals(errorType) || "syntax".equals(errorType)) {
                exitCode = 1;
            }
        }
        return new ToolDisplay.CodeExecution(
                sourceText(input.get("source")),
                firstText(input.get("workspaceFile"), input.get("workspace_file")),
                tail(stdout),
                tail(stderr),
                resultText,
                firstText(result.get("status"), failed ? "failed" : "completed"),
                truncated ? Boolean.TRUE : null,
                exitCode
        );
    }

    private static ToolDisplay codeMode(Map<String, Object> input,
                                        Map<String, Object> result,
                                        String text,
                                        boolean failed) {
        String resultText = finalDisplayText(result.get("result"));
        String logs = joinLines(result.get("logs"));
        boolean truncated = bool(result.get("truncated"))
                || anyLong(rawText(input.get("source")), logs, resultText);
        int failureCount = listOfMaps(result.get("failures")).size();
        Integer failedCalls = integer(result.get("failed_calls"), result.get("failedCalls"));
        if (failedCalls == null && failureCount > 0) {
            failedCalls = failureCount;
        }
        return new ToolDisplay.CodeMode(
                sourceText(input.get("source")),
                firstText(input.get("workspaceFile"), input.get("workspace_file")),
                resultText,
                capOutput(logs),
                integer(result.get("tool_calls"), result.get("toolCalls")),
                failedCalls,
                failed ? "failed" : firstText(result.get("status"), "completed"),
                truncated ? Boolean.TRUE : null
        );
    }

    private static ToolDisplay hostCli(Map<String, Object> input,
                                       Map<String, Object> result,
                                       String text,
                                       boolean failed) {
        String stdout = firstText(result.get("stdout"), result.get("output"));
        String stderr = firstText(result.get("stderr"), result.get("error"));
        if (stderr == null && failed) {
            stderr = firstText(result.get("message"), text);
        }
        boolean truncated = bool(result.get("truncated"))
                || bool(result.get("timed_out"))
                || anyLong(stdout, stderr);
        String status = failed
                ? "failed"
                : bool(result.get("timed_out")) ? "timed_out" : "completed";
        return new ToolDisplay.HostCli(
                firstText(input.get("tool"), result.get("tool")),
                stringItems(input.get("args")),
                tail(stdout),
                tail(stderr),
                exitCode(result),
                status,
                truncated ? Boolean.TRUE : null
        );
    }

    private static String shellOutput(Map<String, Object> result,
                                      String text,
                                      boolean failed) {
        String output = firstText(
                result.get("output"),
                result.get("stdout"),
                result.get("stderr")
        );
        if (failed) {
            return firstText(
                    result.get("stderr"),
                    result.get("error"),
                    result.get("message"),
                    output,
                    text
            );
        }
        return output;
    }

    private static boolean shellTruncated(Map<String, Object> result, String output) {
        return bool(result.get("truncated"))
                || bool(result.get("timed_out"))
                || (output != null && output.length() > MAX_TEXT);
    }

    private static Integer exitCode(Map<String, Object> result) {
        return integer(
                result.get("exit_code"),
                result.get("command_exit_code"),
                result.get("exitCode")
        );
    }

    private static String rawText(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String sourceText(Object value) {
        String source = rawText(value);
        if (source == null || source.isBlank()) {
            return null;
        }
        return source.length() > MAX_TEXT ? source.substring(0, MAX_TEXT) : source;
    }

    private static String capOutput(String value) {
        if (value == null || value.length() <= MAX_TEXT) {
            return value;
        }
        return value.substring(0, MAX_TEXT);
    }

    private static boolean anyLong(String... values) {
        for (String value : values) {
            if (value != null && value.length() > MAX_TEXT) {
                return true;
            }
        }
        return false;
    }

    private static String joinLines(Object raw) {
        List<String> lines = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item != null) {
                    lines.add(String.valueOf(item));
                }
            }
        } else if (raw != null) {
            lines.add(String.valueOf(raw));
        }
        String joined = String.join("\n", lines);
        return joined.isBlank() ? null : joined;
    }

    private static List<String> stringItems(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return null;
        }
        List<String> items = new ArrayList<>();
        for (Object item : list) {
            if (item != null) {
                items.add(String.valueOf(item));
            }
        }
        return items.isEmpty() ? null : items;
    }

    /**
     * workspace_grep / glob / list → 结构化条目列表。
     *
     * <p>结果信封是平铺字段（{@code {tool, ok, filenames/content/entries,
     * numFiles/numLines/numMatches, truncated}}），个别旧帧把字段包在
     * {@code data} 里，这里一并解开。此前只取 pattern/path，filenames /
     * content / 计数全丢，前端展开只能看原始 JSON。</p>
     */
    private static ToolDisplay search(String normalized,
                                      Map<String, Object> input,
                                      Map<String, Object> result) {
        Map<String, Object> data = searchResultData(result);
        String path = firstText(input.get("path"), input.get("cwd"), data.get("path"));
        if ("workspace_list".equals(normalized)
                || "list".equals(normalized)
                || "ls".equals(normalized)) {
            return searchList(path, data);
        }
        if ("workspace_glob".equals(normalized) || "glob".equals(normalized)) {
            String pattern = firstText(input.get("pattern"), input.get("glob"), input.get("query"));
            if (pattern != null) {
                return searchFiles("find", pattern, path, data);
            }
            return searchList(path, data);
        }
        if ("workspace_grep".equals(normalized) || "grep".equals(normalized)) {
            String pattern = firstText(input.get("pattern"), input.get("query"));
            return searchGrep(pattern, path, data);
        }
        String query = firstText(
                input.get("search_query"),
                input.get("searchQuery"),
                input.get("query"),
                input.get("pattern"),
                input.get("path"),
                input.get("url"),
                input.get("prompt"),
                input.get("target"),
                input.get("name"),
                data.get("query"),
                data.get("url")
        );
        // 通用 search 若也带了 filenames/entries，同样结构化，不退回 JSON。
        if (data.containsKey("filenames") || data.containsKey("files")) {
            return searchFiles("find", query, path, data);
        }
        if (data.containsKey("entries")) {
            return searchList(path, data);
        }
        return new ToolDisplay.Search("find", query, null, null, null, null, null);
    }

    private static Map<String, Object> searchResultData(Map<String, Object> result) {
        Map<String, Object> nested = asMap(result.get("data"));
        if (nested == null || nested.isEmpty()) {
            return result;
        }
        Map<String, Object> merged = new LinkedHashMap<>(nested);
        result.forEach((key, value) -> {
            if (!"data".equals(key)) {
                merged.putIfAbsent(key, value);
            }
        });
        return merged;
    }

    /** workspace_list：entries[{type,path,bytes}]。 */
    private static ToolDisplay searchList(String path, Map<String, Object> data) {
        if (!data.containsKey("entries")) {
            return new ToolDisplay.Search("list", null, path, null, null, null, null);
        }
        List<Map<String, Object>> entries = listOfMaps(data.get("entries"));
        List<ToolDisplay.SearchItem> items = new ArrayList<>();
        for (Map<String, Object> entry : entries) {
            if (items.size() >= MAX_LIST_ITEMS) {
                break;
            }
            String entryPath = firstText(entry.get("path"), entry.get("name"));
            if (entryPath == null) {
                continue;
            }
            items.add(new ToolDisplay.SearchItem(
                    cap(entryPath, 300),
                    null,
                    null,
                    firstText(entry.get("type")),
                    longNumber(entry.get("bytes"), entry.get("size")),
                    null));
        }
        boolean truncated = bool(data.get("truncated")) || entries.size() > items.size();
        return new ToolDisplay.Search(
                "list", null, path, items, entries.size(), null,
                truncated ? Boolean.TRUE : null);
    }

    /** workspace_glob / grep files_with_matches：filenames[] + numFiles。 */
    private static ToolDisplay searchFiles(String mode,
                                           String query,
                                           String path,
                                           Map<String, Object> data) {
        List<String> filenames = searchFilenames(data);
        if (filenames == null) {
            return new ToolDisplay.Search(mode, query, path, null, null, null, null);
        }
        List<ToolDisplay.SearchItem> items = new ArrayList<>();
        for (String filename : filenames) {
            if (items.size() >= MAX_LIST_ITEMS) {
                break;
            }
            items.add(new ToolDisplay.SearchItem(
                    cap(filename, 300), null, null, null, null, null));
        }
        Integer total = integer(data.get("numFiles"), data.get("totalCount"),
                data.get("count"));
        int totalCount = total == null ? filenames.size() : Math.max(total, filenames.size());
        boolean truncated = bool(data.get("truncated")) || totalCount > items.size();
        return new ToolDisplay.Search(
                mode, query, path, items, totalCount,
                integer(data.get("numMatches")),
                truncated ? Boolean.TRUE : null);
    }

    /**
     * workspace_grep 三种 output_mode：
     * files_with_matches 走 filenames；content 是 {@code path:line:text}
     * 逐行文本；count 是 {@code path:count} 逐行文本。
     */
    private static ToolDisplay searchGrep(String pattern,
                                          String path,
                                          Map<String, Object> data) {
        String outputMode = firstText(data.get("mode"));
        String content = data.get("content") instanceof CharSequence text
                ? text.toString() : null;
        if (content != null && ("content".equals(outputMode) || "count".equals(outputMode))) {
            List<ToolDisplay.SearchItem> items = new ArrayList<>();
            int lineCount = 0;
            for (String rawLine : content.split("\r?\n")) {
                if (rawLine.isBlank()) {
                    continue;
                }
                lineCount++;
                if (items.size() < MAX_LIST_ITEMS) {
                    items.add("count".equals(outputMode)
                            ? parseGrepCountLine(rawLine)
                            : parseGrepContentLine(rawLine));
                }
            }
            Integer total = integer(data.get("numLines"));
            int totalCount = total == null ? lineCount : Math.max(total, lineCount);
            boolean truncated = bool(data.get("truncated")) || totalCount > items.size();
            return new ToolDisplay.Search(
                    "find", pattern, path, items, totalCount,
                    integer(data.get("numMatches")),
                    truncated ? Boolean.TRUE : null);
        }
        return searchFiles("find", pattern, path, data);
    }

    /** {@code path:line:text}；路径本身可含冒号（盘符），从右侧找行号段。 */
    private static ToolDisplay.SearchItem parseGrepContentLine(String rawLine) {
        java.util.regex.Matcher matcher = GREP_CONTENT_LINE.matcher(rawLine);
        if (matcher.matches()) {
            return new ToolDisplay.SearchItem(
                    cap(matcher.group(1), 300),
                    integer(matcher.group(2)),
                    cap(matcher.group(3).trim(), 300),
                    null, null, null);
        }
        int colon = rawLine.indexOf(':');
        if (colon > 0) {
            return new ToolDisplay.SearchItem(
                    cap(rawLine.substring(0, colon), 300), null,
                    cap(rawLine.substring(colon + 1).trim(), 300),
                    null, null, null);
        }
        return new ToolDisplay.SearchItem(cap(rawLine, 300), null, null, null, null, null);
    }

    /** {@code path:count}，计数在最后一个冒号之后。 */
    private static ToolDisplay.SearchItem parseGrepCountLine(String rawLine) {
        int colon = rawLine.lastIndexOf(':');
        if (colon > 0) {
            Integer count = integer(rawLine.substring(colon + 1).trim());
            if (count != null) {
                return new ToolDisplay.SearchItem(
                        cap(rawLine.substring(0, colon), 300),
                        null, null, null, null, count);
            }
        }
        return new ToolDisplay.SearchItem(cap(rawLine, 300), null, null, null, null, null);
    }

    /** filenames / files 字符串数组；键不存在返回 null（结果未回），空数组原样保留。 */
    private static List<String> searchFilenames(Map<String, Object> data) {
        Object raw = data.containsKey("filenames") ? data.get("filenames") : data.get("files");
        if (raw == null) {
            return null;
        }
        List<?> list = asList(raw);
        if (list == null) {
            return null;
        }
        List<String> filenames = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                String name = firstText(map.get("path"), map.get("name"), map.get("filename"));
                if (name != null) {
                    filenames.add(name);
                }
            } else if (item != null && !String.valueOf(item).isBlank()) {
                filenames.add(String.valueOf(item).trim());
            }
        }
        return filenames;
    }

    private static ToolDisplay webSearch(Map<String, Object> input,
                                         Map<String, Object> result) {
        String query = firstText(
                input.get("query"),
                input.get("search_query"),
                input.get("searchQuery"),
                result.get("query")
        );
        Double durationSec = decimal(result.get("durationSec"), result.get("duration_sec"));
        List<Map<String, Object>> rawHits = listOfMaps(result.get("hits"));
        if (rawHits.isEmpty()) {
            rawHits = listOfMaps(result.get("results"));
        }
        List<ToolDisplay.WebSearchHit> hits = new ArrayList<>();
        for (Map<String, Object> rawHit : rawHits) {
            if (hits.size() >= MAX_SOURCES) {
                break;
            }
            String url = firstText(rawHit.get("url"), rawHit.get("link"), rawHit.get("href"));
            String title = firstText(rawHit.get("title"), rawHit.get("name"), url);
            if (StringUtils.isBlank(title) && StringUtils.isBlank(url)) {
                continue;
            }
            String faviconUrl = httpUrl(firstText(rawHit.get("faviconUrl"), rawHit.get("favicon")));
            String publishedDate = validPublishedDate(firstText(
                    rawHit.get("publishedDate"), rawHit.get("published_date")));
            List<String> imageUrls = imageUrls(rawHit.get("images"));
            hits.add(new ToolDisplay.WebSearchHit(
                    title,
                    url,
                    domainOf(url),
                    faviconUrl,
                    publishedDate,
                    imageUrls));
        }
        return new ToolDisplay.WebSearch(query, durationSec, hits);
    }

    private static String httpUrl(String raw) {
        if (StringUtils.isBlank(raw)) {
            return null;
        }
        String candidate = raw.trim();
        if (candidate.startsWith("//")) {
            candidate = "https:" + candidate;
        }
        try {
            URI uri = URI.create(candidate);
            String scheme = uri.getScheme();
            if (scheme == null
                    || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                    || StringUtils.isBlank(uri.getHost())) {
                return null;
            }
            return uri.toString();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String domainOf(String url) {
        if (StringUtils.isBlank(url)) {
            return null;
        }
        String candidate = url.trim();
        if (!candidate.contains("://")) {
            candidate = "https://" + candidate;
        }
        try {
            String host = URI.create(candidate).getHost();
            if (StringUtils.isBlank(host)) {
                return null;
            }
            String normalized = host.toLowerCase(Locale.ROOT);
            return normalized.startsWith("www.") ? normalized.substring(4) : normalized;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static ToolDisplay webFetch(Map<String, Object> input,
                                        Map<String, Object> result) {
        String url = firstText(
                result.get("url"),
                input.get("url"),
                input.get("uri"),
                input.get("target")
        );
        Long durationMs = longNumber(result.get("durationMs"), result.get("duration_ms"));
        return new ToolDisplay.WebFetch(url, domainOf(url), durationMs);
    }

    private static ToolDisplay todo(Map<String, Object> input,
                                    Map<String, Object> result) {
        List<ToolDisplay.TodoStep> steps = todoSteps(result);
        if (steps.isEmpty()) {
            steps = todoSteps(input);
        }
        return new ToolDisplay.Todo(steps);
    }

    private static List<ToolDisplay.TodoStep> todoSteps(Map<String, Object> source) {
        if (source == null || source.isEmpty()) {
            return List.of();
        }
        List<?> collection = null;
        for (String key : List.of("todos", "tasks", "plan", "steps", "items")) {
            collection = asList(source.get(key));
            if (collection != null) {
                break;
            }
        }
        if (collection == null || collection.isEmpty()) {
            return List.of();
        }
        List<ToolDisplay.TodoStep> steps = new ArrayList<>();
        for (int index = 0; index < collection.size() && steps.size() < MAX_STEPS; index++) {
            Object raw = collection.get(index);
            if (raw instanceof CharSequence text) {
                String title = text.toString().trim();
                if (!title.isEmpty()) {
                    steps.add(new ToolDisplay.TodoStep(
                            title,
                            title,
                            index == 0 ? "in_progress" : "pending"
                    ));
                }
                continue;
            }
            Map<String, Object> item = asMap(raw);
            if (item == null) {
                continue;
            }
            String title = firstText(
                    item.get("content"),
                    item.get("subject"),
                    item.get("step"),
                    item.get("title"),
                    item.get("text"),
                    item.get("activeForm")
            );
            String status = normalizeTodoStatus(item.get("status"));
            if (title == null || status == null) {
                continue;
            }
            String id = firstText(item.get("id"), title);
            steps.add(new ToolDisplay.TodoStep(id, title, status));
        }
        return steps;
    }

    private static String normalizeTodoStatus(Object raw) {
        if (raw == null) {
            return null;
        }
        String status = String.valueOf(raw).trim().toLowerCase(Locale.ROOT).replace('-', '_');
        return switch (status) {
            case "pending", "in_progress", "completed" -> status;
            case "inprogress" -> "in_progress";
            case "done" -> "completed";
            default -> null;
        };
    }

    private static ToolDisplay taskStop(Map<String, Object> input,
                                        Map<String, Object> result) {
        String taskId = firstText(
                input.get("agent_id"),
                input.get("session_id"),
                input.get("task_id"),
                input.get("shell_id"),
                result.get("task_id"),
                result.get("agentId"),
                result.get("sessionId"),
                result.get("taskId")
        );
        String taskType = firstText(result.get("task_type"), result.get("taskType"));
        String command = firstText(result.get("command"));
        String message = firstText(result.get("message"), result.get("error"));
        if (message != null && taskId != null) {
            String target = StringUtils.defaultIfBlank(command, taskType);
            if (target != null
                    && message.equals("Successfully stopped task: " + taskId + " (" + target + ")")) {
                message = "Successfully stopped task: " + taskId;
            }
        }
        boolean truncated = false;
        if (message != null && message.length() > MAX_TEXT) {
            message = message.substring(0, MAX_TEXT);
            truncated = true;
        }
        return new ToolDisplay.TaskStop(
                taskId,
                taskType,
                command,
                message,
                truncated ? Boolean.TRUE : null
        );
    }

    private static ToolDisplay message(Map<String, Object> input,
                                       Map<String, Object> result,
                                       boolean running,
                                       boolean failed) {
        String to = capText(firstText(
                input.get("to"), input.get("target"), input.get("agent_id")
        ), 200);
        String summary = capText(firstText(
                input.get("summary"), input.get("title")
        ), MAX_SNIPPET);
        String message = capText(firstText(
                input.get("message"), input.get("content"), input.get("text")
        ), MAX_SNIPPET);
        String resultStatus = firstText(result.get("status"));
        String delivery = firstText(result.get("delivery"));
        String status;
        if (failed
                || "failed".equalsIgnoreCase(resultStatus)
                || "error".equalsIgnoreCase(resultStatus)) {
            status = "failed";
        } else if (delivery != null) {
            status = delivery;
        } else if (resultStatus != null) {
            status = resultStatus;
        } else {
            status = running ? "running" : null;
        }
        String error = firstText(result.get("error"));
        if (error == null && failed) {
            error = firstText(result.get("message"));
        }
        String resultMessage = capText(firstText(result.get("message")), MAX_SNIPPET);
        return new ToolDisplay.Message(
                to,
                summary,
                message,
                capText(status, 120),
                capText(error, MAX_SNIPPET),
                resultMessage
        );
    }

    private static ToolDisplay planGuidance(Map<String, Object> result, String text) {
        String markdown = firstText(
                result.get("instructions"),
                result.get("markdown"),
                result.get("text"),
                result.get("content"),
                result.get("output"),
                result.get("message")
        );
        if (markdown == null && result.isEmpty() && StringUtils.isNotBlank(text)) {
            markdown = text;
        }
        return new ToolDisplay.PlanGuidance(capText(markdown, MAX_TEXT));
    }

    private static ToolDisplay plan(Map<String, Object> input,
                                    Map<String, Object> result,
                                    String text) {
        String markdown = firstText(
                input.get("plan"),
                input.get("markdown"),
                input.get("text"),
                input.get("content")
        );
        String planFilePath = firstText(
                input.get("planFilePath"),
                input.get("plan_path"),
                input.get("filePath")
        );
        if (markdown == null) {
            markdown = firstText(
                    result.get("plan"),
                    result.get("markdown"),
                    result.get("text"),
                    result.get("content"),
                    result.get("planContent")
            );
        }
        if (planFilePath == null) {
            planFilePath = firstText(
                    result.get("planFilePath"),
                    result.get("plan_path"),
                    result.get("filePath")
            );
        }
        if (markdown == null && result.isEmpty() && StringUtils.isNotBlank(text)) {
            markdown = text;
        }
        return new ToolDisplay.Plan(
                capText(markdown, MAX_TEXT),
                capText(planFilePath, 400)
        );
    }

    private static ToolDisplay askUser(Map<String, Object> input,
                                       Map<String, Object> result,
                                       boolean running,
                                       boolean failed) {
        List<?> rawQuestions = asList(input.get("questions"));
        if (rawQuestions == null) {
            rawQuestions = asList(result.get("questions"));
        }
        Object answers = result.get("answers");
        List<ToolDisplay.AskQuestion> questions = new ArrayList<>();
        if (rawQuestions != null) {
            for (int index = 0; index < rawQuestions.size() && questions.size() < MAX_STEPS; index++) {
                Map<String, Object> item = asMap(rawQuestions.get(index));
                if (item == null) {
                    continue;
                }
                String question = firstText(
                        item.get("question"), item.get("text"), item.get("prompt")
                );
                if (question == null) {
                    continue;
                }
                String id = firstText(item.get("id"), item.get("header"), question);
                String answer = answerFor(answers, result, question, id, index);
                questions.add(new ToolDisplay.AskQuestion(id, capText(question, MAX_SNIPPET), answer));
            }
        }
        boolean autoContinued = bool(result.get("autoContinued"));
        if (!autoContinued && !running && !failed && answers instanceof Map<?, ?> map && map.isEmpty()) {
            autoContinued = true;
        }
        return new ToolDisplay.AskUser(questions, autoContinued ? Boolean.TRUE : null);
    }

    private static String answerFor(Object answers,
                                    Map<String, Object> result,
                                    String question,
                                    String id,
                                    int index) {
        Object value = null;
        if (answers instanceof Map<?, ?> map) {
            value = map.get(question);
            if (value == null) {
                value = map.get("q_" + index);
            }
            if (value == null && id != null) {
                value = map.get(id);
            }
            if (value == null) {
                value = map.get(String.valueOf(index));
            }
        } else if (answers instanceof List<?> list && index < list.size()) {
            value = list.get(index);
        } else if (answers == null) {
            value = result.get("answer");
        }
        if (value instanceof Map<?, ?> map) {
            value = firstText(map.get("answer"), map.get("label"), map.get("value"));
        }
        if (value instanceof List<?> list) {
            List<String> parts = new ArrayList<>();
            for (Object item : list) {
                if (item != null && StringUtils.isNotBlank(String.valueOf(item))) {
                    parts.add(String.valueOf(item).trim());
                }
            }
            return parts.isEmpty() ? null : capText(String.join("，", parts), MAX_SNIPPET);
        }
        if (Boolean.TRUE.equals(value)) {
            return "已回答";
        }
        return capText(firstText(value), MAX_SNIPPET);
    }

    private static ToolDisplay skill(Map<String, Object> input,
                                     Map<String, Object> result,
                                     String text) {
        String name = firstText(
                input.get("name"), input.get("skill"), result.get("name")
        );
        String args = firstText(
                input.get("args"),
                input.get("arg"),
                input.get("file_path"),
                input.get("path"),
                input.get("prompt"),
                input.get("input")
        );
        String output = firstText(
                result.get("content"),
                result.get("output"),
                result.get("text"),
                result.get("message"),
                result.get("rawOutput"),
                result.get("result")
        );
        if (output == null && result.isEmpty() && StringUtils.isNotBlank(text)) {
            output = text;
        }
        boolean truncated = bool(result.get("truncated"));
        if (output != null && output.length() > MAX_TEXT) {
            output = output.substring(0, MAX_TEXT);
            truncated = true;
        }
        return new ToolDisplay.Skill(
                capText(name, 200),
                capText(args, MAX_SNIPPET),
                output,
                truncated ? Boolean.TRUE : null
        );
    }

    private static ToolDisplay browser(Map<String, Object> input,
                                       Map<String, Object> result,
                                       Map<String, Object> stage,
                                       String text,
                                       boolean failed) {
        Map<String, Object> source = stage.isEmpty() ? result : merge(result, stage);
        Map<String, Object> detail = asMap(source.get("detail"));
        if (detail != null && !detail.isEmpty()) {
            source = merge(detail, source);
        }
        Map<String, Object> stdoutMap = asMap(source.get("stdout"));
        if (stdoutMap != null && !stdoutMap.isEmpty()) {
            source = merge(stdoutMap, source);
        }
        String url = firstText(source.get("url"), source.get("currentUrl"), source.get("pageUrl"));
        String title = firstText(source.get("title"), source.get("pageTitle"));
        String tree = firstText(source.get("tree"));
        String summary = firstText(
                source.get("summary"),
                source.get("action"),
                source.get("message"),
                source.get("intent"),
                source.get("description")
        );
        if (summary == null && tree != null) {
            summary = firstLine(tree);
        }
        if (summary == null) {
            String stdout = firstText(source.get("stdout"));
            if (stdout != null && !looksLikeJson(stdout)) {
                summary = firstLine(stdout);
            }
        }
        if (summary != null && looksLikeJson(summary)) {
            summary = null;
        }
        String command = browserCommand(input);
        String output = browserOutput(result, stage, text, failed);
        List<ToolDisplay.Step> steps = new ArrayList<>();
        for (Map<String, Object> item : listOfMaps(source.get("steps"))) {
            String goal = firstText(item.get("goal"), item.get("action"), item.get("description"));
            if (goal == null) {
                continue;
            }
            steps.add(new ToolDisplay.Step(goal, firstText(item.get("status"))));
            if (steps.size() >= MAX_STEPS) {
                break;
            }
        }
        if (url == null && title == null && summary == null && steps.isEmpty()
                && StringUtils.isBlank(command) && StringUtils.isBlank(output)) {
            return new ToolDisplay.Text("浏览器操作完成", "");
        }
        return new ToolDisplay.Browser(
                url,
                title,
                summary,
                command,
                output,
                steps.isEmpty() ? null : steps
        );
    }

    private static String browserCommand(Map<String, Object> input) {
        if (input == null || input.isEmpty()) {
            return null;
        }
        List<String> args = stringItems(input.get("args"));
        if (args.isEmpty()) {
            String raw = firstText(input.get("command"), input.get("cmd"));
            return StringUtils.trimToNull(raw);
        }
        List<String> parts = new ArrayList<>();
        String tool = firstText(input.get("tool"));
        if (tool != null) {
            parts.add(tool);
        }
        for (String arg : args) {
            parts.add(quoteShellArg(arg));
        }
        return String.join(" ", parts);
    }

    private static String quoteShellArg(String value) {
        if (StringUtils.isBlank(value)) {
            return "\"\"";
        }
        if (value.matches("[A-Za-z0-9_./:=@%+,-]+")) {
            return value;
        }
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static String browserOutput(Map<String, Object> result,
                                        Map<String, Object> stage,
                                        String text,
                                        boolean failed) {
        Map<String, Object> source = merge(result, stage);
        Map<String, Object> detail = asMap(source.get("detail"));
        if (detail != null && !detail.isEmpty()) {
            source = merge(detail, source);
        }
        String stderr = firstText(source.get("stderr"));
        String stdout = firstText(source.get("stdout"));
        String error = firstText(source.get("error"), source.get("message"));
        if (failed) {
            String reason = browserErrorReason(stderr, stdout, error, text);
            if (reason != null) {
                return capOutput(reason);
            }
        }
        String output = firstText(stdout, stderr, error);
        if (output == null && text != null && !looksLikeJson(text)) {
            output = text;
        }
        return output == null ? null : capOutput(output);
    }

    private static String browserErrorReason(String stderr,
                                             String stdout,
                                             String error,
                                             String text) {
        String fromStderr = browserErrorMessage(stderr);
        if (fromStderr != null) {
            return fromStderr;
        }
        String fromStdout = browserErrorMessage(stdout);
        if (fromStdout != null) {
            return fromStdout;
        }
        if (StringUtils.isNotBlank(error) && !"opencli_execution_failed".equals(error)) {
            return error.trim();
        }
        if (StringUtils.isNotBlank(text) && !looksLikeJson(text)) {
            return text.trim();
        }
        return null;
    }

    private static String browserErrorMessage(String raw) {
        String trimmed = StringUtils.trimToNull(raw);
        if (trimmed == null) {
            return null;
        }
        if (trimmed.startsWith("{")) {
            try {
                Map<String, Object> map = asMap(JSON.parse(trimmed));
                if (map != null) {
                    Map<String, Object> nested = asMap(map.get("error"));
                    String message = nested == null
                            ? firstText(map.get("message"), map.get("error"))
                            : firstText(nested.get("message"), nested.get("hint"), nested.get("code"));
                    if (StringUtils.isNotBlank(message)) {
                        return message.trim();
                    }
                }
            } catch (RuntimeException ignored) {
                return trimmed;
            }
        }
        return trimmed;
    }

    private static boolean looksLikeJson(String value) {
        if (value == null) {
            return false;
        }
        String trimmed = value.trim();
        return trimmed.startsWith("{") || trimmed.startsWith("[");
    }

    private static ToolDisplay deepSearch(Map<String, Object> input,
                                          Map<String, Object> result,
                                          Map<String, Object> stage,
                                          boolean running,
                                          String text) {
        Map<String, Object> search = asMap(stage.get("searchResult"));
        List<String> queries = stringList(
                search == null ? null : search.get("query"),
                stage.get("queries")
        );
        String query = firstText(input.get("query"), stage.get("query"));
        if (query == null && !queries.isEmpty()) {
            query = queries.get(0);
        }
        String stageType = firstText(stage.get("messageType"), result.get("messageType"));
        if (stageType == null) {
            stageType = running ? "extend" : "report";
        }
        Object rawChapters = stage.get("chapters");
        if (rawChapters == null && search != null) {
            rawChapters = search.get("chapters");
        }
        List<ToolDisplay.Chapter> chapters = chapters(rawChapters);
        if ("chapter_summary".equals(stageType)) {
            String currentId = firstText(stage.get("chapterId"));
            String currentTitle = firstText(stage.get("chapterTitle"), stage.get("chapterContent"));
            String currentSummary = firstText(stage.get("chapterSummary"), stage.get("answer"));
            boolean exists = chapters.stream().anyMatch(chapter ->
                    (currentId != null && currentId.equals(chapter.chapterId()))
                            || (currentTitle != null && currentTitle.equals(chapter.title())));
            if (!exists && (currentTitle != null || currentSummary != null)) {
                chapters.add(new ToolDisplay.Chapter(
                        currentId,
                        currentTitle,
                        currentSummary,
                        iterations(stage.get("iterations")),
                        firstText(stage.get("stopReason")),
                        integer(stage.get("summaryVersion"))
                ));
            }
        }
        List<ToolDisplay.Source> sources = sources(
                search == null ? stage.get("docs") : search.get("docs"),
                staffDocs(stage.get("searchResult"))
        );
        String answer = firstText(stage.get("answer"), result.get("answer"), result.get("report"));
        if (query == null && answer == null && chapters.isEmpty() && sources.isEmpty()) {
            return text(text.isEmpty() ? "深度搜索" : firstLine(text), text);
        }
        Boolean chapterStreaming = stage.get("chapterStreaming") instanceof Boolean value ? value : null;
        return new ToolDisplay.DeepSearch(
                query,
                stageType,
                queries.isEmpty() ? null : queries,
                chapters.isEmpty() ? null : chapters,
                sources.isEmpty() ? null : sources,
                answer,
                chapterStreaming,
                firstText(stage.get("stopReason"), result.get("stopReason"))
        );
    }

    private static Object staffDocs(Object searchResult) {
        Map<String, Object> search = asMap(searchResult);
        return search == null ? null : search.get("docs");
    }

    private static List<ToolDisplay.Chapter> chapters(Object raw) {
        List<ToolDisplay.Chapter> chapters = new ArrayList<>();
        if (raw instanceof Map<?, ?> map) {
            for (Object value : map.values()) {
                addChapter(chapters, asMap(value));
            }
        } else {
            for (Map<String, Object> item : listOfMaps(raw)) {
                addChapter(chapters, item);
            }
        }
        return chapters;
    }

    private static void addChapter(List<ToolDisplay.Chapter> chapters, Map<String, Object> item) {
        if (item == null || chapters.size() >= MAX_CHAPTERS) {
            return;
        }
        String title = firstText(item.get("title"), item.get("chapterTitle"));
        String summary = firstText(item.get("summary"), item.get("content"), item.get("chapterSummary"));
        if (title == null && summary == null) {
            return;
        }
        chapters.add(new ToolDisplay.Chapter(
                firstText(item.get("chapterId"), item.get("id")),
                title,
                summary,
                iterations(item.get("iterations")),
                firstText(item.get("stopReason")),
                integer(item.get("summaryVersion"))
        ));
    }

    private static List<org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchIteration> iterations(Object raw) {
        List<org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchIteration> result = new ArrayList<>();
        for (Map<String, Object> item : listOfMaps(raw)) {
            Integer round = integer(item.get("round"));
            if (round == null) {
                continue;
            }
            result.add(org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchIteration.builder()
                    .round(round)
                    .review(review(item.get("review")))
                    .search(search(item.get("search")))
                    .edit(edit(item.get("edit")))
                    .build());
            if (result.size() >= MAX_ITERATIONS) {
                break;
            }
        }
        result.sort(java.util.Comparator.comparing(
                org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchIteration::getRound));
        return result;
    }

    private static org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchIteration.Review review(Object raw) {
        Map<String, Object> item = asMap(raw);
        if (item == null) {
            return null;
        }
        return org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchIteration.Review.builder()
                .sufficient(item.get("sufficient") instanceof Boolean value ? value : null)
                .gaps(clipList(stringList(item.get("gaps")), MAX_ITERATION_GAPS))
                .build();
    }

    private static org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchIteration.Search search(Object raw) {
        Map<String, Object> item = asMap(raw);
        if (item == null) {
            return null;
        }
        List<org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchIteration.Source> sources =
                new ArrayList<>();
        for (Map<String, Object> source : listOfMaps(item.get("addedSources"))) {
            sources.add(org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchIteration.Source.builder()
                    .id(firstText(source.get("id")))
                    .title(clipText(firstText(source.get("title"))))
                    .url(firstText(source.get("url")))
                    .build());
            if (sources.size() >= MAX_ITERATION_SOURCES) {
                break;
            }
        }
        return org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchIteration.Search.builder()
                .queries(clipList(stringList(item.get("queries")), MAX_ITERATION_QUERIES))
                .addedSources(sources)
                .droppedSourceIds(clipList(
                        stringList(item.get("droppedSourceIds")), MAX_ITERATION_SOURCES))
                .build();
    }

    private static org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchIteration.Edit edit(Object raw) {
        Map<String, Object> item = asMap(raw);
        if (item == null) {
            return null;
        }
        List<org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchIteration.Op> ops =
                new ArrayList<>();
        for (Map<String, Object> op : listOfMaps(item.get("ops"))) {
            ops.add(org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchIteration.Op.builder()
                    .action(firstText(op.get("action")))
                    .reason(clipText(firstText(op.get("reason"))))
                    .before(clipText(firstText(op.get("before"))))
                    .after(clipText(firstText(op.get("after"))))
                    .build());
            if (ops.size() >= MAX_ITERATION_OPS) {
                break;
            }
        }
        return org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchIteration.Edit.builder()
                .applied(item.get("applied") instanceof Boolean value ? value : null)
                .baseVersion(integer(item.get("baseVersion")))
                .summaryVersion(integer(item.get("summaryVersion")))
                .ops(ops)
                .build();
    }

    private static List<String> clipList(List<String> values, int limit) {
        List<String> result = new ArrayList<>();
        for (String value : values) {
            result.add(clipText(value));
            if (result.size() >= limit) {
                break;
            }
        }
        return result;
    }

    private static String clipText(String value) {
        if (value == null || value.length() <= MAX_ITERATION_TEXT) {
            return value;
        }
        return value.substring(0, MAX_ITERATION_TEXT) + "…";
    }

    private static List<ToolDisplay.Source> sources(Object... rawValues) {
        List<ToolDisplay.Source> sources = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Object raw : rawValues) {
            for (Map<String, Object> item : sourceMaps(raw)) {
                addSource(sources, seen, item);
                if (sources.size() >= MAX_SOURCES) {
                    return sources;
                }
            }
        }
        return sources;
    }

    private static List<Map<String, Object>> sourceMaps(Object raw) {
        List<Map<String, Object>> items = new ArrayList<>();
        collectSourceMaps(raw, items);
        return items;
    }

    private static void collectSourceMaps(Object raw, List<Map<String, Object>> items) {
        if (raw == null) {
            return;
        }
        if (raw instanceof CharSequence text) {
            String trimmed = text.toString().trim();
            if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
                try {
                    collectSourceMaps(JSON.parse(trimmed), items);
                } catch (RuntimeException ignored) {
                    // Non-JSON text is not a source list.
                }
            }
            return;
        }
        if (raw instanceof Map<?, ?> map) {
            Map<String, Object> item = asMap(map);
            if (item != null) {
                items.add(item);
            }
            return;
        }
        if (raw instanceof List<?> list) {
            for (Object value : list) {
                collectSourceMaps(value, items);
            }
        }
    }

    private static void addSource(List<ToolDisplay.Source> sources,
                                  Set<String> seen,
                                  Map<String, Object> item) {
        Map<String, Object> data = asMap(item.get("data"));
        String link = firstText(item.get("link"), item.get("url"));
        String title = firstText(item.get("title"), item.get("name"));
        if (title == null && link == null) {
            return;
        }
        String key = StringUtils.defaultString(link) + "|" + StringUtils.defaultString(title);
        if (!seen.add(key)) {
            return;
        }
        String faviconUrl = httpUrl(firstText(
                item.get("faviconUrl"),
                item.get("favicon"),
                data == null ? null : data.get("faviconUrl"),
                data == null ? null : data.get("favicon")));
        String publishedDate = validPublishedDate(firstText(
                item.get("publishedDate"),
                item.get("published_date"),
                data == null ? null : data.get("publishedDate"),
                data == null ? null : data.get("published_date")));
        String author = firstText(
                item.get("author"),
                data == null ? null : data.get("author"));
        if ("unknown".equalsIgnoreCase(author)) {
            author = null;
        }
        sources.add(new ToolDisplay.Source(
                title,
                link,
                firstText(item.get("summary"), item.get("content"), item.get("snippet")),
                faviconUrl,
                publishedDate,
                author
        ));
    }

    private static String validPublishedDate(String raw) {
        if (StringUtils.isBlank(raw) || "unknown".equalsIgnoreCase(raw.trim())) {
            return null;
        }
        return raw.trim();
    }

    private static List<String> imageUrls(Object raw) {
        if (!(raw instanceof List<?> items) || items.isEmpty()) {
            return null;
        }
        List<String> urls = new ArrayList<>();
        for (Object item : items) {
            String rawUrl = null;
            if (item instanceof Map<?, ?> map) {
                rawUrl = firstText(map.get("imageUrl"), map.get("image_url"), map.get("url"));
            } else if (item != null) {
                rawUrl = String.valueOf(item);
            }
            String url = httpUrl(rawUrl);
            if (url != null && !urls.contains(url)) {
                urls.add(url);
            }
            if (urls.size() >= 3) {
                break;
            }
        }
        return urls.isEmpty() ? null : urls;
    }

    private static ToolDisplay agent(Map<String, Object> input,
                                     Map<String, Object> result,
                                     String status) {
        String summary = contentText(result.get("content"));
        if (summary == null) {
            summary = firstText(result.get("summary"), result.get("message"), input.get("description"));
        }
        List<String> activity = stringList(result.get("progressLines"), result.get("activity"));
        Integer tokens = integer(result.get("totalTokens"), result.get("subagent_tokens"));
        return new ToolDisplay.Agent(
                firstText(result.get("agentId")),
                firstText(result.get("childSessionId")),
                status,
                summary,
                activity.isEmpty() ? null : activity,
                tokens
        );
    }

    private static ToolDisplay agentDispatch(Map<String, Object> input,
                                             Map<String, Object> result,
                                             String status,
                                             boolean failed) {
        String childSessionId = firstText(result.get("childSessionId"));
        String agentId = firstText(result.get("agentId"));
        if (childSessionId == null
                && (failed || agentId == null || failedResult(result))) {
            return null;
        }
        return agent(input, result, status);
    }

    private static boolean failedResult(Map<String, Object> result) {
        String status = firstText(result.get("status"));
        return "failed".equalsIgnoreCase(status)
                || "rejected".equalsIgnoreCase(status)
                || "error".equalsIgnoreCase(status);
    }

    private static ToolDisplay artifacts(String normalized,
                                         Map<String, Object> input,
                                         Object artifacts,
                                         Map<String, Object> result,
                                         String text) {
        List<ToolDisplay.FileRef> files = fileRefs(
                artifacts,
                result.get("artifactRefs"),
                result.get("files"),
                result.get("produced_files"),
                result.get("fileInfo"),
                result.get("fileRefs"),
                result
        );
        String detail;
        Object parameters = null;
        if ("image_ocr".equals(normalized)) {
            detail = ocrResultText(result);
            parameters = ocrParameters(input);
        } else if ("image_generation".equals(normalized)) {
            detail = null;
        } else {
            detail = artifactText(result.get("data"));
        }
        String explicitSummary = firstText(
                result.get("summary"),
                result.get("title"),
                result.get("message")
        );
        if ("image_ocr".equals(normalized)) {
            explicitSummary = "识别完成";
        }
        if ("image_generation".equals(normalized) && !files.isEmpty()) {
            explicitSummary = files.size() == 1
                    ? files.get(0).name()
                    : files.size() + " 张图片";
        }
        if (files.isEmpty()) {
            if (detail != null) {
                return new ToolDisplay.Artifacts(
                        capText(firstText(explicitSummary, summary(result, text)), 240),
                        List.of(),
                        detail,
                        parameters
                );
            }
            return text(summary(result, text), text);
        }
        String fileSummary = files.size() == 1
                ? StringUtils.defaultIfBlank(files.get(0).name(), "1 个文件")
                : files.size() + " 个文件";
        return new ToolDisplay.Artifacts(
                capText(firstText(explicitSummary, fileSummary), 240),
                files,
                detail,
                parameters
        );
    }

    private static String ocrResultText(Map<String, Object> result) {
        Object data = result == null ? null : result.get("data");
        String text = ocrTextFrom(data);
        if (text == null) {
            text = ocrTextFrom(firstText(result.get("text"), result.get("content")));
        }
        return text == null ? null : capText(text, MAX_TEXT);
    }

    private static String ocrTextFrom(Object data) {
        if (data == null) {
            return null;
        }
        if (data instanceof CharSequence chars) {
            String raw = chars.toString().trim();
            if (raw.isEmpty()) {
                return null;
            }
            if (looksLikeJson(raw)) {
                try {
                    return ocrTextFrom(JSON.parse(raw));
                } catch (RuntimeException ignored) {
                    return htmlToText(raw);
                }
            }
            return htmlToText(raw);
        }
        Map<String, Object> map = asMap(data);
        if (map == null) {
            return null;
        }
        String text = firstText(
                map.get("text"),
                map.get("content"),
                map.get("result"),
                map.get("output"),
                map.get("markdown")
        );
        return text == null ? null : htmlToText(text);
    }

    private static Map<String, Object> ocrParameters(Map<String, Object> input) {
        if (input == null || input.isEmpty()) {
            return null;
        }
        String filePath = firstText(input.get("file_path"), input.get("path"), input.get("filePath"));
        if (filePath == null) {
            return null;
        }
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("file_path", filePath);
        return parameters;
    }

    private static String htmlToText(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw;
        if (!text.contains("<")) {
            return text.trim();
        }
        text = text.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", " ");
        text = text.replaceAll("(?is)<br\\s*/?>", "\n");
        text = text.replaceAll("(?is)</(div|p|li|tr|h[1-6])>", "\n");
        text = text.replaceAll("(?is)<img[^>]*alt\\s*=\\s*\"([^\"]*)\"[^>]*>", "[图片: $1]");
        text = text.replaceAll("(?is)<img[^>]*alt\\s*=\\s*'([^']*)'[^>]*>", "[图片: $1]");
        text = text.replaceAll("(?is)<[^>]+>", "");
        text = text.replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'");
        text = text.replaceAll("[ \\t]+", " ")
                .replaceAll("\\n{3,}", "\n\n")
                .trim();
        return text.isEmpty() ? null : text;
    }

    private static String artifactText(Object data) {
        if (data == null) {
            return null;
        }
        if (data instanceof CharSequence text) {
            String raw = text.toString().trim();
            if (raw.isEmpty()) {
                return null;
            }
            if (looksLikeJson(raw)) {
                try {
                    return artifactText(JSON.parse(raw));
                } catch (RuntimeException ignored) {
                    return capText(raw, MAX_TEXT);
                }
            }
            return capText(raw, MAX_TEXT);
        }
        Map<String, Object> map = asMap(data);
        if (map == null) {
            return null;
        }
        String extracted = finalDisplayText(map.get("text"));
        if (extracted == null) {
            extracted = finalDisplayText(map.get("content"));
        }
        if (extracted == null) {
            extracted = finalDisplayText(map.get("output"));
        }
        if (extracted == null) {
            extracted = firstText(map.get("message"), map.get("summary"));
        }
        return extracted == null ? null : capText(extracted, MAX_TEXT);
    }

    /**
     * 终端类工具展示给用户的“最终结果”文本。
     *
     * <p>Code Mode / host.exec 等工具会返回带 stdout、exit_code、duration_ms 等字段的
     * 结果对象；Python 代码也常把诊断字典 print 到 stdout。展示层只取真正的输出正文，
     * 不把传输字段、执行元数据或 JSON 包装器直接铺给用户。账本与模型 observation
     * 仍保留完整结构化数据，这里只影响 UI display。</p>
     */
    private static String finalDisplayText(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof CharSequence text) {
            return normalizeStructuredOutput(text.toString());
        }
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        if (value instanceof List<?> list) {
            List<String> parts = new ArrayList<>();
            for (Object item : list) {
                String part = finalDisplayText(item);
                if (StringUtils.isNotBlank(part)) {
                    parts.add(part);
                }
            }
            return parts.isEmpty() ? null : capText(String.join("\n", parts), MAX_TEXT);
        }
        if (value instanceof Map<?, ?> map) {
            String known = knownOutputText(map);
            if (known != null) {
                return capText(known, MAX_TEXT);
            }
            if (map.size() == 1) {
                Object only = map.values().iterator().next();
                if (only instanceof Map<?, ?> || only instanceof List<?>) {
                    String nested = finalDisplayText(only);
                    if (nested != null) {
                        return capText(nested, MAX_TEXT);
                    }
                }
            }
            List<String> nestedParts = new ArrayList<>();
            for (Object item : map.values()) {
                if (item instanceof Map<?, ?> child) {
                    String childText = knownOutputText(child);
                    if (childText != null && StringUtils.isNotBlank(childText)) {
                        nestedParts.add(childText);
                    }
                }
            }
            if (!nestedParts.isEmpty()) {
                return capText(String.join("\n", nestedParts), MAX_TEXT);
            }
            return capText(plainMapText(map), MAX_TEXT);
        }
        return String.valueOf(value);
    }

    private static String normalizeStructuredOutput(String text) {
        if (StringUtils.isBlank(text)) {
            return text;
        }
        String trimmed = text.trim();
        boolean mapping = trimmed.startsWith("{");
        boolean sequence = trimmed.startsWith("[");
        if (!mapping && !sequence) {
            return text;
        }
        Object parsed = parseStructuredOutput(trimmed);
        if (parsed == null) {
            String partial = extractTruncatedJsonText(trimmed);
            return partial == null ? text : partial;
        }
        String normalized = finalDisplayText(parsed);
        return normalized == null ? text : normalized.stripTrailing();
    }

    private static String extractTruncatedJsonText(String text) {
        for (String key : List.of("stdout", "output", "result", "preview", "text", "content", "message", "stderr", "error")) {
            String marker = "\"" + key + "\":\"";
            int start = text.indexOf(marker);
            if (start < 0) {
                continue;
            }
            int valueStart = start + marker.length();
            int valueEnd = valueStart;
            boolean escaped = false;
            while (valueEnd < text.length()) {
                char current = text.charAt(valueEnd);
                if (escaped) {
                    escaped = false;
                } else if (current == '\\') {
                    escaped = true;
                } else if (current == '"') {
                    break;
                }
                valueEnd++;
            }
            String fragment = text.substring(valueStart, valueEnd);
            try {
                Object decoded = JSON.parse("\"" + fragment + "\"");
                if (decoded instanceof String value && StringUtils.isNotBlank(value)) {
                    return value.replace("\r\n", "\n").replace('\r', '\n').stripTrailing();
                }
            } catch (RuntimeException ignored) {
                return fragment.stripTrailing();
            }
        }
        return null;
    }

    private static Object parseStructuredOutput(String text) {
        try {
            Object parsed = JSON.parse(
                    normalizePythonLiterals(text),
                    Feature.OrderedField,
                    Feature.AllowSingleQuotes,
                    Feature.AllowUnQuotedFieldNames
            );
            return parsed instanceof Map<?, ?> || parsed instanceof List<?> ? parsed : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static String normalizePythonLiterals(String text) {
        StringBuilder out = new StringBuilder(text.length());
        char quote = 0;
        for (int index = 0; index < text.length(); index++) {
            char current = text.charAt(index);
            if (quote != 0) {
                out.append(current);
                if (current == '\\' && index + 1 < text.length()) {
                    out.append(text.charAt(++index));
                } else if (current == quote) {
                    quote = 0;
                }
                continue;
            }
            if (current == '\'' || current == '"') {
                quote = current;
                out.append(current);
                continue;
            }
            if (!isWordChar(text, index - 1)) {
                if (text.startsWith("True", index) && !isWordChar(text, index + 4)) {
                    out.append("true");
                    index += 3;
                    continue;
                }
                if (text.startsWith("False", index) && !isWordChar(text, index + 5)) {
                    out.append("false");
                    index += 4;
                    continue;
                }
                if (text.startsWith("None", index) && !isWordChar(text, index + 4)) {
                    out.append("null");
                    index += 3;
                    continue;
                }
            }
            out.append(current);
        }
        return out.toString();
    }

    private static boolean isWordChar(String text, int index) {
        if (index < 0 || index >= text.length()) {
            return false;
        }
        char current = text.charAt(index);
        return Character.isLetterOrDigit(current) || current == '_';
    }

    private static String knownOutputText(Map<?, ?> map) {
        boolean found = false;
        LinkedHashSet<String> parts = new LinkedHashSet<>();
        for (int priority = 0; priority <= 2; priority++) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() == null) {
                    continue;
                }
                String key = String.valueOf(entry.getKey());
                if (outputFieldPriority(key) != priority) {
                    continue;
                }
                found = true;
                String text = finalDisplayText(entry.getValue());
                if (StringUtils.isNotBlank(text)) {
                    parts.add(text.strip());
                }
            }
        }
        if (!found) {
            return null;
        }
        return parts.isEmpty() ? "" : String.join("\n", parts);
    }

    private static int outputFieldPriority(String key) {
        String normalized = key.trim().toLowerCase(Locale.ROOT);
        if ("stdout".equals(normalized) || normalized.endsWith("_stdout")) {
            return 0;
        }
        if ("output".equals(normalized)
                || "result".equals(normalized)
                || "preview".equals(normalized)
                || "text".equals(normalized)
                || "content".equals(normalized)
                || "text/plain".equals(normalized)
                || normalized.endsWith("_output")
                || normalized.endsWith("_result")) {
            return 1;
        }
        if ("stderr".equals(normalized)
                || "error".equals(normalized)
                || "message".equals(normalized)
                || normalized.endsWith("_stderr")
                || normalized.endsWith("_error")
                || normalized.endsWith("_message")) {
            return 2;
        }
        return -1;
    }

    private static String plainMapText(Map<?, ?> map) {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(entry.getKey()).append(": ").append(plainValueText(entry.getValue()));
        }
        return out.toString();
    }

    private static String plainValueText(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof CharSequence text) {
            return normalizeStructuredOutput(text.toString());
        }
        if (value instanceof Map<?, ?> map) {
            return plainMapText(map).replace('\n', ' ');
        }
        if (value instanceof List<?> list) {
            List<String> parts = new ArrayList<>();
            for (Object item : list) {
                String part = plainValueText(item);
                if (StringUtils.isNotBlank(part)) {
                    parts.add(part);
                }
            }
            return String.join(", ", parts);
        }
        return String.valueOf(value);
    }

    private static ToolDisplay mcp(String name,
                                   Object rawInput,
                                   Map<String, Object> input,
                                   Map<String, Object> result,
                                   String text,
                                   boolean truncated) {
        String body = name.substring("mcp__".length());
        int index = body.indexOf("__");
        // 无法切分的 FQ 名（历史数据里服务段被归一化成纯下划线）退化为只显示工具段，
        // 避免把整段名字当成服务名塞进卡片头部。
        String server = index > 0 ? body.substring(0, index) : "";
        String tool = index > 0 ? body.substring(index + 2) : body.replaceFirst("^_+", "");
        String serverName = firstText(input.get(MCP_SERVER_NAME_KEY));
        if (serverName != null) {
            server = serverName;
        }
        String progressText = firstText(result.get("progressText"), result.get("progress"));
        Double percent = decimal(result.get("progressPercent"), result.get("percent"));
        String description = firstText(
                result.get("description"),
                result.get("toolDescription"),
                input.get(TOOL_DESCRIPTION_KEY)
        );
        Object parameters = input.isEmpty()
                ? rawInput
                : withoutKeys(input, TOOL_DESCRIPTION_KEY, MCP_SERVER_NAME_KEY);
        String resultText = capText(text, MAX_TEXT);
        return new ToolDisplay.Mcp(
                server,
                tool,
                capText(description, MAX_SNIPPET),
                parameters,
                resultText,
                progressText,
                percent,
                truncated || (text != null && text.length() > MAX_TEXT)
                        ? Boolean.TRUE
                        : null
        );
    }

    private static Map<String, Object> withoutKeys(Map<String, Object> source, String... keys) {
        Map<String, Object> copy = new LinkedHashMap<>(source);
        for (String key : keys) {
            copy.remove(key);
        }
        return copy;
    }

    private static List<ToolDisplay.FileRef> fileRefs(Object... rawValues) {
        List<ToolDisplay.FileRef> files = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Object raw : rawValues) {
            for (Map<String, Object> item : listOfMaps(raw)) {
                String name = firstText(item.get("fileName"), item.get("file_name"),
                        item.get("name"), item.get("title"));
                // 身份口径：homePath ≡ relativePath ≡ produced_files.relative_path，
                // 均为 Home 相对逻辑路径；path 是旧字段，仅回放兜底。
                String path = firstText(item.get("homePath"), item.get("relativePath"),
                        item.get("relative_path"), item.get("home_path"), item.get("path"));
                if (name == null && path == null) {
                    continue;
                }
                if (name == null) {
                    name = baseName(path);
                }
                String key = StringUtils.defaultString(path) + "|" + name;
                if (!seen.add(key)) {
                    continue;
                }
                files.add(new ToolDisplay.FileRef(
                        name,
                        path,
                        firstText(item.get("mimeType"), item.get("mime"), item.get("type")),
                        longNumber(item.get("fileSize"), item.get("file_size"), item.get("size")),
                        firstText(
                                item.get("domainUrl"),
                                item.get("previewUrl"),
                                item.get("ossUrl"),
                                item.get("downloadUrl"),
                                item.get("url")
                        )
                ));
                if (files.size() >= MAX_FILES) {
                    return files;
                }
            }
        }
        return files;
    }

    private static String cleanOutput(Object result) {
        if (result == null) {
            return "";
        }
        Object normalized = result;
        if (result instanceof CharSequence text) {
            String trimmed = text.toString().trim();
            if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) {
                return text.toString();
            }
            try {
                normalized = JSON.parse(trimmed);
            } catch (RuntimeException ignored) {
                return text.toString();
            }
        } else if (!(result instanceof Map<?, ?>) && !(result instanceof List<?>)) {
            try {
                normalized = JSON.toJSON(result);
            } catch (RuntimeException ignored) {
                return String.valueOf(result);
            }
        }
        Object sanitized = sanitize(normalized, null);
        if (sanitized instanceof Map<?, ?> map && map.isEmpty()) {
            return "";
        }
        return JSON.toJSONString(sanitized, SerializerFeature.PrettyFormat);
    }

    private static Object sanitize(Object value, String parentKey) {
        if (value instanceof Map<?, ?> map) {
            boolean fileContainer = parentKey != null && FILE_CONTAINER_KEYS.contains(parentKey);
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, item) -> {
                if (key == null) {
                    return;
                }
                String name = String.valueOf(key);
                if (ENVELOPE_KEYS.contains(name)) {
                    return;
                }
                if (fileContainer && FILE_URL_KEYS.contains(name)) {
                    return;
                }
                copy.put(name, sanitize(item, name));
            });
            return copy;
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            for (Object item : list) {
                copy.add(sanitize(item, parentKey));
            }
            return copy;
        }
        return value;
    }

    private static String summary(Map<String, Object> result, String text) {
        if (result != null) {
            String direct = firstText(
                    result.get("summary"),
                    result.get("message"),
                    result.get("content"),
                    result.get("answer"),
                    result.get("result"),
                    result.get("text")
            );
            if (direct != null) {
                return firstLine(direct);
            }
        }
        return text == null || text.isBlank() ? "" : firstLine(text);
    }

    private static String statusValue(Map<String, Object> result,
                                      boolean running,
                                      boolean failed) {
        String status = firstText(result.get("status"));
        if (status != null) {
            return status;
        }
        if (failed) {
            return "failed";
        }
        return running ? "running" : "completed";
    }

    private static Map<String, Object> merge(Map<String, Object> left,
                                             Map<String, Object> right) {
        Map<String, Object> merged = new LinkedHashMap<>();
        if (left != null) {
            merged.putAll(left);
        }
        if (right != null) {
            merged.putAll(right);
        }
        return merged;
    }

    private static Map<String, Object> asMap(Object raw) {
        if (raw instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, value) -> {
                if (key != null) {
                    copy.put(String.valueOf(key), value);
                }
            });
            return copy;
        }
        if (raw instanceof CharSequence text) {
            String trimmed = text.toString().trim();
            if (!trimmed.startsWith("{")) {
                return null;
            }
            try {
                Object parsed = JSON.parse(trimmed);
                return parsed instanceof Map<?, ?> ? asMap(parsed) : null;
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        if (raw == null || raw instanceof Number || raw instanceof Boolean || raw instanceof Enum<?>) {
            return null;
        }
        try {
            Object converted = JSON.toJSON(raw);
            return converted instanceof Map<?, ?> ? asMap(converted) : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static List<Map<String, Object>> listOfMaps(Object raw) {
        List<Map<String, Object>> items = new ArrayList<>();
        if (raw instanceof Map<?, ?> map) {
            Map<String, Object> item = asMap(map);
            if (item != null) {
                items.add(item);
            }
            return items;
        }
        if (raw instanceof CharSequence text) {
            String trimmed = text.toString().trim();
            if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
                try {
                    return listOfMaps(JSON.parse(trimmed));
                } catch (RuntimeException ignored) {
                    return items;
                }
            }
            return items;
        }
        if (!(raw instanceof List<?> list)) {
            return items;
        }
        for (Object value : list) {
            if (value instanceof Map<?, ?>) {
                Map<String, Object> item = asMap(value);
                if (item != null) {
                    items.add(item);
                }
            } else if (value != null
                    && !(value instanceof CharSequence)
                    && !(value instanceof Number)
                    && !(value instanceof Boolean)) {
                Map<String, Object> item = asMap(value);
                if (item != null) {
                    items.add(item);
                }
            }
        }
        return items;
    }

    private static List<?> asList(Object raw) {
        if (raw instanceof List<?> list) {
            return list;
        }
        if (raw instanceof CharSequence text) {
            String trimmed = text.toString().trim();
            if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
                try {
                    Object parsed = JSON.parse(trimmed);
                    if (parsed instanceof List<?> list) {
                        return list;
                    }
                } catch (RuntimeException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private static List<String> stringList(Object... rawValues) {
        List<String> values = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Object raw : rawValues) {
            if (raw == null) {
                continue;
            }
            if (raw instanceof List<?> list) {
                for (Object item : list) {
                    addString(values, seen, item);
                }
            } else {
                addString(values, seen, raw);
            }
            if (values.size() >= MAX_QUERIES) {
                break;
            }
        }
        return values;
    }

    private static void addString(List<String> values, Set<String> seen, Object raw) {
        if (raw == null) {
            return;
        }
        String value = String.valueOf(raw).trim();
        if (value.isEmpty() || !seen.add(value)) {
            return;
        }
        values.add(value);
    }

    private static String contentText(Object content) {
        if (content instanceof String text) {
            return text.isBlank() ? null : text;
        }
        if (!(content instanceof List<?> blocks)) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        for (Object block : blocks) {
            if (block instanceof String text && !text.isBlank()) {
                parts.add(text);
            } else if (block instanceof Map<?, ?> map) {
                String text = firstText(map.get("text"));
                if (text != null) {
                    parts.add(text);
                }
            }
        }
        return parts.isEmpty() ? null : String.join("\n", parts);
    }

    private static String firstText(Object... values) {
        for (Object value : values) {
            if (value == null) {
                continue;
            }
            String text = String.valueOf(value).trim();
            if (!text.isEmpty() && !"null".equalsIgnoreCase(text)) {
                return text;
            }
        }
        return null;
    }

    private static String firstLine(String value) {
        if (value == null) {
            return null;
        }
        int newline = value.indexOf('\n');
        String line = newline < 0 ? value : value.substring(0, newline);
        line = line.trim();
        return line.isEmpty() ? null : cap(line, 160);
    }

    private static String tail(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String[] lines = value.replace("\r\n", "\n").split("\n", -1);
        int start = Math.max(0, lines.length - TAIL_LINES);
        return String.join("\n", java.util.Arrays.copyOfRange(lines, start, lines.length));
    }

    private static String cap(String value, int max) {
        return capText(value, max);
    }

    private static String capText(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String baseName(String path) {
        if (path == null) {
            return null;
        }
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return slash < 0 ? path : path.substring(slash + 1);
    }

    private static int number(Object... values) {
        Integer value = integer(values);
        return value == null ? 0 : value;
    }

    private static Integer integer(Object... values) {
        for (Object value : values) {
            if (value instanceof Number number) {
                return number.intValue();
            }
            if (value instanceof CharSequence text) {
                try {
                    return (int) Double.parseDouble(text.toString().trim());
                } catch (NumberFormatException ignored) {
                    // 继续下一个候选。
                }
            }
        }
        return null;
    }

    private static Long longNumber(Object... values) {
        for (Object value : values) {
            if (value instanceof Number number) {
                return number.longValue();
            }
            if (value instanceof CharSequence text) {
                try {
                    return Long.parseLong(text.toString().trim());
                } catch (NumberFormatException ignored) {
                    // 继续下一个候选。
                }
            }
        }
        return null;
    }

    private static Double decimal(Object... values) {
        for (Object value : values) {
            if (value instanceof Number number) {
                return number.doubleValue();
            }
            if (value instanceof CharSequence text) {
                try {
                    return Double.parseDouble(text.toString().trim());
                } catch (NumberFormatException ignored) {
                    // 继续下一个候选。
                }
            }
        }
        return null;
    }

    private static boolean bool(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        return value != null && "true".equalsIgnoreCase(String.valueOf(value));
    }

    private static String normalize(String toolName) {
        return ToolNameAliases.canonicalize(StringUtils.defaultString(toolName))
                .toLowerCase(Locale.ROOT);
    }
}
