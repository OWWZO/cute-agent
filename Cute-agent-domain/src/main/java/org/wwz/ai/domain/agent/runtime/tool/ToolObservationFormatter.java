package org.wwz.ai.domain.agent.runtime.tool;

import com.alibaba.fastjson.JSON;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.runtime.tool.common.AgentDispatchTool;
import org.wwz.ai.domain.agent.runtime.tool.common.AgentOutputFormatter;
import org.wwz.ai.domain.agent.runtime.tool.common.SessionSearchTool;
import org.wwz.ai.domain.agent.runtime.tool.common.WebFetchTool;
import org.wwz.ai.domain.agent.runtime.tool.common.WebSearchTool;
import org.wwz.ai.domain.agent.runtime.tool.common.canvas.CanvasToolNames;
import org.wwz.ai.domain.agent.runtime.tool.common.mcp.McpToolNames;
import org.wwz.ai.domain.agent.runtime.tool.common.cuteui.CuteUiToolNames;
import org.wwz.ai.domain.agent.runtime.tool.common.planmode.AskUserQuestionTool;
import org.wwz.ai.domain.agent.runtime.tool.common.planmode.RequestDesktopControlTool;
import org.wwz.ai.domain.agent.runtime.tool.common.planmode.TaskToolNames;
import org.wwz.ai.domain.agent.runtime.tool.common.skill.SkillsSearchTool;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolNameAliases;
import org.wwz.ai.domain.agent.runtime.tool.data.DataQueryToolNames;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceReadTool;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * 工具结果投影：把结构化 llmData 压成主智能体可见的紧凑文本。
 * <p>
 * 对齐 zCode 的 {@code ToolEntry.formatModelContent}：模型只拿它需要的，UI / 账本仍拿完整 JSON。
 * 改造后三通道收敛为两列：
 * <ul>
 *   <li>{@code modelContentJson} ← 本类产出的文本块（与 working_memory 一致）</li>
 *   <li>{@code tool_result} ← {@code llmData} 的完整 JSON（历史回放 / 前端卡片）</li>
 * </ul>
 * 未注册的工具、未接入失败投影的 ok=false、缺键或异常返回 {@code null}，由调用方回落 JSON 序列化；
 * Bash / Code Execution / CLI / 浏览器这些代码型工具的失败结果继续走紧凑 failure projector。
 */
@Slf4j
public final class ToolObservationFormatter {

    private static final Map<String, Function<Map<?, ?>, String>> PROJECTORS = Map.ofEntries(
            Map.entry("workspace_read", ToolObservationFormatter::projectRead),
            Map.entry("workspace_grep", ToolObservationFormatter::projectGrep),
            Map.entry("workspace_glob", ToolObservationFormatter::projectGlob),
            Map.entry("workspace_list", ToolObservationFormatter::projectList),
            Map.entry("workspace_edit", ToolObservationFormatter::projectEdit),
            Map.entry("workspace_write", ToolObservationFormatter::projectWrite),
            Map.entry("workspace_cd", ToolObservationFormatter::projectCd),
            Map.entry(DataQueryToolNames.RUN_SQL, ToolObservationFormatter::projectRunSql),
            Map.entry(SessionSearchTool.TOOL_NAME, ToolObservationFormatter::projectSessionSearch),
            Map.entry("host_cli", ToolObservationFormatter::projectCli),
            Map.entry("browser", ToolObservationFormatter::projectBrowser),
            Map.entry("agent_browser", ToolObservationFormatter::projectBrowser),
            // 检索类：命中列表是候选集，snippet 截断后仍是模型判断相关性的依据。
            Map.entry(WebSearchTool.TOOL_NAME, ToolObservationFormatter::projectWebSearch),
            Map.entry(WebFetchTool.TOOL_NAME, ToolObservationFormatter::projectWebFetch),
            Map.entry("deep_search", ToolObservationFormatter::projectDeepSearch),
            Map.entry(ToolNameAliases.SKILL_VIEW, ToolObservationFormatter::projectSkillView),
            Map.entry(SkillsSearchTool.NAME, ToolObservationFormatter::projectSkillsSearch),
            // 子 Agent：agentId 必须保留（SendMessage 靠它续跑），其余元数据丢弃。
            Map.entry(AgentDispatchTool.NAME, ToolObservationFormatter::projectAgent),
            Map.entry(TaskToolNames.AGENT_LIST, ToolObservationFormatter::projectAgentList),
            Map.entry(TaskToolNames.SEND_MESSAGE, ToolObservationFormatter::projectSendMessage),
            Map.entry(TaskToolNames.TASK_STOP, ToolObservationFormatter::projectTaskStop),
            Map.entry(TaskToolNames.TODO_WRITE, ToolObservationFormatter::projectTaskList),
            Map.entry(TaskToolNames.ENTER_PLAN_MODE, ToolObservationFormatter::projectEnterPlanMode),
            Map.entry(TaskToolNames.EXIT_PLAN_MODE, ToolObservationFormatter::projectExitPlanMode),
            Map.entry(AskUserQuestionTool.NAME, ToolObservationFormatter::projectAskUserQuestion),
            Map.entry(RequestDesktopControlTool.NAME, ToolObservationFormatter::projectDesktopControl),
            Map.entry(CanvasToolNames.CANVAS_PUBLISH, ToolObservationFormatter::projectCanvasPublish),
            Map.entry(McpToolNames.TOOL_SEARCH, ToolObservationFormatter::projectToolSearch),
            Map.entry(McpToolNames.TOOL_DESCRIBE, ToolObservationFormatter::projectToolDescribe),
            Map.entry(McpToolNames.TOOL_CALL, ToolObservationFormatter::projectToolCall),
            Map.entry(ToolNameAliases.MEMORY, ToolObservationFormatter::projectMemory),
            Map.entry("code_execution", ToolObservationFormatter::projectCodeExecution),
            Map.entry("bash", ToolObservationFormatter::projectBash),
            Map.entry("exec_command", ToolObservationFormatter::projectShellSession),
            Map.entry("write_stdin", ToolObservationFormatter::projectShellSession),
            Map.entry("code_mode", ToolObservationFormatter::projectCodeMode),
            // 文档读取 / 数据处理：data 是正文，必须保留；外层 JSON 元数据丢弃。
            Map.entry("image_ocr", ToolObservationFormatter::projectDocRead),
            Map.entry("data_analysis", ToolObservationFormatter::projectDataAnalysis),
            Map.entry("image_generation", ToolObservationFormatter::projectImageGeneration),
            Map.entry(McpToolNames.LIST_MCP_RESOURCES, ToolObservationFormatter::projectListMcpResources),
            Map.entry(McpToolNames.LIST_MCP_RESOURCE_TEMPLATES, ToolObservationFormatter::projectListMcpResourceTemplates),
            Map.entry(McpToolNames.READ_MCP_RESOURCE, ToolObservationFormatter::projectReadMcpResource),
            // 取数目录：模型只需要“有哪些表/字段”，不需要分页与内部编码等传输元数据。
            Map.entry(DataQueryToolNames.LIST_DATA_SOURCES, ToolObservationFormatter::projectDataSources),
            Map.entry(DataQueryToolNames.RECALL_SCHEMA, ToolObservationFormatter::projectRecallSchema),
            Map.entry(DataQueryToolNames.GET_MODEL_SCHEMA, ToolObservationFormatter::projectModelSchema),
            // 扩展组件目录：正常路径已是紧凑文本，这里兜住结构化的少量场景。
            Map.entry(CuteUiToolNames.GET_UI_COMPONENTS, ToolObservationFormatter::projectUiComponents)
    );

    /**
     * 这些工具的成功/失败都属于正常业务结果，failure projector 必须继续工作；
     * 其他工具保持原有契约：ok=false 或 failed=true 时回退完整 JSON。
     */
    private static final Set<String> STATE_AWARE_TOOLS = Set.of(
            "bash", "exec_command", "write_stdin",
            "code_execution", "host_cli", "browser", "agent_browser",
            "code_mode",
            "image_ocr",
            DataQueryToolNames.RUN_SQL,
            "data_analysis", "image_generation",
            McpToolNames.LIST_MCP_RESOURCES, McpToolNames.LIST_MCP_RESOURCE_TEMPLATES, McpToolNames.READ_MCP_RESOURCE,
            AgentDispatchTool.NAME, TaskToolNames.SEND_MESSAGE, TaskToolNames.TASK_STOP,
            McpToolNames.TOOL_CALL,
            ToolNameAliases.MEMORY);

    private static final String[] BINARY_JSON_KEYS = {
            "\"imageBase64\"", "\"image_base64\""
    };

    private ToolObservationFormatter() {
    }

    /** 是否已为该工具登记模型可见投影器。外部 MCP / 动态工具不在静态契约内。 */
    public static boolean supports(String toolName) {
        return toolName != null && PROJECTORS.containsKey(ToolNameAliases.canonicalize(toolName));
    }

    /** 已登记投影器的本地工具名快照，用于覆盖契约自检。 */
    public static Set<String> projectedToolNames() {
        return Set.copyOf(PROJECTORS.keySet());
    }

    /**
     * 命中返回紧凑文本；未注册、非白名单 ok=false、缺键或异常返回 {@code null}。
     * <p>
     * {@code llmData} 不一定是 Map：deep_search 等工具传的是 POJO，这里统一归一化后再投影。
     */
    public static String format(String toolName, Object llmData) {
        ModelContent content = formatContent(toolName, llmData, false);
        return content == null ? null : content.text();
    }

    public static String format(String toolName, Object llmData, boolean failed) {
        ModelContent content = formatContent(toolName, llmData, failed);
        return content == null ? null : content.text();
    }

    public static ModelContent formatContent(String toolName, Object llmData) {
        return formatContent(toolName, llmData, false);
    }

    /**
     * 状态感知投影。已登记专用失败投影的工具继续输出紧凑文本，
     * 避免把 ok=false 的完整 JSON 重新塞回模型；其他工具行为保持不变。
     */
    public static ModelContent formatContent(String toolName, Object llmData, boolean failed) {
        if (toolName == null || llmData == null) {
            return null;
        }
        String canonicalToolName = ToolNameAliases.canonicalize(toolName);
        Function<Map<?, ?>, String> projector = PROJECTORS.get(canonicalToolName);
        if (projector == null) {
            return null;
        }
        boolean stateAware = STATE_AWARE_TOOLS.contains(canonicalToolName);
        if ((failed || Boolean.FALSE.equals(llmData instanceof Map<?, ?> map ? map.get("ok") : null))
                && !stateAware) {
            return null;
        }
        Map<?, ?> data = asMap(llmData);
        if (data == null) {
            return null;
        }
        if (failed && isSimpleFailureDetail(data)) {
            String code = StringUtils.firstNonBlank(text(data.get("errorCode")), text(data.get("code")));
            String message = StringUtils.firstNonBlank(
                    text(data.get("message")), text(data.get("error")),
                    text(data.get("detail")), code);
            if (StringUtils.isBlank(message)) {
                return null;
            }
            StringBuilder out = new StringBuilder("Error: ");
            if (StringUtils.isNotBlank(code) && !message.contains(code)) {
                out.append(code).append(": ");
            }
            out.append(message.strip());
            // 错误码 + 消息 + 怎么改：缺少 suggestion 时模型只能盲目重试。
            String suggestion = StringUtils.firstNonBlank(
                    text(data.get("suggestion")), text(data.get("hint")));
            if (StringUtils.isNotBlank(suggestion)) {
                out.append('\n').append("suggestion: ").append(suggestion.strip());
            }
            return ModelContent.text(out.toString());
        }
        // 非白名单工具保留 softFail JSON 语义；白名单工具直接进入 failure projector。
        if (Boolean.FALSE.equals(data.get("ok")) && !stateAware) {
            return null;
        }
        try {
            String projected = projector.apply(data);
            return projected == null ? null : ModelContent.text(projected);
        } catch (Exception e) {
            log.debug("tool observation projection skipped, tool={}", toolName, e);
            return null;
        }
    }

