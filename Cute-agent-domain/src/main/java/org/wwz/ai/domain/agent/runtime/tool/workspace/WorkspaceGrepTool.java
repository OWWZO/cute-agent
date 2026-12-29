package org.wwz.ai.domain.agent.runtime.tool.workspace;

import org.wwz.ai.domain.agent.adapter.port.HomeClientException;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolCancellationPolicy;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolOutputSchemas;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolResultBudgetPolicy;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 对齐 ZCode Grep：ripgrep 主引擎 + 完整 Java fallback，三种 output_mode、上下文、分页与 multiline。
 */
public class WorkspaceGrepTool extends AbstractWorkspacePathTool {

    private static final int MAX_GREP_MODEL_BYTES = 20_000;

    public WorkspaceGrepTool(WorkspaceService workspaceService, WorkspaceRuntimeOptions workspaceRuntimeOptions) {
        super(workspaceService, workspaceRuntimeOptions);
    }

    @Override
    public String getName() {
        return "workspace_grep";
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.readOnly(ToolSideEffectScope.NONE, true, true).toBuilder()
                .cancellation(ToolCancellationPolicy.supported(
                        ToolCancellationPolicy.Cleanup.BEST_EFFORT, "Grep 搜索已取消"))
                .resultBudget(ToolResultBudgetPolicy.builder()
                        .maxInlineBytes(MAX_GREP_MODEL_BYTES)
                        .maxModelBytes(MAX_GREP_MODEL_BYTES)
                        .strategy(ToolResultBudgetPolicy.Strategy.ARTIFACT)
                        .build())
                .outputSchema(ToolOutputSchemas.workspaceGrep())
                .build();
    }

