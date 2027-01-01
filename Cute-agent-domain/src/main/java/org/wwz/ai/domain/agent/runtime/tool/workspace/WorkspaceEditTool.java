package org.wwz.ai.domain.agent.runtime.tool.workspace;

import org.wwz.ai.domain.agent.adapter.port.HomeClientException;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.planmode.PlanArtifactStore;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolOutputSchemas;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolResultBudgetPolicy;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 对齐 ZCode Edit：read-before-edit、stale 拒绝、8 级匹配、引号保持、原子写与 structuredPatch。
 */
public class WorkspaceEditTool extends AbstractWorkspacePathTool {

    private static final long MAX_EDIT_FILE_SIZE_BYTES = 1024L * 1024 * 1024;

    public WorkspaceEditTool(WorkspaceService workspaceService, WorkspaceRuntimeOptions workspaceRuntimeOptions) {
        super(workspaceService, workspaceRuntimeOptions);
    }

    @Override
    public String getName() {
        return "workspace_edit";
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.mutating(ToolSideEffectScope.WORKSPACE, false, false, null).toBuilder()
                .outputSchema(ToolOutputSchemas.workspaceEdit())
                .resultBudget(ToolResultBudgetPolicy.builder()
                        .maxInlineBytes(1_000_000)
                        .maxModelBytes(100_000)
                        .strategy(ToolResultBudgetPolicy.Strategy.TRUNCATE)
                        .build())
                .build();
    }

    @Override
    public String getDescription() {
        return withWorkspaceHint(
                "Performs exact string replacement in a file.\n\n"
                        + "- You must workspace_read the file in this conversation before editing, or the call will fail.\n"
                        + "- `old_string` must match the file exactly, including indentation, and be unique — the edit fails otherwise. "
                        + "Strip the Read line prefix (line number + tab) before matching.\n"
                        + "- `replace_all: true` replaces every occurrence instead.\n"
                        + "- `old_string` and `new_string` must be different.\n"
                        + "- A new file can be created by passing `old_string: \"\"`; an existing non-empty file rejects that form.\n"
                        + "- If the file changed since you read it, the edit is re-applied to the latest "
                        + "content automatically; it only fails if old_string no longer matches.");
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("file_path", Map.of(
                "type", "string",
                "description", "The file path to modify (workspace-relative, workspace-internal absolute, or skills/...)"));
        properties.put("old_string", Map.of(
                "type", "string",
                "description", "The text to replace (must be unique unless replace_all is true)"));
        properties.put("new_string", Map.of(
                "type", "string",
                "description", "The text to replace it with (must be different from old_string)"));
        properties.put("replace_all", Map.of(
                "type", "boolean",
                "description", "Replace all occurrences of old_string (default false)"));

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", List.of("file_path", "old_string", "new_string"));
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext context) {
        try {
            Map<String, Object> params = requireInputMap(input);
            if (PlanArtifactStore.isPlanPath(String.valueOf(params.get("file_path")))) {
                return editPlanInDb(params, context);
            }
            if (!useHomeClient(context)) {
                return homeUnavailable(context, "edit");
            }
            return executeHomeEdit(params, context);
        } catch (WorkspaceAccessException e) {
            log.warn("{} workspace_edit failed, input={}", requestId(context), input, e);
            return accessError("edit", e,
                    "Use a concrete file path inside the workspace, or skills/<name>/...");
        } catch (Exception e) {
            log.error("{} workspace_edit error, input={}", requestId(context), input, e);
            return argumentError("edit_execute_failed", "workspace_edit execute failed: " + e.getMessage(),
                    "Check the input parameters and retry.");
        }
    }