    /**
     * 把 POJO / String 归一化成字段映射；无法归一化时返回 {@code null}，调用方回落 JSON。
     */
    private static Map<?, ?> asMap(Object llmData) {
        if (llmData instanceof Map<?, ?> data) {
            return data;
        }
        if (llmData instanceof String || llmData instanceof Number || llmData instanceof Boolean) {
            return null;
        }
        try {
            Object parsed = JSON.toJSON(llmData);
            return parsed instanceof Map<?, ?> data ? data : null;
        } catch (Exception e) {
            log.debug("tool observation llmData is not map-like, class={}", llmData.getClass().getName(), e);
            return null;
        }
    }

    // ---- workspace_read ----

    private static String projectRead(Map<?, ?> data) {
        String type = text(data.get("type"));
        if ("image".equals(type)) {
            // 图片正文由工具直接产出媒体块；这里只兜底历史/回放 JSON，不暴露 base64。
            return null;
        }
        if ("file_unchanged".equals(type)) {
            return WorkspaceReadTool.FILE_UNCHANGED_STUB;
        }
        if ("file_not_found".equals(type) || "image_unsupported".equals(type)) {
            String message = text(data.get("message"));
            String suggestion = text(data.get("suggestion"));
            return StringUtils.isBlank(suggestion) ? message : message + " " + suggestion;
        }
        if (!"text".equals(type)) {
            return null;
        }
        String content = StringUtils.defaultString(text(data.get("content")));
        String notice = text(data.get("partialViewNotice"));
        String partialPrefix = StringUtils.isBlank(notice)
                ? "" : "<system-reminder>" + notice + "</system-reminder>\n\n";
        int startLine = intOf(data.get("startLine"), 0);
        int totalLines = intOf(data.get("totalLines"), 0);
        if (content.isEmpty()) {
            String warning = totalLines == 0
                    ? "<system-reminder>Warning: the file exists but the contents are empty.</system-reminder>"
                    : "<system-reminder>Warning: the file exists but is shorter than the provided offset ("
                            + startLine + "). The file has " + totalLines + " lines.</system-reminder>";
            return partialPrefix + warning;
        }
        String[] lines = content.split("\\r?\\n", -1);
        StringBuilder body = new StringBuilder();
        for (int index = 0; index < lines.length; index++) {
            if (index > 0) {
                body.append('\n');
            }
            body.append(index + startLine).append('\t').append(lines[index]);
        }
        return partialPrefix + body;
    }

    // ---- workspace_grep ----

    private static String projectGrep(Map<?, ?> data) {
        String mode = StringUtils.defaultIfBlank(text(data.get("mode")), "files_with_matches");
        Integer appliedLimit = nullableInt(data.get("appliedLimit"));
        Integer appliedOffset = nullableInt(data.get("appliedOffset"));
        String limitInfo = formatGrepLimitInfo(appliedLimit, appliedOffset);

        if ("content".equals(mode)) {
            String content = StringUtils.defaultIfBlank(text(data.get("content")), "No matches found");
            return StringUtils.isBlank(limitInfo)
                    ? content
                    : content + "\n\n[Showing results with pagination = " + limitInfo + "]";
        }
        if ("count".equals(mode)) {
            String content = StringUtils.defaultIfBlank(text(data.get("content")), "No matches found");
            int matches = intOf(data.get("numMatches"), 0);
            int files = intOf(data.get("numFiles"), 0);
            String summary = "Found " + matches + " total " + plural(matches, "occurrence")
                    + " across " + files + " " + plural(files, "file") + ".";
            return content + "\n\n" + summary
                    + (StringUtils.isBlank(limitInfo) ? "" : " with pagination = " + limitInfo);
        }
        List<?> filenames = list(data.get("filenames"));
        int fileCount = data.get("numFiles") instanceof Number number
                ? number.intValue() : filenames.size();
        if (fileCount == 0) {
            return "No files found";
        }
        StringBuilder out = new StringBuilder("Found ").append(fileCount).append(' ')
                .append(plural(fileCount, "file"));
        if (StringUtils.isNotBlank(limitInfo)) {
            out.append(' ').append(limitInfo);
        }
        for (Object item : filenames) {
            out.append('\n').append(text(item));
        }
        return out.toString();
    }

    private static String formatGrepLimitInfo(Integer appliedLimit, Integer appliedOffset) {
        List<String> parts = new ArrayList<>();
        if (appliedLimit != null) {
            parts.add("limit: " + appliedLimit);
        }
        if (appliedOffset != null) {
            parts.add("offset: " + appliedOffset);
        }
        return String.join(", ", parts);
    }

    private static String plural(int count, String noun) {
        return count == 1 ? noun : noun + "s";
    }

    // ---- workspace_glob ----

    private static String projectGlob(Map<?, ?> data) {
        List<?> files = list(data.get("filenames"));
        if (files.isEmpty()) {
            return "No files found";
        }
        StringBuilder out = new StringBuilder();
        for (Object file : files) {
            String path = text(file);
            if (StringUtils.isBlank(path)) {
                return null;
            }
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(path);
        }
        if (Boolean.TRUE.equals(data.get("truncated"))) {
            out.append("\n(Results are truncated. Consider using a more specific path or pattern.)");
        }
        return out.toString();
    }

    // ---- workspace_list ----

    private static String projectList(Map<?, ?> data) {
        if (Boolean.FALSE.equals(data.get("exists"))) {
            return "（目录尚不存在）" + text(data.get("path"))
                    + " 还不存在；可以直接在该目录下写入文件创建，不需要反复列目录确认。";
        }
        List<?> entries = list(data.get("entries"));
        if (entries.isEmpty()) {
            return "（空目录）会话刚开始时工作区是空的，可以直接写入文件，不需要反复列目录确认。";
        }
        StringBuilder out = new StringBuilder();
        for (Object item : entries) {
            if (!(item instanceof Map<?, ?> row)) {
                return null;
            }
            String path = text(row.get("path"));
            if (StringUtils.isBlank(path)) {
                return null;
            }
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append("DIR".equals(text(row.get("type"))) ? "DIR  " : "FILE ").append(path);
        }
        if (Boolean.TRUE.equals(data.get("truncated"))) {
            out.append("\n[truncated; list a subdirectory or reduce max_depth]");
        }
        return out.toString();
    }

    // ---- workspace_cd ----

    private static String projectCd(Map<?, ?> data) {
        String cwd = text(data.get("cwd"));
        if (StringUtils.isBlank(cwd)) {
            return null;
        }
        return "cwd: " + cwd;
    }

    // ---- workspace_edit ----

    private static String projectEdit(Map<?, ?> data) {
        String path = text(data.get("filePath"));
        if (StringUtils.isBlank(path)) {
            return null;
        }
        boolean userModified = Boolean.TRUE.equals(data.get("userModified"));
        boolean replaceAll = Boolean.TRUE.equals(data.get("replaceAll"));
        String modifiedNote = userModified
                ? ".  The user modified your proposed changes before accepting them. " : "";
        String freshnessSuffix = userModified
                ? "" : " (file state is current in your context — no need to Read it back)";
        if (replaceAll) {
            return "The file " + path + " has been updated" + modifiedNote
                    + ". All occurrences were successfully replaced." + freshnessSuffix;
        }
        return "The file " + path + " has been updated successfully" + modifiedNote
                + "." + freshnessSuffix;
    }

    // ---- workspace_write ----

    private static String projectWrite(Map<?, ?> data) {
        String path = text(data.get("filePath"));
        if (StringUtils.isBlank(path)) {
            return null;
        }
        boolean userModified = Boolean.TRUE.equals(data.get("userModified"));
        String modifiedNote = userModified
                ? " The user modified your proposed content before accepting it." : "";
        String storageSuffix = userModified
                ? "" : " (file state is current in your context — no need to Read it back)";
        if ("create".equals(text(data.get("type")))) {
            return "File created successfully at: " + path + modifiedNote + storageSuffix;
        }
        return "The file " + path + " has been updated successfully." + modifiedNote + storageSuffix;
    }

    // ---- run_sql ----

    private static String projectRunSql(Map<?, ?> data) {
        StringBuilder out = new StringBuilder();
        appendFailureMessage(out, data);
        if (out.length() > 0) {
            appendSqlLine(out, data);
            return out.toString();
        }
        if (Boolean.TRUE.equals(data.get("dryRun"))) {
            out.append("dry-run ok");
            String hint = text(data.get("hint"));
            if (StringUtils.isNotBlank(hint)) {
                out.append('\n').append(hint);
            }
            appendSqlLine(out, data);
            return out.toString();
        }
        String path = text(data.get("csvPath"));
        if (StringUtils.isNotBlank(path)) {
            out.append("CSV written: ").append(path)
                    .append("\nrows: ").append(intOf(data.get("rowCount"), 0));
            List<?> columns = list(data.get("columns"));
            if (!columns.isEmpty()) {
                out.append("\ncolumns: ");
                int emitted = 0;
                for (Object item : columns) {
                    if (!(item instanceof Map<?, ?> column)) {
                        continue;
                    }
                    if (emitted > 0) {
                        out.append(", ");
                    }
                    out.append(text(column.get("name")));
                    String type = text(column.get("type"));
                    if (StringUtils.isNotBlank(type)) {
                        out.append(':').append(type);
                    }
                    emitted++;
                }
            }
            if (Boolean.TRUE.equals(data.get("truncated"))) {
                out.append("\ntruncated: true");
            }
            appendSqlLine(out, data);
        } else {
            out.append("rows: ").append(intOf(data.get("rowCount"), 0));
            String message = text(data.get("message"));
            String hint = text(data.get("hint"));
            if (StringUtils.isNotBlank(hint)) {
                out.append('\n').append(hint);
            } else if (StringUtils.isNotBlank(message)) {
                out.append('\n').append(message);
            }
            appendSqlLine(out, data);
        }
        return out.toString();
    }

    private static void appendSqlLine(StringBuilder out, Map<?, ?> data) {
        String sql = text(data.get("sql"));
        if (StringUtils.isNotBlank(sql)) {
            out.append("\nsql: ").append(StringUtils.abbreviate(sql, 300));
        }
        String expanded = text(data.get("expandedSql"));
        if (StringUtils.isNotBlank(expanded) && !expanded.equals(sql)) {
            out.append("\nexpanded: ").append(StringUtils.abbreviate(expanded, 300));
        }
        for (Object warning : list(data.get("metricWarnings"))) {
            out.append("\nmetric warning: ")
                    .append(StringUtils.abbreviate(String.valueOf(warning), 200));
        }
    }

    // ---- list_data_sources / recall_schema / get_model_schema ----

