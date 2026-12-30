package org.wwz.ai.domain.agent.runtime.tool.workspace;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.adapter.port.HomeClientException;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolOutputSchemas;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolResultBudgetPolicy;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;

/**
 * 列出工作区目录。
 */
public class WorkspaceListTool extends AbstractWorkspacePathTool {

    public WorkspaceListTool(WorkspaceService workspaceService, WorkspaceRuntimeOptions workspaceRuntimeOptions) {
        super(workspaceService, workspaceRuntimeOptions);
    }

    @Override
    public String getName() {
        return "workspace_list";
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.readOnly(ToolSideEffectScope.NONE, true, true).toBuilder()
                .aliases(ToolContracts.PATH_ALIASES)
                .resultBudget(ToolResultBudgetPolicy.ofModelCap(20_000))
                .outputSchema(ToolOutputSchemas.workspaceList())
                .build();
    }

    @Override
    public String getDescription() {
        return withWorkspaceHint("列出会话工作区内的文件和子目录。path 默认可为工作区根或其下目录；可用 max_depth 控制遍历深度。");
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("path", Map.of("type", "string", "description", "目录路径（绝对或相对工作区根）；缺省为工作区根"));
        properties.put("max_depth", Map.of("type", "integer", "description", "最大遍历深度，默认 2"));

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", List.of());
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext context) {
        try {
            Map<String, Object> params = requireInputMap(input == null ? Map.of() : input);
            if (!useHomeClient(context)) {
                return homeUnavailable(context, "list");
            }
            return executeHomeList(params, context);
        } catch (WorkspaceAccessException e) {
            log.warn("{} workspace_list failed, input={}", requestId(context), input, e);
            return accessError("list", e,
                    "Use a workspace-relative directory inside the workspace or skills/<name>/...");
        } catch (Exception e) {
            log.error("{} workspace_list error, input={}", requestId(context), input, e);
            return argumentError("list_execute_failed", "workspace_list execute failed: " + describe(e),
                    "Check the input parameters and retry.");
        }
    }

    /**
     * Home API 列目录：tree 一次拿回 max_depth 内条目，结果形状与本地一致
     * （path 为 cwd 基准可见路径，entries 为相对被列目录的路径）。
     */
    private org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload executeHomeList(
            Map<String, Object> params, AgentContext context) {
        Object pathValue = params.get("path");
        String rawPath = pathValue == null ? "" : String.valueOf(pathValue).trim();
        int maxDepth = Math.max(1, readInt(params, "max_depth", 2));
        int maxEntries = workspaceRuntimeOptions.getMaxListEntries();
        HomeInput homeInput = rawPath.isBlank()
                ? new HomeInput("", WorkspaceService.normalizeCwd(context.getCwd()) == null
                        ? WorkspacePaths.DEFAULT_CWD
                        : WorkspaceService.normalizeCwd(context.getCwd()))
                : toHomeInput(rawPath, context);
        HomeFileClient.HomeTree tree;
        try {
            tree = homeFileClient.tree(context.getUserId(), homeInput.path(), homeInput.cwd(),
                    maxDepth, maxEntries + 1, null);
        } catch (HomeClientException e) {
            if ("HOME_NOT_FOUND".equals(e.getErrorCode())) {
                // 目录尚不存在是探索性业务结果（与 glob/grep 无匹配同口径），
                // 不爆红；模型看到 exists=false 即可直接创建/写入。
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("path", logicalToAgentPath(guessLogicalPath(homeInput, context), context));
                data.put("exists", Boolean.FALSE);
                data.put("entries", List.of());
                data.put("message", "Directory does not exist yet; create it by writing a file under it.");
                return okResult(data);
            }
            if ("HOME_NOT_DIR".equals(e.getErrorCode())) {
                return argumentError("list_path_not_directory",
                        "workspace_list 只支持目录路径: "
                                + logicalToAgentPath(guessLogicalPath(homeInput, context), context),
                        "Use workspace_read for files, or list the parent directory.");
            }
            if ("HOME_PATH_INVALID".equals(e.getErrorCode())) {
                throw new WorkspaceAccessException(e.getMessage());
            }
            throw e;
        }
        String baseLogical = StringUtils.defaultString(tree.path());
        List<Map<String, Object>> entriesOut = new ArrayList<>();
        boolean truncated = tree.truncated();
        for (HomeFileClient.Entry entry : tree.entries()) {
            if (entriesOut.size() >= maxEntries) {
                truncated = true;
                break;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("type", entry.isDir() ? "DIR" : "FILE");
            row.put("path", entry.path());
            if (!entry.isDir() && entry.size() != null) {
                row.put("bytes", entry.size());
            }
            entriesOut.add(row);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("path", logicalToAgentPath(baseLogical, context));
        data.put("entries", entriesOut);
        if (truncated) {
            data.put("truncated", Boolean.TRUE);
        }
        return okResult(data);
    }

    private String guessLogicalPath(HomeInput homeInput, AgentContext context) {
        if (homeInput.cwd() == null) {
            return homeInput.path();
        }
        if (homeInput.path() == null || homeInput.path().isBlank()
                || ".".equals(homeInput.path())) {
            return homeInput.cwd();
        }
        if (isHomeRootRelativeHead(homeInput.path())) {
            return homeInput.path();
        }
        return Path.of(homeInput.cwd()).resolve(homeInput.path()).normalize()
                .toString().replace('\\', '/');
    }

    private static String relativeLogical(String baseLogical, String entryLogical) {
        String base = StringUtils.defaultString(baseLogical);
        String entry = StringUtils.defaultString(entryLogical);
        if (base.isEmpty()) {
            return entry;
        }
        if (entry.startsWith(base + "/")) {
            return entry.substring(base.length() + 1);
        }
        return Path.of(base).relativize(Path.of(entry)).toString().replace('\\', '/');
    }

    private static String describe(Exception e) {
        return StringUtils.defaultIfBlank(e.getMessage(), e.getClass().getSimpleName());
    }
}
