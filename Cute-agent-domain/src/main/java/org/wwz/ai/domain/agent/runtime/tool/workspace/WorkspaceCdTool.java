package org.wwz.ai.domain.agent.runtime.tool.workspace;

import org.wwz.ai.domain.agent.adapter.port.HomeClientException;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolOutputSchemas;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolResultBudgetPolicy;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 切换会话 cwd（共享 Home 阶段2子段B）：进入项目目录后，后续
 * workspace_* 相对路径都以新 cwd 为基准；cwd 指针落
 * {@code dialogue_session.cwd_rel}，下一轮与子 Agent 继承。
 * 只动指针、不动文件。
 */
public class WorkspaceCdTool extends AbstractWorkspacePathTool {

    public WorkspaceCdTool(WorkspaceService workspaceService,
                           WorkspaceRuntimeOptions workspaceRuntimeOptions) {
        super(workspaceService, workspaceRuntimeOptions);
    }

    @Override
    public String getName() {
        return "workspace_cd";
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.mutating(ToolSideEffectScope.WORKSPACE, false, false, null).toBuilder()
                .outputSchema(ToolOutputSchemas.workspaceCd())
                .resultBudget(ToolResultBudgetPolicy.ofModelCap(20_000))
                .build();
    }

    @Override
    public String getDescription() {
        return withWorkspaceHint(
                "Changes the session working directory inside the shared Home. "
                        + "Subsequent workspace_* relative paths resolve against the new directory, "
                        + "and the choice persists for later turns and sub-agents.\n"
                        + "- `path` is relative to the current directory (e.g. \"projects/demo\" to enter "
                        + "a project, \"..\" to go up); it must stay inside the Home and be an existing directory.\n"
                        + "- Use workspace_list first if unsure what directories exist.\n"
                        + "- workspace_cd only affects workspace_* tools; exec_command/host_cli/"
                        + "code_execution always start at the Home root (bare filenames resolve there, "
                        + "not under workspace/), so write workspace/ prefixes there regardless of cd.");
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("path", Map.of(
                "type", "string",
                "description", "Directory to enter, relative to the current working directory "
                        + "(or a workspace-internal absolute path)"));
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", List.of("path"));
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext context) {
        try {
            Map<String, Object> params = requireInputMap(input);
            Object pathValue = params.get("path");
            if (pathValue == null || String.valueOf(pathValue).isBlank()) {
                return argumentError("cd_invalid_path", "path is required",
                        "Pass a directory such as \"projects/demo\" or \"..\".");
            }
            if (!useHomeClient(context)) {
                return argumentError("cd_unavailable",
                        "workspace_cd needs the shared Home (no user Home for this session)",
                        "Use workspace-relative paths directly instead.");
            }
            String raw = String.valueOf(pathValue).trim();
            if (raw.startsWith("skills/") || "skills".equals(raw)) {
                return argumentError("cd_invalid_path",
                        "Cannot cd into the skill library: " + raw,
                        "cd only moves inside your Home; read skills via skills/<name>/... paths.");
            }
            String previousCwd = WorkspaceService.normalizeCwd(context.getCwd());
            if (previousCwd == null) {
                previousCwd = WorkspacePaths.DEFAULT_CWD;
            }
            String target = resolveTarget(raw, previousCwd, context);
            if (target == null) {
                return argumentError("cd_invalid_path",
                        "Directory must stay inside the Home: " + raw,
                        "Pass a directory inside the Home, e.g. \"projects/demo\" or \"..\".");
            }
            HomeFileClient.HomeStat stat;
            try {
                stat = homeFileClient.stat(context.getUserId(), target, null);
            } catch (HomeClientException e) {
                return homeError("cd", e, "Pass an existing directory inside the Home.");
            }
            if (!stat.exists() || !stat.isDir()) {
                return argumentError("cd_invalid_path",
                        "Not an existing directory: " + raw + " (cwd: " + previousCwd + ")",
                        "Use workspace_list to see directories, or workspace_write to create files first.");
            }
            String normalized = WorkspaceService.normalizeCwd(stat.path());
            if (normalized == null) {
                return argumentError("cd_invalid_path",
                        "Cannot cd to the Home root; cwd stays at " + previousCwd,
                        "cd into a directory such as \"workspace\".");
            }
            context.setCwd(normalized);
            boolean persisted = workspaceService.updateSessionCwd(
                    context.getSessionId(), normalized);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("cwd", normalized);
            data.put("previousCwd", previousCwd);
            data.put("persisted", persisted);
            return okResult(data);
        } catch (WorkspaceAccessException e) {
            log.warn("{} workspace_cd failed, input={}", requestId(context), input, e);
            return accessError("cd", e, "Pass a directory inside the Home.");
        } catch (Exception e) {
            log.error("{} workspace_cd error, input={}", requestId(context), input, e);
            return argumentError("cd_execute_failed", "workspace_cd execute failed: " + e.getMessage(),
                    "Check the input parameters and retry.");
        }
    }

    /** 相对路径以当前 cwd 为基准折叠 {@code ..}，逃出 Home 返回 null。 */
    private String resolveTarget(String raw, String previousCwd, AgentContext context) {
        Path candidate = Path.of(raw);
        if (candidate.isAbsolute() || raw.matches("^[A-Za-z]:.*")) {
            return homeLogicalPath(toHomeInput(raw, context), context);
        }
        Deque<String> stack = new ArrayDeque<>();
        for (String segment : previousCwd.split("/")) {
            if (!segment.isEmpty()) {
                stack.addLast(segment);
            }
        }
        for (String segment : raw.replace('\\', '/').split("/")) {
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if ("..".equals(segment)) {
                if (stack.isEmpty()) {
                    return null;
                }
                stack.removeLast();
            } else {
                stack.addLast(segment);
            }
        }
        return stack.isEmpty() ? "" : String.join("/", stack);
    }
}