    private static String projectDataSources(Map<?, ?> data) {
        List<?> sources = list(data.get("dataSources"));
        if (sources.isEmpty()) {
            return StringUtils.defaultIfBlank(text(data.get("hint")), "(no matching models)");
        }
        StringBuilder out = new StringBuilder("models (total ")
                .append(intOf(data.get("total"), sources.size()));
        int page = intOf(data.get("page"), 0);
        if (page > 0) {
            out.append(", page ").append(page);
        }
        if (Boolean.TRUE.equals(data.get("hasMore"))) {
            out.append(", more available");
        }
        out.append("):");
        for (Object item : sources) {
            if (!(item instanceof Map<?, ?> row)) {
                continue;
            }
            String modelCode = text(row.get("modelCode"));
            if (StringUtils.isBlank(modelCode)) {
                continue;
            }
            out.append("\n- ").append(modelCode.strip());
            String modelName = text(row.get("modelName"));
            if (StringUtils.isNotBlank(modelName)) {
                out.append(" — ").append(modelName.strip());
            }
            List<String> meta = new ArrayList<>();
            String type = text(row.get("type"));
            if (StringUtils.isNotBlank(type)) {
                meta.add(type.strip());
            }
            int columnCount = intOf(row.get("columnCount"), 0);
            if (columnCount > 0) {
                meta.add(columnCount + " columns");
            }
            if (!meta.isEmpty()) {
                out.append(" (").append(String.join(", ", meta)).append(')');
            }
            String description = text(row.get("description"));
            if (StringUtils.isNotBlank(description)) {
                out.append("\n  ").append(truncate(description.strip(), 300));
            }
            String columns = renderColumnList(list(row.get("columns")));
            if (StringUtils.isNotBlank(columns)) {
                out.append("\n  columns: ").append(truncate(columns, 800));
            }
        }
        return out.toString();
    }

    private static String projectRecallSchema(Map<?, ?> data) {
        List<?> models = list(data.get("models"));
        if (models.isEmpty()) {
            return StringUtils.defaultIfBlank(text(data.get("hint")), "(no recalled models)");
        }
        StringBuilder out = new StringBuilder("recalled models (").append(models.size()).append("):");
        for (Object item : models) {
            if (!(item instanceof Map<?, ?> row)) {
                continue;
            }
            String modelCode = text(row.get("modelCode"));
            if (StringUtils.isBlank(modelCode)) {
                continue;
            }
            out.append("\n- ").append(modelCode.strip());
            String modelName = text(row.get("modelName"));
            if (StringUtils.isNotBlank(modelName)) {
                out.append(" — ").append(modelName.strip());
            }
            String columns = renderColumnList(list(row.get("columns")));
            if (StringUtils.isNotBlank(columns)) {
                out.append("\n  columns: ").append(truncate(columns, 800));
            }
        }
        if (Boolean.TRUE.equals(data.get("truncated"))) {
            out.append("\n[truncated: showing ").append(models.size()).append(']');
        }
        return out.toString();
    }

    private static String projectModelSchema(Map<?, ?> data) {
        List<?> models = list(data.get("models"));
        if (models.isEmpty()) {
            StringBuilder empty = new StringBuilder();
            appendMissingModels(empty, data);
            return empty.length() == 0 ? "(no model schema)" : empty.toString().strip();
        }
        StringBuilder out = new StringBuilder();
        for (Object item : models) {
            if (!(item instanceof Map<?, ?> model)) {
                continue;
            }
            String modelCode = text(model.get("modelCode"));
            if (StringUtils.isBlank(modelCode)) {
                continue;
            }
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append("## ").append(modelCode.strip());
            String modelName = text(model.get("modelName"));
            if (StringUtils.isNotBlank(modelName)) {
                out.append(" — ").append(modelName.strip());
            }

            for (Object columnItem : list(model.get("columns"))) {
                if (!(columnItem instanceof Map<?, ?> column)) {
                    continue;
                }
                String id = text(column.get("id"));
                if (StringUtils.isBlank(id)) {
                    continue;
                }
                out.append("\n- ").append(id.strip());
                String type = text(column.get("type"));
                if (StringUtils.isNotBlank(type)) {
                    out.append(" (").append(type.strip()).append(')');
                }
                if (Boolean.TRUE.equals(column.get("timeField"))) {
                    out.append(" timeField");
                }
                if (Boolean.TRUE.equals(column.get("metric"))) {
                    out.append(" metric");
                }
                String formula = text(column.get("formula"));
                if (StringUtils.isNotBlank(formula)) {
                    out.append(" formula=").append(truncate(formula.strip(), 200));
                }
                String aggregation = text(column.get("aggregation"));
                if (StringUtils.isNotBlank(aggregation)) {
                    out.append(" aggregation=").append(aggregation.strip());
                }
                String comment = text(column.get("comment"));
                if (StringUtils.isNotBlank(comment)) {
                    out.append(" — ").append(truncate(comment.strip(), 200));
                }
            }

            List<?> metrics = list(model.get("metrics"));
            if (!metrics.isEmpty()) {
                out.append("\nmetrics:");
                for (Object metricItem : metrics) {
                    if (!(metricItem instanceof Map<?, ?> metric)) {
                        continue;
                    }
                    String code = text(metric.get("code"));
                    if (StringUtils.isBlank(code)) {
                        continue;
                    }
                    out.append("\n- ").append(code.strip());
                    String name = text(metric.get("name"));
                    if (StringUtils.isNotBlank(name)) {
                        out.append(" — ").append(name.strip());
                    }
                    String metricFormula = text(metric.get("formula"));
                    if (StringUtils.isNotBlank(metricFormula)) {
                        out.append(" = ").append(truncate(metricFormula.strip(), 300));
                    }
                    String metricAggregation = text(metric.get("aggregation"));
                    if (StringUtils.isNotBlank(metricAggregation)) {
                        out.append(" [").append(metricAggregation.strip()).append(']');
                    }
                }
            }

            List<?> joinHints = list(model.get("joinHints"));
            if (!joinHints.isEmpty()) {
                out.append("\njoins:");
                for (Object hint : joinHints) {
                    String line = text(hint);
                    if (StringUtils.isNotBlank(line)) {
                        out.append("\n- ").append(truncate(line.strip(), 400));
                    }
                }
            } else {
                List<?> relations = list(model.get("relations"));
                if (!relations.isEmpty()) {
                    out.append("\njoins:");
                    for (Object relationItem : relations) {
                        if (!(relationItem instanceof Map<?, ?> relation)) {
                            continue;
                        }
                        String on = text(relation.get("on"));
                        if (StringUtils.isBlank(on)) {
                            continue;
                        }
                        out.append("\n- ").append(on.strip());
                        String to = text(relation.get("to"));
                        if (StringUtils.isNotBlank(to)) {
                            out.append(" -> ").append(to.strip());
                        }
                    }
                }
            }

            for (Object valueItem : list(model.get("columnValues"))) {
                if (!(valueItem instanceof Map<?, ?> value)) {
                    continue;
                }
                String column = text(value.get("column"));
                if (StringUtils.isBlank(column)) {
                    continue;
                }
                String valuesError = text(value.get("valuesError"));
                if (StringUtils.isNotBlank(valuesError)) {
                    out.append("\nvalues ").append(column.strip())
                            .append(": unavailable — ").append(truncate(valuesError.strip(), 200));
                    continue;
                }
                List<String> rendered = new ArrayList<>();
                for (Object raw : list(value.get("values"))) {
                    rendered.add(raw instanceof Map<?, ?> || raw instanceof List<?>
                            ? truncate(JSON.toJSONString(raw), 120)
                            : text(raw));
                }
                if (!rendered.isEmpty()) {
                    out.append("\nvalues ").append(column.strip())
                            .append(": ").append(String.join(", ", rendered));
                    if (Boolean.TRUE.equals(value.get("truncated"))) {
                        out.append(" …");
                    }
                }
            }
        }
        appendMissingModels(out, data);
        String hint = text(data.get("hint"));
        if (StringUtils.isNotBlank(hint)) {
            out.append("\nhint: ").append(hint.strip());
        }
        return out.toString();
    }

    private static void appendMissingModels(StringBuilder out, Map<?, ?> data) {
        List<String> missing = new ArrayList<>();
        for (Object item : list(data.get("missing"))) {
            String code = text(item);
            if (StringUtils.isNotBlank(code)) {
                missing.add(code.strip());
            }
        }
        if (!missing.isEmpty()) {
            out.append("\nmissing: ").append(String.join(", ", missing));
        }
    }

    private static String renderColumnList(List<?> columns) {
        List<String> rendered = new ArrayList<>();
        for (Object item : columns) {
            if (!(item instanceof Map<?, ?> column)) {
                continue;
            }
            String id = text(column.get("id"));
            if (StringUtils.isBlank(id)) {
                continue;
            }
            String type = text(column.get("type"));
            rendered.add(StringUtils.isBlank(type)
                    ? id.strip()
                    : id.strip() + "(" + type.strip() + ")");
        }
        return String.join(", ", rendered);
    }

    // ---- session_search ----

    private static String projectSessionSearch(Map<?, ?> data) {
        Map<?, ?> payload = data;
        Object nestedResult = data.get("result");
        if (nestedResult instanceof Map<?, ?> resultMap) {
            payload = resultMap;
        } else if (nestedResult instanceof String raw) {
            try {
                Object parsed = JSON.parse(raw);
                if (parsed instanceof Map<?, ?> resultMap) {
                    payload = resultMap;
                }
            } catch (Exception ignored) {
                return null;
            }
        }

        String mode = text(payload.get("mode"));
        if ("read".equals(mode) || "scroll".equals(mode)) {
            return projectSessionMessages(payload);
        }
        if ("discover".equals(mode)) {
            return projectSessionDiscover(payload);
        }
        if ("browse".equals(mode)) {
            return projectSessionBrowse(payload);
        }
        return null;
    }

    private static final int SESSION_SEARCH_MAX_CHARS = 9_000;
    private static final int SESSION_DISCOVER_FULL_RESULT_LIMIT = 2;
    private static final int SESSION_DISCOVER_FULL_CONTENT_MAX_CHARS = 1_800;
    private static final int SESSION_DISCOVER_EVIDENCE_MAX_CHARS = 1_200;

    private static String projectSessionMessages(Map<?, ?> data) {
        List<?> messages = list(data.get("messages"));
        StringBuilder header = new StringBuilder();
        header.append(text(data.get("mode")))
                .append(" session_id=").append(StringUtils.defaultString(text(data.get("session_id"))))
                .append(" message_count=").append(intOf(data.get("message_count"), messages.size()));
        if (data.get("truncated") != null) {
            header.append(" truncated=").append(data.get("truncated"));
        }
        if (data.get("messages_before") != null) {
            header.append(" messages_before=").append(data.get("messages_before"));
        }
        if (data.get("messages_after") != null) {
            header.append(" messages_after=").append(data.get("messages_after"));
        }
        String prefix = header.toString();
        int totalMessages = intOf(data.get("message_count"), messages.size());
        int maxPerMessage = totalMessages <= 8 ? 1_400 : 100;
        int perMessage = messages.isEmpty()
                ? 0
                : Math.max(120, Math.min(maxPerMessage,
                (SESSION_SEARCH_MAX_CHARS - prefix.length() - 200) / messages.size()));
        String rendered = renderSessionMessages(prefix, messages, perMessage);
        for (int attempt = 0; attempt < 3 && rendered.length() > SESSION_SEARCH_MAX_CHARS; attempt++) {
            perMessage = Math.max(80, perMessage * 3 / 4);
            rendered = renderSessionMessages(prefix, messages, perMessage);
        }
        return rendered.length() <= SESSION_SEARCH_MAX_CHARS
                ? rendered
                : ToolObservationSerializer.truncateForLlm(rendered, SESSION_SEARCH_MAX_CHARS);
    }

