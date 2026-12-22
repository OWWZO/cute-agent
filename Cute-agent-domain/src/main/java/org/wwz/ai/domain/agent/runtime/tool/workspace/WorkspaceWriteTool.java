package org.wwz.ai.domain.agent.runtime.tool.workspace;

import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.planmode.PlanArtifactStore;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolOutputSchemas;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolResultBudgetPolicy;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 对齐 ZCode Write：先读后写、stale 拒绝、原子写、编码/换行保持与 structuredPatch。
 */
public class WorkspaceWriteTool extends AbstractWorkspacePathTool {

    public WorkspaceWriteTool(WorkspaceService workspaceService, WorkspaceRuntimeOptions workspaceRuntimeOptions) {
        super(workspaceService, workspaceRuntimeOptions);
    }

    @Override
    public String getName() {
        return "workspace_write";
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.mutating(ToolSideEffectScope.WORKSPACE, false, false, null).toBuilder()
                .outputSchema(ToolOutputSchemas.workspaceWrite())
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
                "Writes a file to the workspace, overwriting if one exists.\n\n"
                        + "When to use: creating a new file, or fully replacing one you've already read. "
                        + "Overwriting an existing file you haven't read will fail. For partial changes, use workspace_edit instead.\n"
                        + "Parent directories are created automatically; existing encoding and line endings are preserved.");
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("file_path", Map.of(
                "type", "string",
                "description", "The file path to write (workspace-relative, workspace-internal absolute, or skills/...)"));
        properties.put("content", Map.of(
                "type", "string",
                "description", "The content to write to the file"));

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", List.of("file_path", "content"));
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext context) {
        try {
            Map<String, Object> params = requireInputMap(input);
            Path workspaceRoot = requireWorkspaceRoot(context);
            Path filePath = requireFilePath(params, context, true);
            Object contentValue = params.get("content");
            if (contentValue == null) {
                return argumentError("write_content_required", "content is required",
                        "Pass the complete file content as a string.");
            }
            String content = String.valueOf(contentValue);
            String absolutePath = filePath.toAbsolutePath().normalize().toString();
            String agentPath = toAgentPath(filePath, context);

            if (Files.isSymbolicLink(filePath)) {
                return argumentError("write_symlink_refused",
                        "Refusing to write through symlink: " + agentPath
                                + ". Resolve the symlink and pass the real target path explicitly.",
                        "Pass the real workspace file path instead of a symlink.");
            }

            boolean exists = Files.exists(filePath);
            String originalFile = null;
            WorkspaceTextCodec.Encoding encoding = null;
            WorkspaceTextCodec.LineEndings lineEndings = null;
            if (exists) {
                if (Files.isDirectory(filePath)) {
                    return argumentError("write_path_is_directory",
                            "Cannot write file content to a directory: " + agentPath,
                            "Pass a file path, not a directory.");
                }
                WorkspaceTextCodec.DecodedText decoded;
                try {
                    decoded = WorkspaceTextCodec.readText(filePath, null);
                } catch (WorkspaceTextCodec.WorkspaceUnsupportedTextException e) {
                    return argumentError("write_unsupported_encoding",
                            e.getMessage() + ": " + agentPath,
                            "Only UTF-8, UTF-16LE and GB2312/GBK/GB18030 text files are supported.");
                }
                long mtimeMs = Files.getLastModifiedTime(filePath).toMillis();
                long sizeBytes = Files.size(filePath);
                WorkspaceReadFreshness.Failure freshness = WorkspaceReadFreshness.checkEditableFresh(
                        context, absolutePath, decoded.content(), mtimeMs, sizeBytes);
                if (freshness != null) {
                    String errorCode = "file_stale".equals(freshness.errorCode())
                            ? "write_file_stale" : "write_file_not_read";
                    return argumentError(errorCode, freshness.message(),
                            "Call workspace_read on this file, then retry the write.");
                }
                originalFile = decoded.content();
                encoding = decoded.encoding();
                lineEndings = decoded.lineEndings();
            }

            byte[] bytes = WorkspaceTextCodec.encode(content, encoding, lineEndings);
            WorkspaceTextCodec.atomicWrite(filePath, bytes);
            long newMtime = Files.getLastModifiedTime(filePath).toMillis();
            long newSize = Files.size(filePath);
            WorkspaceReadFreshness.updateAfterWrite(context, absolutePath, content,
                    newMtime, newSize, "Write");

            if (context != null) {
                if (agentPath != null
                        && agentPath.replace('\\', '/').endsWith(PlanArtifactStore.RELATIVE_PLAN_PATH)
                        && context.getPlanModeState() != null) {
                    context.getPlanModeState().setPlan(content, agentPath);
                }
            }
            String relativePath = toRelativePath(workspaceRoot, filePath);
            WorkspaceFileRegistration.registerLocalFile(context, relativePath, filePath, "写入文件");

            boolean created = originalFile == null || originalFile.isEmpty();
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("type", created ? "create" : "update");
            data.put("filePath", agentPath);
            data.put("content", content);
            data.put("structuredPatch", created
                    ? List.of() : WorkspaceStructuredPatch.create(originalFile, content));
            if (created) {
                data.put("originalFile", null);
            } else {
                data.put("originalFile", originalFile);
            }
            data.put("userModified", Boolean.FALSE);
            return okResult(data);
        } catch (WorkspaceAccessException e) {
            log.warn("{} workspace_write failed, input={}", requestId(context), input, e);
            return accessError("write", e,
                    "Use a concrete file path inside the workspace, or skills/<name>/...");
        } catch (IOException e) {
            log.error("{} workspace_write io error, input={}", requestId(context), input, e);
            return argumentError("write_io_error", "workspace_write failed to write file: " + e.getMessage(),
                    "Check the target path and permissions, then retry.");
        } catch (Exception e) {
            log.error("{} workspace_write error, input={}", requestId(context), input, e);
            return argumentError("write_execute_failed", "workspace_write execute failed: " + e.getMessage(),
                    "Check the input parameters and retry.");
        }
    }
}