    @Override
    public String getDescription() {
        return withWorkspaceHint(
                "Content search built on ripgrep semantics. Prefer this over shell grep/rg.\n\n"
                        + "- Full regex syntax (e.g. \"log.*Error\", \"function\\\\s+\\\\w+\").\n"
                        + "- Filter with `glob` (e.g. \"**/*.tsx\") or `type` (e.g. \"js\", \"py\", \"rust\").\n"
                        + "- `output_mode`: \"content\" (matching lines), \"files_with_matches\" (paths only, default), or \"count\".\n"
                        + "- `multiline: true` for patterns that span lines.\n"
                        + "- `pattern` is required; `path` (file or directory) defaults to the workspace root and must not contain wildcards.");
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("pattern", Map.of(
                "type", "string",
                "description", "The regular expression pattern to search for in file contents"));
        properties.put("path", Map.of(
                "type", "string",
                "description", "Concrete file or directory to search in (workspace-relative, workspace-internal "
                        + "absolute, or skills/...). Defaults to workspace root; must not contain wildcards."));
        properties.put("glob", Map.of(
                "type", "string",
                "description", "Glob pattern to filter files (e.g. \"*.js\", \"*.{ts,tsx}\")"));
        properties.put("output_mode", Map.of(
                "type", "string",
                "enum", List.of("content", "files_with_matches", "count"),
                "description", "Output mode: content, files_with_matches (default), or count"));
        properties.put("-B", Map.of("type", "number", "description", "Lines to show before each match; content mode only"));
        properties.put("-A", Map.of("type", "number", "description", "Lines to show after each match; content mode only"));
        properties.put("-C", Map.of("type", "number", "description", "Alias for context"));
        properties.put("context", Map.of("type", "number", "description", "Lines before and after each match; content mode only"));
        properties.put("-n", Map.of("type", "boolean", "description", "Show line numbers in content output (default true)"));
        properties.put("-i", Map.of("type", "boolean", "description", "Case insensitive search (default false)"));
        properties.put("-o", Map.of("type", "boolean", "description", "Print only matched parts; content mode only (default false)"));
        properties.put("type", Map.of("type", "string", "description", "File type to search: js, ts, py, java, go, rust, etc."));
        properties.put("head_limit", Map.of("type", "number", "description", "Limit output entries; defaults to 250, 0 means unlimited"));
        properties.put("offset", Map.of("type", "number", "description", "Skip first N entries before applying head_limit; default 0"));
        properties.put("multiline", Map.of("type", "boolean", "description", "Enable multiline mode where . matches newlines (default false)"));

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", List.of("pattern"));
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext context) {
        try {
            Map<String, Object> params = requireInputMap(input);
            String pattern = params.get("pattern") == null ? "" : String.valueOf(params.get("pattern"));
            if (pattern.isEmpty()) {
                return argumentError("grep_invalid_pattern", "Grep pattern must not be empty",
                        "Pass a regular expression in pattern.");
            }
            Path searchPath = useHomeClient(context) ? null : resolveSearchPath(params, context);
            Integer contextValue = readOptionalInteger(params, "context");
            Integer minusC = readOptionalInteger(params, "-C");
            Integer contextLines = contextValue != null ? contextValue : minusC;
            Integer minusB = readOptionalInteger(params, "-B");
            Integer minusA = readOptionalInteger(params, "-A");
            String outputMode = params.get("output_mode") == null
                    ? "files_with_matches" : String.valueOf(params.get("output_mode")).trim();
            if (!"content".equals(outputMode) && !"files_with_matches".equals(outputMode)
                    && !"count".equals(outputMode)) {
                return argumentError("grep_invalid_pattern",
                        "output_mode must be one of: content, files_with_matches, count",
                        "Pass a supported output_mode value.");
            }
            boolean showLineNumbers = readBoolean(params, "-n", true);
            boolean ignoreCase = readBoolean(params, "-i", false);
            boolean onlyMatching = readBoolean(params, "-o", false);
            boolean multiline = readBoolean(params, "multiline", false);
            Integer headLimit = readOptionalInteger(params, "head_limit");
            Integer offset = readOptionalInteger(params, "offset");
            if (headLimit != null && headLimit < 0) {
                return argumentError("grep_invalid_pattern", "head_limit must be >= 0",
                        "Pass 0 for unlimited or a positive limit.");
            }
            if (offset != null && offset < 0) {
                return argumentError("grep_invalid_pattern", "offset must be >= 0",
                        "Pass a non-negative offset.");
            }
            String glob = params.get("glob") == null ? null : String.valueOf(params.get("glob"));
            String type = params.get("type") == null ? null : String.valueOf(params.get("type")).trim();

            if (useHomeClient(context)) {
                return executeHomeGrep(params, context, pattern, glob, outputMode,
                        minusB, minusA, contextLines, showLineNumbers, onlyMatching,
                        ignoreCase, type, headLimit, offset, multiline);
            }
            WorkspaceTextSearchEngine.Request request = new WorkspaceTextSearchEngine.Request(
                    searchPath, pattern, glob, outputMode, minusB, minusA, contextLines,
                    showLineNumbers, onlyMatching, ignoreCase, type, headLimit, offset, multiline);
            WorkspaceTextSearchEngine.SearchControl control =
                    WorkspaceTextSearchEngine.SearchControl.forRun(
                            () -> context != null && context.isRunCancelled());
            WorkspaceTextSearchEngine.Result result = WorkspaceTextSearchEngine.search(request, false, control);

            List<String> filenames = new ArrayList<>();
            for (Path file : result.files()) {
                filenames.add(toAgentPath(file, context));
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("mode", result.mode());
            data.put("durationMs", Math.max(0, result.durationMs()));
            data.put("numFiles", filenames.size());
            data.put("filenames", "files_with_matches".equals(result.mode()) ? filenames : List.of());
            if ("content".equals(result.mode())) {
                StringBuilder content = new StringBuilder();
                for (WorkspaceTextSearchEngine.Entry entry : result.entries()) {
                    String entryPath = toAgentPath(entry.path(), context);
                    if (content.length() > 0) {
                        content.append('\n');
                    }
                    if (showLineNumbers && entry.lineNumber() != null) {
                        content.append(entryPath).append(':').append(entry.lineNumber())
                                .append(':').append(entry.text() == null ? "" : entry.text());
                    } else {
                        content.append(entryPath).append(':').append(entry.text() == null ? "" : entry.text());
                    }
                }
                data.put("content", content.toString());
                data.put("numLines", result.entries().size());
                data.put("numMatches", result.numMatches());
            } else if ("count".equals(result.mode())) {
                StringBuilder content = new StringBuilder();
                for (WorkspaceTextSearchEngine.Entry entry : result.entries()) {
                    String entryPath = toAgentPath(entry.path(), context);
                    if (content.length() > 0) {
                        content.append('\n');
                    }
                    content.append(entryPath).append(':').append(entry.count() == null ? 0 : entry.count());
                }
                data.put("content", content.toString());
                data.put("numMatches", result.numMatches());
            } else {
                data.put("numMatches", result.numMatches());
            }
            data.put("truncated", result.truncated());
            if (result.appliedLimit() != null) {
                data.put("appliedLimit", result.appliedLimit());
            }
            if (result.appliedOffset() != null) {
                data.put("appliedOffset", result.appliedOffset());
            }
            return okResult(data);
        } catch (WorkspaceTextSearchEngine.SearchException e) {
            return argumentError(e.code(), e.getMessage(), suggestionFor(e.code()));
        } catch (WorkspaceAccessException e) {
            log.warn("{} workspace_grep failed, input={}", requestId(context), input, e);
            return accessError("grep", e,
                    "Use a workspace-relative file or directory path in `path`; put wildcard patterns in `glob`.");
        } catch (Exception e) {
            log.error("{} workspace_grep error, input={}", requestId(context), input, e);
            return argumentError("grep_io_error", "workspace_grep execute failed: " + e.getMessage(),
                    "Check the search path and pattern, then retry.");
        }
    }

    private static String suggestionFor(String errorCode) {
        if ("grep_invalid_pattern".equals(errorCode)) {
            return "Check the regular expression syntax or simplify the pattern.";
        }
        if ("grep_invalid_path".equals(errorCode)) {
            return "Check that `path` exists and is a file or directory inside the workspace.";
        }
        if ("grep_permission_denied".equals(errorCode)) {
            return "Choose a readable path inside the workspace.";
        }
        if ("grep_timeout".equals(errorCode)) {
            return "Narrow the path, pattern, or file filters and retry.";
        }
        if ("grep_cancelled".equals(errorCode)) {
            return "Retry the search if you still need the result.";
        }
        return "Retry with a narrower path or pattern.";
    }

    /**
     * Home API grep（阶段2子段B）：ripgrep/fallback 双引擎在 Python；
     * pattern 原样传（不 trim）。content/count 按 entries 重组为
     * cwd 基准可见路径，不透传 Python 的 Home 逻辑路径文本。
     */
    private ToolResultPayload executeHomeGrep(Map<String, Object> params, AgentContext context,
                                              String pattern, String glob, String outputMode,
                                              Integer minusB, Integer minusA, Integer contextLines,
                                              boolean showLineNumbers, boolean onlyMatching,
                                              boolean ignoreCase, String type, Integer headLimit,
                                              Integer offset, boolean multiline) {
        HomeInput input = homeSearchInput(params, context);
        HomeFileClient.HomeGrep result;
        try {
            result = homeFileClient.grep(context.getUserId(), pattern, input.path(), input.cwd(),
                    new HomeFileClient.GrepOptions(glob, outputMode, minusB, minusA, contextLines,
                            showLineNumbers, onlyMatching, ignoreCase, type, headLimit, offset,
                            multiline, 30_000));
        } catch (HomeClientException e) {
            return homeError("grep", e, suggestionFor(e.getErrorCode()));
        }
        List<String> filenames = new ArrayList<>();
        for (String logical : result.filenames()) {
            filenames.add(logicalToAgentPath(logical, context));
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("mode", result.mode());
        data.put("durationMs", Math.max(0, result.durationMs()));
        // numFiles 用 Python 结果：content/count 模式 filenames 为空，
            // 用 filenames.size() 重算会清零（阶段2验收修复）。
            data.put("numFiles", result.numFiles());
        data.put("filenames", "files_with_matches".equals(result.mode()) ? filenames : List.of());
        if ("content".equals(result.mode())) {
            StringBuilder content = new StringBuilder();
            for (HomeFileClient.GrepEntry entry : result.entries()) {
                String entryPath = logicalToAgentPath(entry.path(), context);
                if (content.length() > 0) {
                    content.append('\n');
                }
                if (showLineNumbers && entry.lineNumber() != null) {
                    content.append(entryPath).append(':').append(entry.lineNumber())
                            .append(':').append(entry.text() == null ? "" : entry.text());
                } else {
                    content.append(entryPath).append(':')
                            .append(entry.text() == null ? "" : entry.text());
                }
            }
            data.put("content", content.toString());
            data.put("numLines", result.entries().size());
            data.put("numMatches", result.numMatches());
        } else if ("count".equals(result.mode())) {
            StringBuilder content = new StringBuilder();
            for (HomeFileClient.GrepEntry entry : result.entries()) {
                if (content.length() > 0) {
                    content.append('\n');
                }
                content.append(logicalToAgentPath(entry.path(), context)).append(':')
                        .append(entry.count() == null ? 0 : entry.count());
            }
            data.put("content", content.toString());
            data.put("numMatches", result.numMatches());
        } else {
            data.put("numMatches", result.numMatches());
        }
        data.put("truncated", result.truncated());
        if (result.appliedLimit() != null) {
            data.put("appliedLimit", result.appliedLimit());
        }
        if (result.appliedOffset() != null) {
            data.put("appliedOffset", result.appliedOffset());
        }
        return okResult(data);
    }
}