    private static String renderSessionMessages(String prefix, List<?> messages, int perMessage) {
        StringBuilder out = new StringBuilder(prefix);
        for (Object item : messages) {
            if (!(item instanceof Map<?, ?> row)) {
                continue;
            }
            String role = StringUtils.defaultString(text(row.get("role")));
            String content = StringUtils.defaultString(text(row.get("content")));
            int cap = "USER".equalsIgnoreCase(role)
                    ? Math.max(perMessage, Math.min(1_200, perMessage * 2))
                    : perMessage;
            out.append("\n[id=").append(StringUtils.defaultString(text(row.get("id"))))
                    .append(" seq=").append(StringUtils.defaultString(text(row.get("seq_no"))))
                    .append(" role=").append(role).append("] ")
                    .append(truncate(content.strip(), cap));
        }
        return out.toString();
    }

    private static String projectSessionDiscover(Map<?, ?> data) {
        List<?> results = list(data.get("results"));
        StringBuilder out = new StringBuilder("discover count=")
                .append(intOf(data.get("count"), results.size()));
        String backend = text(data.get("search_backend"));
        if (StringUtils.isNotBlank(backend)) {
            out.append(" backend=").append(backend);
        }
        if (Boolean.TRUE.equals(data.get("fallback"))) {
            out.append(" fallback=true");
            List<?> fallbackTerms = list(data.get("fallback_terms"));
            if (!fallbackTerms.isEmpty()) {
                out.append(" fallback_terms=").append(StringUtils.join(fallbackTerms, ","));
            }
        }
        if (!results.isEmpty()) {
            out.append("\nconflict_policy=Prefer the newest last_active_at as current truth "
                    + "unless the question explicitly asks about an earlier or historical state.");
        }
        List<?> labelEvidence = list(data.get("label_evidence"));
        if (!labelEvidence.isEmpty()) {
            out.append("\nlabel_evidence=ranked matches from the complete retrieved context:");
            for (Object evidenceItem : labelEvidence) {
                if (!(evidenceItem instanceof Map<?, ?> evidenceRow)) {
                    continue;
                }
                out.append("\n  label=").append(text(evidenceRow.get("label")))
                        .append(" score=").append(text(evidenceRow.get("score")))
                        .append(" sample=")
                        .append(truncate(text(evidenceRow.get("sample")), 360));
                if (out.length() >= SESSION_SEARCH_MAX_CHARS) {
                    break;
                }
            }
        }
        for (int index = 0; index < results.size(); index++) {
            Object item = results.get(index);
            if (!(item instanceof Map<?, ?> row)) {
                continue;
            }
            out.append("\n- session=").append(StringUtils.defaultString(text(row.get("session_id"))))
                    .append(" match=").append(StringUtils.defaultString(text(row.get("match_message_id"))))
                    .append(" role=").append(StringUtils.defaultString(text(row.get("matched_role"))));
            String title = text(row.get("title"));
            if (StringUtils.isNotBlank(title)) {
                out.append(" title=").append(truncate(title, 120));
            }
            String lastActiveAt = text(row.get("last_active_at"));
            if (StringUtils.isNotBlank(lastActiveAt)) {
                out.append(" last_active_at=").append(truncate(lastActiveAt, 80));
            }
            Object searchScore = row.get("search_score");
            if (searchScore != null) {
                out.append(" search_score=").append(searchScore);
            }
            if (Boolean.TRUE.equals(row.get("content_truncated"))) {
                out.append(" content_truncated=true");
            }

            String content = text(row.get("content"));
            String snippet = text(row.get("snippet"));
            List<?> evidenceWindows = list(row.get("evidence_windows"));
            boolean useFullContent = index < SESSION_DISCOVER_FULL_RESULT_LIMIT
                    && StringUtils.isNotBlank(content)
                    && content.length() <= SESSION_DISCOVER_FULL_CONTENT_MAX_CHARS;
            if (useFullContent) {
                int remaining = SESSION_SEARCH_MAX_CHARS - out.length() - 32;
                int cap = Math.max(0, Math.min(SESSION_DISCOVER_FULL_CONTENT_MAX_CHARS, remaining));
                if (cap > 0) {
                    String normalized = content.strip();
                    out.append("\n  content: ").append(truncate(normalized, cap));
                    if (normalized.length() > cap) {
                        out.append(" content_truncated_at_observation_budget=true");
                    }
                }
            } else if (!evidenceWindows.isEmpty()) {
                for (int windowIndex = 0; windowIndex < evidenceWindows.size(); windowIndex++) {
                    String evidenceWindow = text(evidenceWindows.get(windowIndex));
                    if (StringUtils.isBlank(evidenceWindow)) {
                        continue;
                    }
                    out.append("\n  evidence_window[").append(windowIndex + 1).append("]: ")
                            .append(truncate(
                                    evidenceWindow.strip(),
                                    SESSION_DISCOVER_EVIDENCE_MAX_CHARS));
                    if (out.length() >= SESSION_SEARCH_MAX_CHARS) {
                        break;
                    }
                }
                if (StringUtils.isNotBlank(content)) {
                    out.append(" content_omitted_large=true");
                }
            } else if (StringUtils.isNotBlank(snippet)) {
                out.append("\n  evidence: ")
                        .append(truncate(snippet.strip(), SESSION_DISCOVER_EVIDENCE_MAX_CHARS));
                if (StringUtils.isNotBlank(content)) {
                    out.append(" content_omitted_large=true");
                }
            }
            if (out.length() >= SESSION_SEARCH_MAX_CHARS) {
                break;
            }
        }
        return out.length() <= SESSION_SEARCH_MAX_CHARS
                ? out.toString()
                : ToolObservationSerializer.truncateForLlm(out.toString(), SESSION_SEARCH_MAX_CHARS);
    }

    private static String projectSessionBrowse(Map<?, ?> data) {
        List<?> results = list(data.get("results"));
        StringBuilder out = new StringBuilder("browse count=")
                .append(intOf(data.get("count"), results.size()));
        for (Object item : results) {
            if (!(item instanceof Map<?, ?> row)) {
                continue;
            }
            out.append("\n- session=").append(StringUtils.defaultString(text(row.get("session_id"))));
            String title = text(row.get("title"));
            if (StringUtils.isNotBlank(title)) {
                out.append(" title=").append(truncate(title, 120));
            }
            String preview = text(row.get("preview"));
            if (StringUtils.isNotBlank(preview)) {
                out.append("\n  ").append(truncate(preview.strip(), 240));
            }
        }
        return out.toString();
    }

    // ---- WebSearch ----

    /** 单条命中摘要的截断长度：200 会把一句话结论截断，300 能保住大多数摘要的主干。 */
    static final int SNIPPET_MAX_CHARS = 300;

    private static String projectWebSearch(Map<?, ?> data) {
        List<?> hits = list(data.get("hits"));
        StringBuilder out = new StringBuilder();
        Map<?, ?> timeFilter = data.get("timeFilter") instanceof Map<?, ?> map ? map : null;
        if (timeFilter != null) {
            appendWebSearchTimeFilter(out, timeFilter);
        }
        Map<?, ?> imageResult = data.get("imageResult") instanceof Map<?, ?> map ? map : null;
        if (imageResult != null && Boolean.TRUE.equals(imageResult.get("requested"))) {
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append("Image results: ")
                    .append(Boolean.TRUE.equals(imageResult.get("applied"))
                            ? "returned as URLs"
                            : "not supported by provider");
        }
        if (out.length() > 0) {
            out.append("\n\n");
        }
        String summary = text(data.get("summary"));
        if (StringUtils.isNotBlank(summary)) {
            out.append("Summary:\n").append(summary.strip()).append("\n\n");
        }
        if (hits.isEmpty()) {
            out.append("No results found");
        } else {
            int index = 1;
            for (Object item : hits) {
                if (!(item instanceof Map<?, ?> row)) {
                    return null;
                }
                String url = text(row.get("url"));
                if (StringUtils.isBlank(url)) {
                    return null;
                }
                if (out.length() > 0) {
                    out.append('\n');
                }
                out.append('[').append(index++).append("] ").append(StringUtils.defaultString(text(row.get("title"))))
                        .append('\n').append("    ").append(url);
                String snippet = text(row.get("snippet"));
                if (StringUtils.isNotBlank(snippet)) {
                    out.append('\n').append("    ").append(truncate(snippet.strip(), SNIPPET_MAX_CHARS));
                }
                String publishedDate = StringUtils.defaultIfBlank(text(row.get("publishedDate")), "unknown");
                out.append('\n').append("    Published: ").append(publishedDate);
                String author = text(row.get("author"));
                if (StringUtils.isNotBlank(author) && !"unknown".equalsIgnoreCase(author)) {
                    out.append('\n').append("    Author: ").append(truncate(author.strip(), 120));
                }
                appendWebSearchImages(out, row.get("images"));
            }
        }
        // 引用要求本身就是固定提示，不必作为独立字段重复占位。
        out.append("\n\nCite sources with markdown hyperlinks.");
        return out.toString();
    }

    private static void appendWebSearchTimeFilter(StringBuilder out, Map<?, ?> timeFilter) {
        String start = text(timeFilter.get("startDate"));
        String end = text(timeFilter.get("endDate"));
        if (StringUtils.isAllBlank(start, end)) {
            return;
        }
        String range = StringUtils.defaultString(start) + ".." + StringUtils.defaultString(end);
        String mode = text(timeFilter.get("mode"));
        String modeText;
        if (Boolean.TRUE.equals(timeFilter.get("applied"))) {
            modeText = "provider".equals(mode) ? "applied by provider" : "query hint only";
        } else {
            modeText = "not applied";
        }
        out.append("Time filter: ").append(range).append(" (").append(modeText).append(')');
    }

    private static void appendWebSearchImages(StringBuilder out, Object rawImages) {
        if (!(rawImages instanceof List<?> images) || images.isEmpty()) {
            return;
        }
        List<String> rendered = new ArrayList<>();
        for (Object raw : images) {
            if (rendered.size() >= 6) {
                break;
            }
            if (raw instanceof Map<?, ?> image) {
                String imageUrl = StringUtils.firstNonBlank(
                        text(image.get("imageUrl")), text(image.get("url")));
                if (StringUtils.isBlank(imageUrl)) {
                    continue;
                }
                String pageUrl = text(image.get("pageUrl"));
                rendered.add(StringUtils.isNotBlank(pageUrl) && !pageUrl.equals(imageUrl)
                        ? imageUrl + " (page: " + pageUrl + ")"
                        : imageUrl);
            } else if (raw != null && StringUtils.isNotBlank(String.valueOf(raw))) {
                rendered.add(String.valueOf(raw).trim());
            }
        }
        if (!rendered.isEmpty()) {
            out.append('\n').append("    Images: ").append(String.join(" | ", rendered));
        }
    }

    // ---- WebFetch ----

    private static String projectWebFetch(Map<?, ?> data) {
        String content = text(data.get("content"));
        if (StringUtils.isBlank(content)) {
            return null;
        }
        StringBuilder out = new StringBuilder(content.stripTrailing());
        if (Boolean.TRUE.equals(data.get("degraded"))) {
            out.append("\n[model extract failed; returned truncated page text]");
        }
        String extractError = text(data.get("extractError"));
        if (StringUtils.isNotBlank(extractError)) {
            out.append("\nextract_error: ").append(extractError);
        }
        // 2xx 是常态，只有非成功状态码才值得占位。
        int status = intOf(data.get("status"), 0);
        if (status >= 400) {
            out.append("\nstatus: ").append(status);
        }
        return out.toString();
    }

