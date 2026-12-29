package org.wwz.ai.domain.agent.runtime.tool.workspace;

import org.wwz.ai.domain.agent.adapter.port.HomeClientException;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolOutputSchemas;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolResultBudgetPolicy;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 对齐 ZCode Glob：全量收集后按 mtime 排序、跳过 VCS/符号链接、支持 brace、返回工作区相对路径。
 */
public class WorkspaceGlobTool extends AbstractWorkspacePathTool {

    private static final int MAX_GLOB_RESULTS = 100;
    private static final int MAX_GLOB_MODEL_BYTES = 100_000;

    public WorkspaceGlobTool(WorkspaceService workspaceService, WorkspaceRuntimeOptions workspaceRuntimeOptions) {
        super(workspaceService, workspaceRuntimeOptions);
    }

    @Override
    public String getName() {
        return "workspace_glob";
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.readOnly(ToolSideEffectScope.NONE, true, true).toBuilder()
                .resultBudget(ToolResultBudgetPolicy.builder()
                        .maxInlineBytes(MAX_GLOB_MODEL_BYTES)
                        .maxModelBytes(MAX_GLOB_MODEL_BYTES)
                        .strategy(ToolResultBudgetPolicy.Strategy.ARTIFACT)
                        .build())
                .outputSchema(ToolOutputSchemas.workspaceGlob())
                .build();
    }

    @Override
    public String getDescription() {
        return withWorkspaceHint(
                "Fast file pattern matching. Supports glob patterns like \"**/*.js\" or \"src/**/*.{ts,tsx}\". "
                        + "Returns matching file paths sorted by modification time (newest first), "
                        + "relative to the workspace root.\n"
                        + "- `pattern` is required; `path` is an optional directory to search in (defaults to workspace root).\n"
                        + "- `path` must be a directory, and must not contain wildcards; put the pattern in `pattern`.\n"
                        + "- VCS directories (.git, .svn, .hg, .bzr, .jj, .sl) and symlinks are skipped.\n"
                        + "- Character classes ([abc]) and extglob are NOT supported; brackets match literally. Use {a,b} alternation instead.\n"
                        + "- Prefer this over shell find/ls.");
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("pattern", Map.of(
                "type", "string",
                "description", "The glob pattern to match files against"));
        properties.put("path", Map.of(
                "type", "string",
                "description", "The directory to search in (workspace-relative, workspace-internal absolute, or "
                        + "skills/...). Omit this field to use the workspace root; must be a concrete directory, "
                        + "not a file or wildcard pattern."));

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
            Object patternValue = params.get("pattern");
            String pattern = patternValue == null ? "" : String.valueOf(patternValue).trim();
            if (pattern.isEmpty()) {
                return argumentError("glob_invalid_pattern", "Glob pattern must not be empty",
                        "Pass a glob pattern such as \"**/*.ts\".");
            }
            if (useHomeClient(context)) {
                return executeHomeGlob(params, pattern, context);
            }
            long startedAt = System.currentTimeMillis();
            Path searchRoot = resolveSearchPath(params, context);
            if (!Files.isDirectory(searchRoot)) {
                return argumentError("glob_invalid_path",
                        "Glob search path must be a directory: " + toAgentPath(searchRoot, context),
                        "Pass a directory in path, or omit path to search the workspace root.");
            }
            Path workspaceRoot = requireWorkspaceRoot(context);
            WorkspaceGlobSupport.SearchResult result = WorkspaceGlobSupport.search(
                    searchRoot, pattern, MAX_GLOB_RESULTS);
            List<String> filenames = new ArrayList<>();
            for (Path file : result.files()) {
                filenames.add(toAgentPath(file, context));
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("durationMs", Math.max(0, System.currentTimeMillis() - startedAt));
            data.put("numFiles", filenames.size());
            data.put("filenames", filenames);
            data.put("truncated", result.truncated());
            return okResult(data);
        } catch (WorkspaceAccessException e) {
            log.warn("{} workspace_glob failed, input={}", requestId(context), input, e);
            return accessError("glob", e,
                    "Use a workspace-relative directory in `path`; put wildcard patterns in `pattern`.");
        } catch (IOException e) {
            log.error("{} workspace_glob io error, input={}", requestId(context), input, e);
            return argumentError("glob_io_error", "workspace_glob execute failed: " + e.getMessage(),
                    "Check the search directory and permissions, then retry.");
        } catch (Exception e) {
            log.error("{} workspace_glob error, input={}", requestId(context), input, e);
            return argumentError("glob_execute_failed", "workspace_glob execute failed: " + e.getMessage(),
                    "Check the input parameters and retry.");
        }
    }

    /**
     * Home API glob（阶段2子段B）：手写 glob 翻译、遍历、排序截断在
     * Python；Java 只换算搜索起点与结果路径（Home 逻辑 → cwd 基准）。
     */
    private ToolResultPayload executeHomeGlob(Map<String, Object> params, String pattern,
                                              AgentContext context) {
        HomeInput input = homeSearchInput(params, context);
        HomeFileClient.HomeGlob result;
        try {
            result = homeFileClient.glob(context.getUserId(), pattern,
                    input.path(), input.cwd(), MAX_GLOB_RESULTS);
        } catch (HomeClientException e) {
            return homeError("glob", e,
                    "Use a workspace-relative directory in `path`; put wildcard patterns in `pattern`.");
        }
        List<String> filenames = new ArrayList<>();
        for (String logical : result.filenames()) {
            filenames.add(logicalToAgentPath(logical, context));
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("durationMs", Math.max(0, result.durationMs()));
        data.put("numFiles", filenames.size());
        data.put("filenames", filenames);
        data.put("truncated", result.truncated());
        return okResult(data);
    }
}