    /** 计划正文编辑走 DB（唯一真相），不落 Home 文件。 */
    private ToolResultPayload editPlanInDb(Map<String, Object> params, AgentContext context) {
        Object oldValue = params.get("old_string");
        Object newValue = params.get("new_string");
        if (oldValue == null || newValue == null) {
            return argumentError("edit_invalid_argument",
                    "old_string and new_string are required",
                    "Pass old_string (\"\" only to create) and new_string.");
        }
        String oldString = String.valueOf(oldValue);
        String newString = String.valueOf(newValue);
        boolean replaceAll = Boolean.TRUE.equals(params.get("replace_all"));
        PlanArtifactStore store = context == null ? null : context.planArtifactStore();
        if (store == null) {
            return argumentError("plan_store_unavailable",
                    "Plan storage (agent_restart_checkpoints) unavailable; plan not saved.",
                    "Retry later; do not write the plan to a workspace file instead.");
        }
        String current = store.readPlan(context.getSessionId()).orElse("");
        String updated;
        if (oldString.isEmpty()) {
            if (!current.isEmpty()) {
                return argumentError("edit_invalid_argument",
                        "Plan already exists; old_string \"\" only creates a new plan.",
                        "Read .cute/plan.md and edit with a concrete old_string.");
            }
            updated = newString;
        } else {
            int first = current.indexOf(oldString);
            if (first < 0) {
                return argumentError("edit_string_not_found",
                        "old_string not found in plan.",
                        "Re-read .cute/plan.md and copy old_string exactly.");
            }
            if (!replaceAll && current.indexOf(oldString, first + 1) >= 0) {
                return argumentError("edit_string_not_unique",
                        "old_string matches multiple places in plan.",
                        "Provide more context or set replace_all=true.");
            }
            updated = applyEdit(current, oldString, newString, replaceAll);
        }
        if (store.writePlan(context.getSessionId(), updated).isEmpty()) {
            return argumentError("plan_store_unavailable",
                    "Plan storage (agent_restart_checkpoints) unavailable; plan not saved.",
                    "Retry later.");
        }
        if (context.getPlanModeState() != null) {
            context.getPlanModeState().setPlan(updated, PlanArtifactStore.RELATIVE_PLAN_PATH);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("filePath", PlanArtifactStore.RELATIVE_PLAN_PATH);
        data.put("oldString", oldString);
        data.put("newString", newString);
        data.put("originalFile", current);
        data.put("structuredPatch", List.of());
        data.put("userModified", Boolean.FALSE);
        data.put("replaceAll", replaceAll);
        return okResult(data);
    }

    private String applyEdit(String content, String oldString, String newString, boolean replaceAll) {
        String replacement = newString;
        if (!replacement.isEmpty()) {
            return replaceLiteral(content, oldString, replacement, replaceAll);
        }
        String search = !oldString.endsWith("\n") && content.contains(oldString + "\n")
                ? oldString + "\n" : oldString;
        return replaceLiteral(content, search, "", replaceAll);
    }

    private String replaceLiteral(String content, String search, String replacement, boolean replaceAll) {
        if (search.isEmpty()) {
            return content;
        }
        if (replaceAll) {
            return content.replace(search, replacement);
        }
        int index = content.indexOf(search);
        if (index < 0) {
            return content;
        }
        return content.substring(0, index) + replacement + content.substring(index + search.length());
    }

    /**
     * Home API 编辑路径（阶段2子段B）：8 级匹配、引号保持、原子写与
     * CAS 重应用在 Python；Java 做协议面：参数校验、先读后写判定、
     * ifMatch 取已读 version、结果/冲突副本汇报、已读与产物登记。
     * 文件在读后被改时不预判 stale——Python 重读最新内容重新应用
     * old_string，casRetried 透传到结果；3 次仍冲突时冲突副本路径
     * 在错误消息里汇报。无 userId/自定义根直接报错（阶段6）。
     */
    private ToolResultPayload executeHomeEdit(Map<String, Object> params, AgentContext context) {
        Object pathValue = params.get("file_path");
        if (pathValue == null || String.valueOf(pathValue).isBlank()) {
            throw new WorkspaceAccessException(
                    "path is required (received keys: " + params.keySet() + "; required: [file_path])");
        }
        Object oldValue = params.get("old_string");
        Object newValue = params.get("new_string");
        if (oldValue == null) {
            return argumentError("edit_invalid_argument", "old_string is required",
                    "Pass old_string (use \"\" only when creating a new file).");
        }
        if (newValue == null) {
            return argumentError("edit_invalid_argument", "new_string is required",
                    "Pass the replacement text in new_string.");
        }
        String oldString = String.valueOf(oldValue);
        String newString = String.valueOf(newValue);
        boolean replaceAll = readBoolean(params, "replace_all", false);
        if (WorkspaceTextCodec.normalizeLineEndings(oldString)
                .equals(WorkspaceTextCodec.normalizeLineEndings(newString))) {
            return argumentError("edit_no_change",
                    "No changes to make: old_string and new_string are exactly the same.",
                    "Provide different old_string and new_string.");
        }
        HomeInput input = toHomeInput(String.valueOf(pathValue).trim(), context);
        String ownerId = context.getUserId();
        HomeFileClient.HomeStat stat;
        try {
            stat = homeFileClient.stat(ownerId, input.path(), input.cwd());
        } catch (HomeClientException e) {
            return homeError("edit", e,
                    "Use a concrete file path inside the workspace, or skills/<name>/...");
        }
        String logical = stat.path();
        if (memoryWriteDenied(context, logical)) {
            return argumentError("memory_write_denied",
                    org.wwz.ai.domain.agent.memory.ltm.LtmMemoryGuard.deniedMessage(),
                    "Long-term memory files are writable only by the main agent and memory forks.");
        }
        String agentPath = logicalToAgentPath(logical, context);
        boolean creating = oldString.isEmpty() && !stat.exists();
        Long ifMatch = null;
        if (creating) {
            ifMatch = 0L;
        } else if (stat.exists() && !stat.isDir()) {
            String absolutePath = homeIdentityPath(logical, context);
            WorkspaceFileReadState lastRead =
                    WorkspaceReadFreshness.readStateForWrite(context, absolutePath);
            if (lastRead == null) {
                return argumentError("FILE_NOT_READ",
                        WorkspaceReadFreshness.NOT_READ_MESSAGE,
                        "Read the file again with workspace_read, then retry the edit.");
            }
            // 同 write：未建版不退回当前 version（stale 漏检修复），
            // 重读建版后再 edit；已建版时外部改动由 Python hash 双比
            // 检出并走 CAS 重应用。
            if (lastRead.getFileVersion() == null) {
                return argumentError("STALE_FILE",
                        "File has been modified since read: " + agentPath
                                + ". Re-read it, then retry the edit.",
                        "Read the file again with workspace_read, then retry the edit.");
            }
            ifMatch = lastRead.getFileVersion();
        }
        // 不存在且 old_string 非空、目录、ipynb、超限等语义错误由 Python
        // 按本地同码返回（FILE_NOT_EXIST 等），Java 不预判内容。
        HomeFileClient.HomeEdit result;
        try {
            result = homeFileClient.edit(ownerId, input.path(), input.cwd(),
                    new HomeFileClient.EditOptions(oldString, newString, replaceAll, ifMatch,
                            java.util.UUID.randomUUID().toString(), context.getSessionId()));
        } catch (HomeClientException e) {
            if (e.isVersionConflict()) {
                Object conflictPath = e.getDetails().get("conflictPath");
                String message = "File has been modified since read: "
                        + agentPath + ". " + e.getMessage();
                if (conflictPath != null) {
                    message = message + " Conflict copy: "
                            + logicalToAgentPath(String.valueOf(conflictPath), context);
                }
                return argumentError("STALE_FILE", message,
                        "Re-read the file and retry; your proposed content is in the conflict copy.");
            }
            return homeError("edit", e,
                    "Re-read the file and copy old_string exactly (without line-number prefixes).");
        }
        String absolutePath = homeIdentityPath(result.path(), context);
        String newContent = result.originalFile() == null ? newString : null;
        // 已读登记内容哈希用新全文：originalFile + 实际替换重算与 Python 一致性
        // 不可靠（删除连换行等），改用结果 old/new 在原文上单次替换近似；
        // 登记的 version/mtime/size 才是后续 ifMatch 与 unchanged 的依据。
        if (newContent == null) {
            newContent = applyEdit(result.originalFile(), result.oldString(),
                    result.newString(), result.replaceAll());
        }
        long newMtime = result.mtimeMs() == null ? System.currentTimeMillis() : result.mtimeMs();
        long newSize = result.size() == null ? newContent.length() : result.size();
        WorkspaceReadFreshness.updateAfterWrite(context, absolutePath, newContent,
                newMtime, newSize, "Edit", result.version());
        WorkspaceFileRegistration.registerExistingHomeFile(context, result.path(),
                newSize, result.hash());
        // spec 034 第 4 批：记忆文件写入触发投影
        notifyMemoryProjection(context, logical);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("filePath", agentPath);
        putHomePath(data, logicalHomePath(logical));
        data.put("oldString", result.oldString());
        data.put("newString", result.newString());
        data.put("originalFile", result.originalFile());
        data.put("structuredPatch", result.structuredPatch());
        data.put("userModified", Boolean.FALSE);
        data.put("replaceAll", result.replaceAll());
        if (result.matchStrategy() != null) {
            data.put("matchStrategy", result.matchStrategy());
        }
        if (result.matchCandidateCount() != null) {
            data.put("matchCandidateCount", result.matchCandidateCount());
        }
        if (result.casRetried()) {
            data.put("casRetried", Boolean.TRUE);
            data.put("attempts", result.attempts());
        }
        return okResult(data);
    }
}