    // ---- deep_search ----

    private static String projectDeepSearch(Map<?, ?> data) {
        StringBuilder out = new StringBuilder();
        String answer = text(data.get("answerSummary"));
        if (StringUtils.isNotBlank(answer)) {
            out.append(answer.strip());
        }
        String reportFileName = text(data.get("reportFileName"));
        if (StringUtils.isNotBlank(reportFileName)) {
            out.append("\n\n## Output File\n");
            if (Boolean.TRUE.equals(data.get("reportSaved"))) {
                out.append("报告已保存到工作区：")
                        .append(reportFileName)
                        .append("。直接引用该文件，无需重复写入。");
            } else {
                out.append("报告文件：")
                        .append(reportFileName)
                        .append("（上传状态未确认，请勿声称已落盘）。");
            }
        }
        appendChapters(out, data.get("chapters"));
        appendSearchResults(out, data.get("results"));
        return out.length() == 0 ? null : out.toString();
    }

    private static void appendChapters(StringBuilder out, Object chapters) {
        if (!(chapters instanceof List<?> items) || items.isEmpty()) {
            return;
        }
        out.append("\n\n## Chapters");
        for (Object item : items) {
            if (!(item instanceof Map<?, ?> chapter)) {
                continue;
            }
            out.append("\n### ").append(StringUtils.defaultString(text(chapter.get("title"))));
            String summary = text(chapter.get("summary"));
            if (StringUtils.isNotBlank(summary)) {
                out.append('\n').append(summary.strip());
            }
        }
    }

    private static void appendSearchResults(StringBuilder out, Object results) {
        if (!(results instanceof List<?> items) || items.isEmpty()) {
            return;
        }
        out.append("\n\n## Sources");
        for (Object item : items) {
            if (!(item instanceof Map<?, ?> row)) {
                continue;
            }
            String query = text(row.get("query"));
            out.append("\n- ").append(StringUtils.defaultString(query));
            if (row.get("docs") instanceof List<?> docs) {
                for (Object doc : docs) {
                    if (!(doc instanceof Map<?, ?> d)) {
                        continue;
                    }
                    // 结构化结果写入 link；旧回放数据仍可能是 url。
                    String url = StringUtils.firstNonBlank(text(d.get("link")), text(d.get("url")));
                    if (StringUtils.isBlank(url)) {
                        continue;
                    }
                    out.append("\n    ").append(StringUtils.defaultString(text(d.get("title"))));
                    String year = shortYear(text(d.get("publishedDate")));
                    if (year != null) {
                        out.append(" (").append(year).append(")");
                    }
                    out.append(" — ").append(url);
                }
            }
        }
    }

    private static String shortYear(String raw) {
        String value = StringUtils.trimToEmpty(raw);
        if (value.isEmpty() || "unknown".equalsIgnoreCase(value)) {
            return null;
        }
        String year = StringUtils.left(value, 4);
        return StringUtils.isNumeric(year) ? year : null;
    }

    // ---- skill_view / skills_search ----

    private static String projectSkillView(Map<?, ?> data) {
        String content = text(data.get("content"));
        if (StringUtils.isBlank(content)) {
            return null;
        }
        StringBuilder out = new StringBuilder(content.stripTrailing());
        if (Boolean.TRUE.equals(data.get("is_binary"))) {
            out.append("\n[binary file]");
        }
        String file = text(data.get("file"));
        if (StringUtils.isNotBlank(file)) {
            out.insert(0, file + "\n\n");
        }
        return out.toString();
    }

    private static String projectSkillsSearch(Map<?, ?> data) {
        List<?> items = list(data.get("items"));
        if (items.isEmpty()) {
            return "No skills matched";
        }
        StringBuilder out = new StringBuilder();
        for (Object item : items) {
            if (!(item instanceof Map<?, ?> row)) {
                return null;
            }
            String name = text(row.get("name"));
            if (StringUtils.isBlank(name)) {
                return null;
            }
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append("- ").append(name);
            String description = text(row.get("description"));
            if (StringUtils.isNotBlank(description)) {
                out.append(": ").append(truncate(description.strip(), SNIPPET_MAX_CHARS));
            }
        }
        return out.toString();
    }

    // ---- Agent / SendMessage / TaskStop ----

    private static String projectAgent(Map<?, ?> data) {
        String formatted = AgentOutputFormatter.formatForModel(data);
        if (formatted != null) {
            return formatted;
        }
        String error = StringUtils.firstNonBlank(
                text(data.get("errorMsg")), text(data.get("error")), text(data.get("message")));
        if (StringUtils.isBlank(error)) {
            return null;
        }
        String errorCode = StringUtils.firstNonBlank(text(data.get("errorCode")), text(data.get("code")));
        StringBuilder out = new StringBuilder("Error: ");
        if (StringUtils.isNotBlank(errorCode) && !error.contains(errorCode)) {
            out.append(errorCode).append(": ");
        }
        out.append(error.strip());
        String hint = StringUtils.firstNonBlank(text(data.get("suggestion")), text(data.get("hint")));
        if (StringUtils.isNotBlank(hint)) {
            out.append("\nsuggestion: ").append(hint.strip());
        }
        return out.toString();
    }

    /**
     * AgentList：每行只保留 agentId、状态、一句话说明和失败原因。
     * 时间戳、callerAgentId、childSessionId 都是给账本/前端用的，模型不需要。
     */
    private static String projectAgentList(Map<?, ?> data) {
        List<?> agents = list(data.get("agents"));
        if (agents.isEmpty()) {
            String error = StringUtils.firstNonBlank(
                    text(data.get("errorMsg")), text(data.get("error")));
            return StringUtils.isBlank(error) ? "(no child agents)" : "Error: " + error.strip();
        }
        StringBuilder out = new StringBuilder("agents (")
                .append(intOf(data.get("count"), agents.size())).append("):");
        for (Object item : agents) {
            if (!(item instanceof Map<?, ?> row)) {
                continue;
            }
            String agentId = text(row.get("agentId"));
            if (StringUtils.isBlank(agentId)) {
                continue;
            }
            out.append("\n- ").append(agentId.strip());
            String status = text(row.get("status"));
            if (StringUtils.isNotBlank(status)) {
                out.append(" [").append(status.strip()).append(']');
            }
            String description = text(row.get("description"));
            if (StringUtils.isNotBlank(description)) {
                out.append(' ').append(truncate(description.strip(), 200));
            }
            String agentType = text(row.get("agentType"));
            if (StringUtils.isNotBlank(agentType)) {
                out.append(" (").append(agentType.strip()).append(')');
            }
            if (Boolean.TRUE.equals(row.get("canResume"))) {
                out.append(" — resumable via send_message");
            }
            String error = text(row.get("errorMsg"));
            if (StringUtils.isNotBlank(error)) {
                out.append("\n  error: ").append(truncate(error.strip(), 300));
            }
        }
        if (Boolean.TRUE.equals(data.get("truncated"))) {
            out.append("\n[truncated: showing ").append(intOf(data.get("count"), agents.size())).append(']');
        }
        return out.toString();
    }

    private static String projectSendMessage(Map<?, ?> data) {
        String message = text(data.get("message"));
        if (StringUtils.isNotBlank(message)) {
            return message.strip();
        }
        String agentId = text(data.get("agentId"));
        String target = StringUtils.defaultIfBlank(agentId, text(data.get("taskId")));
        String messageId = StringUtils.defaultString(text(data.get("messageId")));
        if ("success".equalsIgnoreCase(text(data.get("status")))) {
            String delivery = text(data.get("delivery"));
            String resolvedTarget = StringUtils.defaultIfBlank(target, "unknown");
            if ("queued".equalsIgnoreCase(delivery)) {
                return "Message queued for delivery to " + resolvedTarget + " at its next tool round.";
            }
            if ("steered".equalsIgnoreCase(delivery)) {
                return "Message " + messageId + " was sent to its active turn for local agent "
                        + resolvedTarget + ".";
            }
            if ("resumed_background".equalsIgnoreCase(delivery)) {
                return "Agent \"" + resolvedTarget
                        + "\" was resumed in the background with your message. "
                        + "You'll be notified when it finishes.";
            }
            return "Message " + messageId + " was queued for local agent " + resolvedTarget + ".";
        }
        if ("failed".equalsIgnoreCase(text(data.get("status")))) {
            return "Message " + messageId + " failed to send to local agent "
                    + StringUtils.defaultIfBlank(target, "unknown") + ": "
                    + StringUtils.defaultIfBlank(text(data.get("error")), "unknown error") + ".";
        }
        return null;
    }

    private static String projectTaskStop(Map<?, ?> data) {
        String message = text(data.get("message"));
        if (StringUtils.isBlank(message)) {
            return null;
        }
        return message.strip();
    }

    // ---- TodoWrite ----

    private static String projectTaskList(Map<?, ?> data) {
        List<?> tasks = list(data.get("tasks"));
        if (tasks.isEmpty()) {
            String message = text(data.get("message"));
            return StringUtils.isBlank(message) ? "(no tasks)" : message;
        }
        StringBuilder out = new StringBuilder();
        for (Object item : tasks) {
            if (!(item instanceof Map<?, ?> row)) {
                continue;
            }
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(renderTask(row));
        }
        return out.toString();
    }

    /** 任务行只保留 id / 状态 / 标题。 */
    private static String renderTask(Map<?, ?> row) {
        String id = StringUtils.firstNonBlank(text(row.get("id")), text(row.get("task_id")));
        String status = text(row.get("status"));
        String subject = StringUtils.firstNonBlank(text(row.get("subject")), text(row.get("description")));
        StringBuilder out = new StringBuilder("- ");
        if (StringUtils.isNotBlank(id)) {
            out.append('[').append(id).append("] ");
        }
        if (StringUtils.isNotBlank(status)) {
            out.append(status).append(' ');
        }
        out.append(StringUtils.defaultString(subject));
        return out.toString();
    }

    // ---- EnterPlanMode / ExitPlanMode ----

    private static String projectEnterPlanMode(Map<?, ?> data) {
        // instructions 已由 PlanModePromptInjector 注入 system prompt，工具结果里再塞一份等于双份全文。
        String message = text(data.get("message"));
        if (StringUtils.isBlank(message)) {
            return null;
        }
        StringBuilder out = new StringBuilder(message);
        String planFilePath = text(data.get("planFilePath"));
        if (StringUtils.isNotBlank(planFilePath)) {
            out.append("\nplanFilePath: ").append(planFilePath);
        }
        return out.toString();
    }

    private static String projectExitPlanMode(Map<?, ?> data) {
        // message 里已含 approved / feedback / restoredMode 与计划正文，plan 字段是第二份同样的内容。
        String message = text(data.get("message"));
        if (StringUtils.isBlank(message)) {
            return null;
        }
        return message.stripTrailing();
    }

    // ---- AskUserQuestion / RequestDesktopControl ----

    private static String projectAskUserQuestion(Map<?, ?> data) {
        StringBuilder out = new StringBuilder();
        String message = text(data.get("message"));
        if (StringUtils.isNotBlank(message)) {
            out.append(message);
        }
        if (data.get("answers") != null) {
            if (out.length() > 0) {
                out.append("\n\n");
            }
            out.append("answers: ").append(JSON.toJSONString(data.get("answers")));
        }
        String questionId = text(data.get("questionId"));
        if (StringUtils.isNotBlank(questionId)) {
            out.append("\nquestionId: ").append(questionId);
        }
        return out.length() == 0 ? null : out.toString();
    }

