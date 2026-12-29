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
                        + "If the file changed since you read it, the write fails instead of overwriting "
                        + "the newer content — re-read, then retry.\n"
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
            if (useHomeClient(context)) {
                return executeHomeWrite(params, context);
            }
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
            putHomePath(data, toHomePath(filePath, context));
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

    /**
     * Home API 写路径（阶段2子段B）：执行语义（编码/换行/BOM 保持、原子写、
     * structuredPatch、symlink 拒绝、记账）在 Python；Java 只做协议面：
     * 先读后写判定、ifMatch 取已读 version、冲突映射 write_file_stale、
     * 已读登记与产物登记。无 userId/自定义根仍走本地路径（过渡期，
     * 阶段6删旧链）。
     */
    private ToolResultPayload executeHomeWrite(Map<String, Object> params, AgentContext context) {
        Object pathValue = params.get("file_path");
        if (pathValue == null || String.valueOf(pathValue).isBlank()) {
            throw new WorkspaceAccessException(
                    "path is required (received keys: " + params.keySet() + "; required: [file_path])");
        }
        Object contentValue = params.get("content");
        if (contentValue == null) {
            return argumentError("write_content_required", "content is required",
                    "Pass the complete file content as a string.");
        }
        String content = String.valueOf(contentValue);
        HomeInput input = toHomeInput(String.valueOf(pathValue).trim(), context);
        String ownerId = context.getUserId();
        HomeFileClient.HomeStat stat;
        try {
            stat = homeFileClient.stat(ownerId, input.path(), input.cwd());
        } catch (HomeClientException e) {
            return homeError("write", e,
                    "Use a concrete file path inside the workspace, or skills/<name>/...");
        }
        String logical = stat.path();
        String agentPath = logicalToAgentPath(logical, context);
        if (stat.isDir()) {
            return argumentError("write_path_is_directory",
                    "Cannot write file content to a directory: " + agentPath,
                    "Pass a file path, not a directory.");
        }
        String absolutePath = homeAbsolutePath(logical, context);
        Long ifMatch;
        if (!stat.exists()) {
            // 期望不存在：期间被别人创建则冲突报错，不静默覆盖。
            ifMatch = 0L;
        } else {
            WorkspaceFileReadState lastRead =
                    WorkspaceReadFreshness.readStateForWrite(context, absolutePath);
            if (lastRead == null) {
                return argumentError("write_file_not_read",
                        WorkspaceReadFreshness.NOT_READ_MESSAGE,
                        "Call workspace_read on this file, then retry the write.");
            }
            // 已读 version 作 CAS 基线。读时未建版（version 为 null）
            // 不能退回当前 version——那会把读后外部改动误判为未改
            // （阶段2验收 stale 漏检）；要求重读建版后再写。
            if (lastRead.getFileVersion() == null) {
                return argumentError("write_file_stale",
                        "File has been modified since read: " + agentPath
                                + ". Re-read it, then retry the write.",
                        "Call workspace_read on this file, then retry the write.");
            }
            ifMatch = lastRead.getFileVersion();
        }
        HomeFileClient.HomeWrite result;
        try {
            result = homeFileClient.write(ownerId, input.path(), input.cwd(),
                    new HomeFileClient.WriteOptions(content, ifMatch,
                            java.util.UUID.randomUUID().toString(), context.getSessionId()));
        } catch (HomeClientException e) {
            if (e.isVersionConflict()) {
                return argumentError("write_file_stale",
                        "File has been modified since read: " + agentPath
                                + ". Re-read it, then retry the write.",
                        "Call workspace_read on this file, then retry the write.");
            }
            return homeError("write", e,
                    "Use a concrete file path inside the workspace, or skills/<name>/...");
        }
        long newMtime = result.mtimeMs() == null ? System.currentTimeMillis() : result.mtimeMs();
        long newSize = result.size() == null ? content.length() : result.size();
        WorkspaceReadFreshness.updateAfterWrite(context, absolutePath, content,
                newMtime, newSize, "Write", result.version());
        if (agentPath != null
                && agentPath.replace('\\', '/').endsWith(PlanArtifactStore.RELATIVE_PLAN_PATH)
                && context.getPlanModeState() != null) {
            context.getPlanModeState().setPlan(content, agentPath);
        }
        // 过渡期同机：物理文件在 Home 下，产物登记沿用本地登记；
        // 分机后文件不在 Java 磁盘，登记失败被忽略（阶段3上传桥接管）。
        WorkspaceFileRegistration.registerLocalFile(context, logical,
                Path.of(absolutePath), "写入文件");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("type", result.type());
        data.put("filePath", agentPath);
        putHomePath(data, logicalHomePath(logical));
        data.put("content", result.content());
        data.put("structuredPatch", result.structuredPatch());
        data.put("originalFile", result.originalFile());
        data.put("userModified", Boolean.FALSE);
        return okResult(data);
    }
}