    private static String projectDesktopControl(Map<?, ?> data) {
        String message = text(data.get("message"));
        if (StringUtils.isNotBlank(message)) {
            return message;
        }
        StringBuilder out = new StringBuilder();
        String status = text(data.get("status"));
        if (StringUtils.isNotBlank(status)) {
            out.append("status: ").append(status);
        }
        String reason = text(data.get("reason"));
        if (StringUtils.isNotBlank(reason)) {
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append("reason: ").append(reason);
        }
        return out.length() == 0 ? null : out.toString();
    }

    // ---- canvas ----

    private static String projectCanvasPublish(Map<?, ?> data) {
        String message = text(data.get("message"));
        if (StringUtils.isBlank(message)) {
            return null;
        }
        StringBuilder out = new StringBuilder(message);
        String relativePath = text(data.get("relativePath"));
        if (StringUtils.isNotBlank(relativePath)) {
            out.append('\n').append(relativePath);
        }
        String title = text(data.get("title"));
        if (StringUtils.isNotBlank(title)) {
            out.append("\ntitle: ").append(title);
        }
        if (Boolean.TRUE.equals(data.get("salvaged"))) {
            out.append("\n[html salvaged]");
        }
        return out.toString();
    }

    // ---- ToolSearch / ToolDescribe / memory ----

    private static String projectToolSearch(Map<?, ?> data) {
        List<?> matches = list(data.get("matches"));
        StringBuilder out = new StringBuilder();
        if (matches.isEmpty()) {
            out.append("No tools matched.");
        } else {
            for (Object item : matches) {
                if (!(item instanceof Map<?, ?> row)) {
                    return null;
                }
                String name = text(row.get("name"));
                if (StringUtils.isBlank(name)) {
                    continue;
                }
                if (out.length() > 0) {
                    out.append('\n');
                }
                out.append("- ").append(name);
                String description = text(row.get("description"));
                if (StringUtils.isNotBlank(description)) {
                    out.append(": ").append(truncate(description.strip(), SNIPPET_MAX_CHARS));
                }
            }
        }
        String hint = text(data.get("hint"));
        if (StringUtils.isNotBlank(hint)) {
            out.append("\n\n").append(hint);
        }
        return out.toString();
    }

    private static String projectToolDescribe(Map<?, ?> data) {
        String description = text(data.get("description"));
        if (StringUtils.isBlank(description)) {
            return null;
        }
        StringBuilder out = new StringBuilder(description.strip());
        Object parameters = data.get("parameters");
        if (parameters != null) {
            out.append("\n\nparameters: ").append(JSON.toJSONString(parameters));
        }
        return out.toString();
    }

    /**
     * ToolCall 只在包装层校验失败时成为 toolName（正常调用会被 pipeline 解包成真实工具）。
     * 模型只需知道失败原因和重试方式，不需要重复整份被调工具的参数 schema。
     */
    private static String projectToolCall(Map<?, ?> data) {
        String error = StringUtils.firstNonBlank(
                text(data.get("error")), text(data.get("errorMsg")), text(data.get("message")));
        if (StringUtils.isBlank(error)) {
            return null;
        }
        StringBuilder out = new StringBuilder("Error: ").append(error.strip());
        String hint = StringUtils.firstNonBlank(text(data.get("hint")), text(data.get("suggestion")));
        if (StringUtils.isNotBlank(hint)) {
            out.append("\nsuggestion: ").append(hint.strip());
        }
        return out.toString();
    }

    /**
     * get_ui_components 正常返回已是紧凑目录文本，不经过 Map 投影；
     * 这里只兜住结构化返回的少量场景，避免整包目录/源码进入上下文。
     */
    private static String projectUiComponents(Map<?, ?> data) {
        String text = StringUtils.firstNonBlank(
                text(data.get("index")), text(data.get("components")), text(data.get("catalog")));
        if (StringUtils.isBlank(text)) {
            return null;
        }
        return text.stripTrailing();
    }

    private static String projectMemory(Map<?, ?> data) {
        String message = text(data.get("message"));
        StringBuilder out = new StringBuilder(StringUtils.defaultString(message));
        Object results = data.get("results");
        if (results instanceof List<?> items && !items.isEmpty()) {
            if (out.length() > 0) {
                out.append("\n\n");
            }
            for (int index = 0; index < items.size(); index++) {
                if (!(items.get(index) instanceof Map<?, ?> row)) {
                    continue;
                }
                if (index > 0) {
                    out.append('\n');
                }
                out.append("- op ").append(index + 1).append(": ")
                        .append(Boolean.TRUE.equals(row.get("success")) ? "success" : "failed");
                String itemMessage = text(row.get("message"));
                if (StringUtils.isNotBlank(itemMessage)) {
                    out.append("; ").append(itemMessage.strip());
                }
                if (Boolean.TRUE.equals(row.get("staged"))) {
                    out.append(" [staged]");
                }
                if (Boolean.TRUE.equals(row.get("no_change"))) {
                    out.append(" [no change]");
                }
            }
        }
        if (Boolean.TRUE.equals(data.get("staged"))) {
            out.append("\n[staged]");
        }
        if (Boolean.TRUE.equals(data.get("no_change"))) {
            out.append("\n[no change]");
        }
        int used = intOf(data.get("used_chars"), 0);
        int limit = intOf(data.get("limit_chars"), 0);
        if (results instanceof List<?> items) {
            for (Object item : items) {
                if (item instanceof Map<?, ?> row) {
                    used = Math.max(used, intOf(row.get("used_chars"), 0));
                    limit = Math.max(limit, intOf(row.get("limit_chars"), 0));
                }
            }
        }
        if (limit > 0 && (used * 10 >= limit * 8 || !Boolean.TRUE.equals(data.get("success")))) {
            out.append("\nusage: ").append(used).append('/').append(limit);
        }
        return out.length() == 0 ? null : out.toString();
    }

    // ---- code_execution / bash ----

    private static String projectCodeExecution(Map<?, ?> data) {
        StringBuilder out = new StringBuilder();
        String stdout = text(data.get("stdout"));
        String stderr = text(data.get("stderr"));
        if (StringUtils.isNotBlank(stdout)) {
            out.append(stdout.stripTrailing());
        }
        if (StringUtils.isNotBlank(stderr)) {
            if (out.length() > 0) {
                out.append("\n\n");
            }
            out.append("stderr:\n").append(stderr.stripTrailing());
        }
        // 非零退出码是业务结果：与 bash 同口径附 exit_code，模型据此判断断言/异常。
        appendIfNotZero(out, data, "exit_code", "exit_code");
        // 通道失败时 error 才是模型要读的；业务结果不带 error 键，traceback 在 stderr。
        String error = text(data.get("error"));
        if (StringUtils.isNotBlank(error)) {
            if (out.length() > 0) {
                out.append("\n\n");
            }
            out.append("Error: ").append(error.stripTrailing());
        }
        if (StringUtils.isBlank(error) && !Boolean.TRUE.equals(data.get("ok"))) {
            String status = text(data.get("status"));
            if (StringUtils.isNotBlank(status) && !"ok".equalsIgnoreCase(status)) {
                out.append(out.length() == 0 ? "" : "\n\n")
                        .append("status: ").append(status);
            }
        }
        appendDistinctResult(out, data, stdout);
        appendDeletedPaths(out, data.get("deleted_files"));
        appendWorkspaceSyncIssues(out, data.get("workspace_sync"));
        // 模型只需要相对路径；URL 属于账本/前端交付元数据，不再进入 code_execution observation。
        appendPaths(out, data.get("produced_files"), "files");
        return out.length() == 0 ? "(no output)" : out.toString();
    }

    private static String projectBash(Map<?, ?> data) {
        StringBuilder out = new StringBuilder();
        String stdout = text(data.get("stdout"));
        String stderr = text(data.get("stderr"));
        if (StringUtils.isNotBlank(stdout)) {
            out.append(stdout.stripTrailing());
        }
        if (StringUtils.isNotBlank(stderr)) {
            if (out.length() > 0) {
                out.append("\n\n");
            }
            out.append("stderr:\n").append(stderr.stripTrailing());
        }
        appendIfNotZero(out, data, "exit_code", "exit_code");
        if (Boolean.TRUE.equals(data.get("timed_out"))) {
            out.append("\n[timed out]");
        }
        if (Boolean.TRUE.equals(data.get("truncated"))) {
            out.append("\n[output truncated]");
        }
        appendError(out, data.get("error"));
        appendDeletedPaths(out, data.get("deleted_files"));
        appendWorkspaceSyncIssues(out, data.get("workspace_sync"));
        appendPaths(out, data.get("produced_files"), "files");
        return out.length() == 0 ? "(no output)" : out.toString();
    }

    private static String projectShellSession(Map<?, ?> data) {
        StringBuilder out = new StringBuilder();
        String output = text(data.get("output"));
        if (StringUtils.isNotBlank(output)) {
            out.append(output.stripTrailing());
        }
        String status = text(data.get("status"));
        String sessionId = text(data.get("session_id"));
        if (sessionId != null && isShellRunningStatus(status)) {
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append("[session ").append(sessionId).append(" is still running; poll with write_stdin]");
        } else if (sessionId != null && ("lost".equals(status) || "terminated".equals(status))) {
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append("[session ").append(sessionId).append(" status: ").append(status).append(']');
        }
        appendIfNotZero(out, data, "exit_code", "exit_code");
        appendIfNotZero(out, data, "command_exit_code", "command_exit_code");
        if (Boolean.TRUE.equals(data.get("timed_out"))) {
            out.append("\n[timed out]");
        }
        if (Boolean.TRUE.equals(data.get("truncated"))) {
            out.append("\n[output truncated]");
        }
        String syncWarning = text(data.get("sync_warning"));
        if (StringUtils.isNotBlank(syncWarning)) {
            out.append("\nworkspace sync warning: ").append(syncWarning);
        }
        return out.length() == 0 ? "(no output)" : out.toString();
    }

    private static boolean isShellRunningStatus(String status) {
        return "starting".equals(status)
                || "running_command".equals(status)
                || "syncing".equals(status)
                || "exiting".equals(status);
    }

    // ---- code_mode ----

    private static String projectCodeMode(Map<?, ?> data) {
        StringBuilder out = new StringBuilder();
        String errorCode = text(data.get("error_code"));
        String message = text(data.get("message"));
        if (StringUtils.isNotBlank(errorCode) || StringUtils.isNotBlank(message)) {
            out.append("Error: ");
            if (StringUtils.isNotBlank(errorCode)) {
                out.append(errorCode);
                if (StringUtils.isNotBlank(message) && !message.contains(errorCode)) {
                    out.append(": ");
                }
            }
            if (StringUtils.isNotBlank(message) && !out.toString().contains(message)) {
                out.append(message.strip());
            }
        }
        Object rawResult = data.get("result");
        if (rawResult != null) {
            String result = rawResult instanceof String value ? value : JSON.toJSONString(rawResult);
            if (StringUtils.isNotBlank(result) && !out.toString().contains(result.strip())) {
                out.append(out.length() == 0 ? "" : "\n\n").append(result.stripTrailing());
            }
        }
        appendCodeModeFailures(out, data.get("failures"));
        appendCodeModeLogs(out, data.get("logs"));
        appendPaths(out, data.get("produced_files"), "files");
        return out.length() == 0 ? "(no output)" : out.toString();
    }

    /**
     * 内部命令失败不改变外层状态，但必须让模型看见；只给前 5 条，避免长错误列表塞回上下文。
     */
    private static void appendCodeModeFailures(StringBuilder out, Object rawFailures) {
        if (!(rawFailures instanceof List<?> failures) || failures.isEmpty()) {
            return;
        }
        out.append("\n\ninternal failures (").append(failures.size()).append("):");
        int shown = 0;
        for (Object item : failures) {
            if (shown >= 5) {
                out.append("\n- ...");
                break;
            }
            shown++;
            // CodeModeTool 放的是 CodeModeFailure POJO 列表（账本 JSON
            // 序列化无碍），投影前必须归一化，否则逐项明细被吞、模型
            // 只看到空的 internal failures 头（flush 冲突同理）。
            Map<?, ?> failure = asMap(item);
            if (failure != null) {
                out.append("\n- ")
                        .append(StringUtils.defaultString(text(failure.get("capability"))))
                        .append(" ")
                        .append(StringUtils.defaultString(text(failure.get("args"))))
                        .append(": ")
                        .append(StringUtils.defaultString(truncate(text(failure.get("error")), 300)));
            }
        }
    }

    private static void appendCodeModeLogs(StringBuilder out, Object rawLogs) {
        if (!(rawLogs instanceof List<?> logs) || logs.isEmpty()) {
            return;
        }
        List<String> diagnostics = new ArrayList<>();
        int totalChars = 0;
        for (Object item : logs) {
            String line = text(item);
            if (StringUtils.isBlank(line)) {
                continue;
            }
            String normalized = line.strip();
            String lower = normalized.toLowerCase(Locale.ROOT);
            if (!lower.contains("[warn]") && !lower.contains("[error]")
                    && !lower.contains("warning") && !lower.contains("error:")) {
                continue;
            }
            String bounded = truncate(normalized, 500);
            if (totalChars + bounded.length() > 8_000 || diagnostics.size() >= 20) {
                break;
            }
            diagnostics.add(bounded);
            totalChars += bounded.length();
        }
        if (diagnostics.isEmpty()) {
            return;
        }
        out.append("\n\nlogs (warnings/errors):");
        for (String line : diagnostics) {
            out.append("\n").append(line);
        }
    }

    private static void appendFailureMessage(StringBuilder out, Map<?, ?> data) {
        String message = text(data.get("message"));
        if (StringUtils.isNotBlank(message) && isFailureData(data)) {
            out.append("Error: ").append(message.strip());
        }
    }

    private static boolean isFailureData(Map<?, ?> data) {
        return Boolean.FALSE.equals(data.get("ok"))
                || "tool_error".equalsIgnoreCase(text(data.get("type")));
    }

    private static void appendWarnings(StringBuilder out, Map<?, ?> data) {
        appendWarningList(out, "warnings", data.get("warnings"));
        appendWarningList(out, "lint_warnings", data.get("lint_warnings"));
    }

    private static void appendWarningList(StringBuilder out, String label, Object rawWarnings) {
        if (!(rawWarnings instanceof List<?> warnings) || warnings.isEmpty()) {
            return;
        }
        StringBuilder section = new StringBuilder();
        for (Object item : warnings) {
            String warning = text(item);
            if (StringUtils.isNotBlank(warning)) {
                section.append("\n- ").append(truncate(warning.strip(), 500));
            }
        }
        if (section.length() > 0) {
            out.append(out.length() == 0 ? "" : "\n\n")
                    .append(label).append(':').append(section);
        }
    }

    private static void appendField(StringBuilder out, String label, String value) {
        if (StringUtils.isBlank(value)) {
            return;
        }
        if (out.length() > 0) {
            out.append('\n');
        }
        out.append(label).append(": ").append(value);
    }

    // ---- 文档读取 / 数据处理 ----

    private static String projectDocRead(Map<?, ?> data) {
        StringBuilder out = new StringBuilder();
        appendFailureMessage(out, data);
        if (Boolean.TRUE.equals(data.get("ok")) && StringUtils.isBlank(text(data.get("data")))
                && StringUtils.isBlank(text(data.get("content")))) {
            String message = text(data.get("message"));
            if (StringUtils.isNotBlank(message)) {
                out.append(message.strip());
            }
        }
        Object payload = data.get("data");
        if (payload == null) {
            // 失败载荷只有 message 时，不能把同一句错误再输出一遍。
            payload = data.get("content");
        }
        if (payload != null) {
            String body = payload instanceof String value ? value : JSON.toJSONString(payload);
            if (StringUtils.isNotBlank(body) && !out.toString().contains(body.strip())) {
                out.append(out.length() == 0 ? "" : "\n\n").append(body.stripTrailing());
            }
        }
        appendPaths(out, data.get("produced_files"), "files");
        if (out.length() == 0) {
            String message = text(data.get("message"));
            return StringUtils.isBlank(message) ? "(no output)" : message;
        }
        return out.toString();
    }

    // ---- data_analysis ----

    private static String projectDataAnalysis(Map<?, ?> data) {
        StringBuilder out = new StringBuilder();
        appendFailureMessage(out, data);
        String content = text(data.get("content"));
        if (StringUtils.isNotBlank(content) && !out.toString().contains(content.strip())) {
            out.append(out.length() == 0 ? "" : "\n\n").append(content.stripTrailing());
        }
        appendPaths(out, data.get("produced_files"), "files");
        if (out.length() == 0) {
            String message = text(data.get("message"));
            return StringUtils.isBlank(message) ? "(no output)" : message;
        }
        return out.toString();
    }

    // ---- image_generation ----

    private static String projectImageGeneration(Map<?, ?> data) {
        StringBuilder out = new StringBuilder();
        appendFailureMessage(out, data);
        String summary = text(data.get("summary"));
        if (StringUtils.isNotBlank(summary) && !out.toString().contains(summary.strip())) {
            out.append(out.length() == 0 ? "" : "\n\n").append(summary.strip());
        }
        appendPaths(out, data.get("produced_files"), "files");
        if (out.length() == 0) {
            String message = text(data.get("message"));
            return StringUtils.isBlank(message) ? "(no output)" : message;
        }
        return out.toString();
    }

    // ---- MCP resources ----

    private static String projectListMcpResources(Map<?, ?> data) {
        List<?> resources = list(data.get("resources"));
        StringBuilder out = new StringBuilder("resources (")
                .append(intOf(data.get("count"), resources.size())).append("):");
        for (Object item : resources) {
            if (!(item instanceof Map<?, ?> row)) {
                continue;
            }
            String uri = text(row.get("uri"));
            if (StringUtils.isBlank(uri)) {
                continue;
            }
            String name = StringUtils.firstNonBlank(text(row.get("name")), text(row.get("title")));
            String server = text(row.get("server"));
            out.append("\n- ");
            if (StringUtils.isNotBlank(server)) {
                out.append('[').append(server).append("] ");
            }
            out.append(StringUtils.defaultString(name)).append(" — ").append(uri);
            String description = text(row.get("description"));
            if (StringUtils.isNotBlank(description)) {
                out.append("\n  description: ").append(truncate(description.strip(), 300));
            }
        }
        if (Boolean.TRUE.equals(data.get("truncated"))) {
            out.append("\n\n[truncated: showing ").append(intOf(data.get("count"), resources.size()))
                    .append(" of ").append(intOf(data.get("total"), resources.size())).append(']');
        }
        return out.toString();
    }

    private static String projectListMcpResourceTemplates(Map<?, ?> data) {
        List<?> templates = list(data.get("resourceTemplates"));
        StringBuilder out = new StringBuilder("resource templates (")
                .append(intOf(data.get("count"), templates.size())).append("):");
        for (Object item : templates) {
            if (!(item instanceof Map<?, ?> row)) {
                continue;
            }
            String uriTemplate = text(row.get("uriTemplate"));
            if (StringUtils.isBlank(uriTemplate)) {
                continue;
            }
            String name = StringUtils.firstNonBlank(text(row.get("name")), text(row.get("title")));
            String server = text(row.get("server"));
            out.append("\n- ");
            if (StringUtils.isNotBlank(server)) {
                out.append('[').append(server).append("] ");
            }
            out.append(StringUtils.defaultString(name)).append(" — ").append(uriTemplate);
            String description = text(row.get("description"));
            if (StringUtils.isNotBlank(description)) {
                out.append("\n  description: ").append(truncate(description.strip(), 300));
            }
        }
        if (Boolean.TRUE.equals(data.get("truncated"))) {
            out.append("\n\n[truncated: showing ").append(intOf(data.get("count"), templates.size()))
                    .append(" of ").append(intOf(data.get("total"), templates.size())).append(']');
        }
        return out.toString();
    }

    private static String projectReadMcpResource(Map<?, ?> data) {
        StringBuilder out = new StringBuilder();
        appendFailureMessage(out, data);
        String content = text(data.get("content"));
        if (StringUtils.isNotBlank(content) && !out.toString().contains(content.strip())) {
            out.append(out.length() == 0 ? "" : "\n\n").append(content.stripTrailing());
        }
        if (Boolean.TRUE.equals(data.get("truncated"))) {
            out.append("\n\n[content truncated at 40000 chars; "
                    + "use a narrower resource or pagination if available]");
        }
        if (out.length() == 0) {
            String message = text(data.get("message"));
            return StringUtils.isBlank(message) ? "(no content)" : message;
        }
        return out.toString();
    }

    private static String truncate(String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        return value.substring(0, max).stripTrailing() + "…";
    }

    // ---- host_cli / browser ----

    private static String projectBrowser(Map<?, ?> data) {
        String stdout = sanitizeBrowserStdout(text(data.get("stdout")));
        return projectCli(data, stdout);
    }

    private static String projectCli(Map<?, ?> data) {
        return projectCli(data, text(data.get("stdout")));
    }

    private static String projectCli(Map<?, ?> data, String stdout) {
        StringBuilder out = new StringBuilder();
        String stderr = text(data.get("stderr"));
        if (StringUtils.isNotBlank(stdout)) {
            out.append(stdout.stripTrailing());
        }
        if (StringUtils.isNotBlank(stderr)) {
            if (out.length() > 0) {
                out.append("\n\n");
            }
            out.append("stderr:\n").append(stderr.stripTrailing());
        }
        // 只有非默认值才值得占 token；正常退出、未超时、未截断都不说。
        appendIfNotZero(out, data, "exit_code", "exit_code");
        if (Boolean.TRUE.equals(data.get("timed_out"))) {
            out.append("\n[timed out]");
        }
        if (Boolean.TRUE.equals(data.get("truncated"))) {
            out.append("\n[output truncated]");
        }
        appendError(out, data.get("error"));
        String errorCode = text(data.get("error_code"));
        if (StringUtils.isNotBlank(errorCode)
                && (out.length() == 0 || !out.toString().contains(errorCode))) {
            out.append(out.length() == 0 ? "" : "\n")
                    .append("error_code: ").append(errorCode);
        }
        String hint = text(data.get("error_hint"));
        if (StringUtils.isNotBlank(hint)) {
            out.append("\nhint: ").append(hint);
        }
        String retry = text(data.get("retry"));
        if (StringUtils.isNotBlank(retry)) {
            out.append("\nretry: ").append(retry);
        }
        // 会话重建提示（agent_browser）：模型据此知道 CDP 会话是重建的，需要重新导航。
        String notice = text(data.get("notice"));
        if (StringUtils.isNotBlank(notice)) {
            out.append("\nnotice: ").append(notice);
        }
        if (Boolean.TRUE.equals(data.get("image_upload_failed"))) {
            String message = text(data.get("message"));
            out.append("\n[image upload failed]");
            if (StringUtils.isNotBlank(message)) {
                out.append(' ').append(message.strip());
            }
        }
        // 产物引用必须保留：browser 的 screenshot 把 PNG 写进工作区，工具描述让模型用
        // workspace_read 读相对路径 —— 吞掉 artifacts 就等于让模型看不了截的图。
        appendPaths(out, data.get("artifacts"), "files");
        appendArtifactFailures(out, data.get("artifact_failures"));
        return out.length() == 0 ? "(no output)" : out.toString();
    }

    /** 产物列表只把相对路径摊给模型，URL / size 等留在 toolResult 给前端用。 */
    private static void appendPaths(StringBuilder out, Object artifacts, String label) {
        appendPaths(out, artifacts, label, false);
    }

    private static void appendPaths(StringBuilder out,
                                    Object artifacts,
                                    String label,
                                    boolean includeUrl) {
        if (!(artifacts instanceof List<?> items) || items.isEmpty()) {
            return;
        }
        out.append('\n').append(label).append(':');
        for (Object item : items) {
            if (item instanceof Map<?, ?> row) {
                // code_execution / image_generation 用 snake_case 的 file_name，workspace 产物用驼峰。
                String path = StringUtils.firstNonBlank(
                        text(row.get("relativePath")),
                        text(row.get("relative_path")),
                        text(row.get("fileName")),
                        text(row.get("file_name")));
                String url = includeUrl ? text(row.get("url")) : null;
                if (StringUtils.isBlank(path) && StringUtils.isNotBlank(url)) {
                    path = url;
                }
                if (StringUtils.isNotBlank(path)) {
                    out.append("\n- ").append(path);
                    if (StringUtils.isNotBlank(url) && !out.toString().contains(url)) {
                        out.append(" (url: ").append(url).append(')');
                    }
                }
            }
        }
    }

    private static void appendArtifactFailures(StringBuilder out, Object failures) {
        if (!(failures instanceof List<?> items) || items.isEmpty()) {
            return;
        }
        out.append("\nfailed files:");
        for (Object item : items) {
            if (!(item instanceof Map<?, ?> row)) {
                continue;
            }
            String path = StringUtils.firstNonBlank(
                    text(row.get("relativePath")),
                    text(row.get("relative_path")),
                    text(row.get("fileName")),
                    text(row.get("file_name")));
            String reason = text(row.get("reason"));
            String message = text(row.get("message"));
            if (StringUtils.isAllBlank(path, reason, message)) {
                continue;
            }
            out.append("\n- ").append(StringUtils.defaultIfBlank(path, "(unlocated artifact)"));
            if (StringUtils.isNotBlank(reason)) {
                out.append(": ").append(reason);
            }
            if (StringUtils.isNotBlank(message) && !message.equals(reason)) {
                out.append(StringUtils.isBlank(reason) ? ": " : " - ")
                        .append(truncate(message.strip(), 300));
            }
        }
    }

    private static void appendDeletedPaths(StringBuilder out, Object deletedFiles) {
        if (!(deletedFiles instanceof List<?> items) || items.isEmpty()) {
            return;
        }
        out.append("\ndeleted:");
        for (Object item : items) {
            String path = item instanceof Map<?, ?> row
                    ? StringUtils.firstNonBlank(
                    text(row.get("relativePath")),
                    text(row.get("relative_path")),
                    text(row.get("path")))
                    : text(item);
            if (StringUtils.isNotBlank(path)) {
                out.append("\n- ").append(path);
            }
        }
    }

    private static void appendDistinctResult(StringBuilder out, Map<?, ?> data, String stdout) {
        Object rawResult = data.get("result");
        if (rawResult == null) {
            return;
        }
        String result = rawResult instanceof String text ? text : JSON.toJSONString(rawResult);
        if (StringUtils.isBlank(result)
                || StringUtils.equals(result.strip(), StringUtils.defaultString(stdout).strip())
                || (StringUtils.isNotBlank(stdout) && stdout.contains(result.strip()))) {
            return;
        }
        out.append(out.length() == 0 ? "" : "\n\n")
                .append("result: ").append(result.stripTrailing());
    }

    private static void appendWorkspaceSyncIssues(StringBuilder out, Object rawSync) {
        if (!(rawSync instanceof Map<?, ?> sync)) {
            return;
        }
        String status = text(sync.get("status"));
        List<?> conflicts = list(sync.get("conflicts"));
        boolean abnormal = (StringUtils.isNotBlank(status) && !"ok".equalsIgnoreCase(status))
                || !conflicts.isEmpty();
        if (abnormal) {
            out.append("\nworkspace_sync: ")
                    .append(StringUtils.defaultIfBlank(status, "failed"));
            String errorCode = text(sync.get("errorCode"));
            if (StringUtils.isNotBlank(errorCode)) {
                out.append(" errorCode=").append(errorCode);
            }
            int count = 0;
            for (Object conflict : conflicts) {
                if (!(conflict instanceof Map<?, ?> row) || count++ >= 5) {
                    continue;
                }
                String code = text(row.get("code"));
                String path = text(row.get("path"));
                String message = text(row.get("message"));
                out.append("\n- ")
                        .append(StringUtils.defaultIfBlank(code, "workspace_conflict"));
                if (StringUtils.isNotBlank(path)) {
                    out.append(": ").append(path);
                }
                if (StringUtils.isNotBlank(message)) {
                    out.append(" - ").append(truncate(message, 300));
                }
            }
            List<?> warnings = list(sync.get("warnings"));
            for (int index = 0; index < Math.min(warnings.size(), 5); index++) {
                String warning = text(warnings.get(index));
                if (StringUtils.isNotBlank(warning)) {
                    out.append("\nsync warning: ").append(truncate(warning, 300));
                }
            }
            return;
        }
    }

    private static void appendError(StringBuilder out, Object rawError) {
        String error = text(rawError);
        if (StringUtils.isBlank(error) || out.toString().contains(error.strip())) {
            return;
        }
        out.append(out.length() == 0 ? "" : "\n\n")
                .append("Error: ").append(error.stripTrailing());
    }

    private static boolean isSimpleFailureDetail(Map<?, ?> data) {
        return data.get("stdout") == null
                && data.get("stderr") == null
                && data.get("error") == null
                && data.get("exit_code") == null
                && data.get("timed_out") == null
                && data.get("artifacts") == null
                && data.get("artifact_failures") == null
                && data.get("produced_files") == null
                && data.get("result") == null
                && data.get("logs") == null
                && data.get("results") == null
                && data.get("resources") == null
                && data.get("content") == null
                && data.get("data") == null
                && data.get("status") == null
                && data.get("agentId") == null
                && data.get("run_in_background") == null
                && data.get("staged") == null
                && data.get("no_change") == null
                && data.get("hint") == null
                && data.get("errorMsg") == null;
    }

    private static String sanitizeBrowserStdout(String stdout) {
        if (StringUtils.isBlank(stdout)) {
            return stdout;
        }
        StringBuilder out = new StringBuilder(stdout.length());
        int cursor = 0;
        while (cursor < stdout.length()) {
            int keyStart = indexOfBinaryKey(stdout, cursor);
            int dataUrlStart = indexOfIgnoreCase(stdout, "data:image/", cursor);
            int start = firstNonNegative(keyStart, dataUrlStart);
            if (start < 0) {
                out.append(stdout, cursor, stdout.length());
                break;
            }
            out.append(stdout, cursor, start);
            if (start == keyStart) {
                int valueStart = jsonValueStart(stdout, keyStart);
                if (valueStart >= 0 && stdout.charAt(valueStart) == '"') {
                    int valueEnd = jsonStringEnd(stdout, valueStart + 1);
                    if (valueEnd >= 0) {
                        out.append(stdout, keyStart, valueStart + 1).append("[omitted]");
                        cursor = valueEnd;
                        continue;
                    }
                }
            } else {
                int marker = indexOfIgnoreCase(stdout, ";base64,", dataUrlStart + 10);
                if (marker >= 0) {
                    int valueStart = marker + ";base64,".length();
                    int valueEnd = base64End(stdout, valueStart);
                    out.append(stdout, dataUrlStart, valueStart).append("[omitted]");
                    cursor = valueEnd;
                    continue;
                }
            }
            // 只是长得像 key / data URL 的普通文本：保留一个字符后继续扫描。
            out.append(stdout.charAt(start));
            cursor = start + 1;
        }
        return out.toString();
    }

    private static int indexOfBinaryKey(String text, int from) {
        int found = -1;
        for (String key : BINARY_JSON_KEYS) {
            int index = indexOfIgnoreCase(text, key, from);
            if (index >= 0 && (found < 0 || index < found)) {
                found = index;
            }
        }
        return found;
    }

    private static int jsonValueStart(String text, int keyStart) {
        int colon = text.indexOf(':', keyStart + 1);
        if (colon < 0) {
            return -1;
        }
        int cursor = colon + 1;
        while (cursor < text.length() && Character.isWhitespace(text.charAt(cursor))) {
            cursor++;
        }
        return cursor < text.length() ? cursor : -1;
    }

    private static int jsonStringEnd(String text, int from) {
        boolean escaped = false;
        for (int index = from; index < text.length(); index++) {
            char current = text.charAt(index);
            if (escaped) {
                escaped = false;
            } else if (current == '\\') {
                escaped = true;
            } else if (current == '"') {
                return index;
            }
        }
        return -1;
    }

    private static int base64End(String text, int from) {
        int cursor = from;
        while (cursor < text.length()) {
            char current = text.charAt(cursor);
            if ((current >= 'A' && current <= 'Z')
                    || (current >= 'a' && current <= 'z')
                    || (current >= '0' && current <= '9')
                    || current == '+' || current == '/' || current == '='
                    || current == '\r' || current == '\n') {
                cursor++;
                continue;
            }
            break;
        }
        return cursor;
    }

    private static int indexOfIgnoreCase(String text, String needle, int from) {
        int max = text.length() - needle.length();
        for (int index = Math.max(0, from); index <= max; index++) {
            if (text.regionMatches(true, index, needle, 0, needle.length())) {
                return index;
            }
        }
        return -1;
    }

    private static int firstNonNegative(int first, int second) {
        if (first < 0) {
            return second;
        }
        if (second < 0) {
            return first;
        }
        return Math.min(first, second);
    }

    private static void appendIfNotZero(StringBuilder out, Map<?, ?> data, String key, String label) {
        int value = intOf(data.get(key), 0);
        if (value != 0) {
            out.append('\n').append(label).append(": ").append(value);
        }
    }

    // ---- helpers ----

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static int intOf(Object value, int fallback) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String str && StringUtils.isNotBlank(str)) {
            try {
                return Integer.parseInt(str.trim());
            } catch (NumberFormatException ignore) {
                return fallback;
            }
        }
        return fallback;
    }

    private static Integer nullableInt(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String str && StringUtils.isNotBlank(str)) {
            try {
                return Integer.parseInt(str.trim());
            } catch (NumberFormatException ignore) {
                return null;
            }
        }
        return null;
    }

    private static List<?> list(Object value) {
        return value instanceof List<?> items ? items : List.of();
    }
}
