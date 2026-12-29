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
            if (useHomeClient(context)) {
                return executeHomeEdit(params, context);
            }
            Path filePath = requireFilePath(params, context, true);
            String agentPath = toAgentPath(filePath, context);
            if (Files.isSymbolicLink(filePath)) {
                return argumentError("edit_symlink_refused",
                        "Refusing to write through symlink: " + agentPath
                                + ". Resolve the symlink and pass the real target path explicitly.",
                        "Pass the real workspace file path instead of a symlink.");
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
            String oldString = WorkspaceTextCodec.normalizeLineEndings(String.valueOf(oldValue));
            String requestedNewString = WorkspaceTextCodec.normalizeLineEndings(String.valueOf(newValue));
            boolean replaceAll = readBoolean(params, "replace_all", false);

            if (oldString.equals(requestedNewString)) {
                return argumentError("edit_no_change",
                        "No changes to make: old_string and new_string are exactly the same.",
                        "Provide different old_string and new_string.");
            }
            String absolutePath = filePath.toAbsolutePath().normalize().toString();

            if (!Files.exists(filePath)) {
                if (oldString.isEmpty()) {
                    return performEdit(context, agentPath, filePath, absolutePath,
                            "", "", requestedNewString, requestedNewString,
                            null, replaceAll, null, null);
                }
                return argumentError("FILE_NOT_EXIST", missingFileMessage(filePath),
                        "Use workspace_write to create a new file, or check the path with workspace_glob.");
            }
            if (Files.isDirectory(filePath)) {
                return argumentError("FILE_NOT_EXIST",
                        "File path is a directory: " + agentPath,
                        "Pass a file path, not a directory.");
            }
            long sizeBytes = Files.size(filePath);
            if (sizeBytes > MAX_EDIT_FILE_SIZE_BYTES) {
                return argumentError("FILE_TOO_LARGE",
                        "File is too large to edit (1GB). Maximum editable file size is 1GB.",
                        "Edit the file in another tool or split it first.");
            }

            WorkspaceTextCodec.DecodedText decoded;
            try {
                decoded = WorkspaceTextCodec.readText(filePath, null);
            } catch (WorkspaceTextCodec.WorkspaceUnsupportedTextException e) {
                return argumentError("FILE_UNSUPPORTED_ENCODING", e.getMessage() + ": " + agentPath,
                        "Only UTF-8, UTF-16LE and GB2312/GBK/GB18030 text files are supported.");
            }
            String content = decoded.content();
            long mtimeMs = Files.getLastModifiedTime(filePath).toMillis();

            if (oldString.isEmpty()) {
                if (!content.trim().isEmpty()) {
                    return argumentError("FILE_EXISTS_NO_OLD_STRING",
                            "Cannot create new file - file already exists.",
                            "Provide old_string matching existing content, or use workspace_write for a full overwrite.");
                }
                WorkspaceReadFreshness.Failure freshness = WorkspaceReadFreshness.checkEditableFresh(
                        context, absolutePath, content, mtimeMs, sizeBytes);
                if (freshness != null) {
                    return readStateFailure(freshness);
                }
                return performEdit(context, agentPath, filePath, absolutePath,
                        content, "", requestedNewString, requestedNewString,
                        decoded, replaceAll, null, null);
            }

            if (filePath.getFileName() != null
                    && filePath.getFileName().toString().endsWith(".ipynb")) {
                return argumentError("NOTEBOOK_FILE",
                        "File is a Jupyter Notebook. Use the NotebookEdit to edit this file.",
                        "Notebook editing is not supported by workspace_edit.");
            }

            WorkspaceReadFreshness.Failure freshness = WorkspaceReadFreshness.checkEditableFresh(
                    context, absolutePath, content, mtimeMs, sizeBytes);
            if (freshness != null) {
                return readStateFailure(freshness);
            }

            WorkspaceEditMatcher.Result match = WorkspaceEditMatcher.find(content, oldString, replaceAll);
            if ("not_found".equals(match.status())) {
                return argumentError("OLD_STRING_NOT_FOUND",
                        "String to replace not found in file.\nString: " + oldString,
                        "Re-read the file and copy old_string exactly (without line-number prefixes).");
            }
            if (match.ambiguous()) {
                return argumentError("AMBIGUOUS_REPLACE",
                        ambiguousMessage(match.candidateCount(), oldString),
                        "Provide more surrounding context or set replace_all=true.");
            }
            String actualOldString = match.actualString();
            int matchCount = WorkspaceEditMatcher.countOccurrences(content, actualOldString);
            if (!replaceAll && matchCount > 1) {
                return argumentError("AMBIGUOUS_REPLACE",
                        ambiguousMessage(matchCount, oldString),
                        "Provide more surrounding context or set replace_all=true.");
            }
            String normalizedNewString = WorkspaceEditMatcher.normalizeReplacementForMatch(
                    match.strategy(), requestedNewString);
            String actualNewString = WorkspaceEditMatcher.preserveQuoteStyle(
                    oldString, actualOldString, normalizedNewString);
            String newContent = applyEdit(content, actualOldString, actualNewString, replaceAll);
            return performEdit(context, agentPath, filePath, absolutePath,
                    content, actualOldString, actualNewString, newContent,
                    decoded, replaceAll, match.strategy(), match.candidateCount());
        } catch (WorkspaceAccessException e) {
            log.warn("{} workspace_edit failed, input={}", requestId(context), input, e);
            return accessError("edit", e,
                    "Use a concrete file path inside the workspace, or skills/<name>/...");
        } catch (IOException e) {
            log.error("{} workspace_edit io error, input={}", requestId(context), input, e);
            return argumentError("edit_io_error", "workspace_edit failed to edit file: " + e.getMessage(),
                    "Check the target path and permissions, then retry.");
        } catch (Exception e) {
            log.error("{} workspace_edit error, input={}", requestId(context), input, e);
            return argumentError("edit_execute_failed", "workspace_edit execute failed: " + e.getMessage(),
                    "Check the input parameters and retry.");
        }
    }

    private ToolResultPayload readStateFailure(WorkspaceReadFreshness.Failure freshness) {
        String errorCode = "file_stale".equals(freshness.errorCode()) ? "STALE_FILE" : "FILE_NOT_READ";
        return argumentError(errorCode, freshness.message(),
                "Read the file again with workspace_read, then retry the edit.");
    }

    private ToolResultPayload performEdit(AgentContext context, String agentPath, Path filePath,
                                          String absolutePath, String originalFile,
                                          String actualOldString, String actualNewString,
                                          String newContent, WorkspaceTextCodec.DecodedText decoded,
                                          boolean replaceAll, String matchStrategy, Integer matchCandidateCount)
            throws IOException {
        WorkspaceTextCodec.Encoding encoding = decoded == null ? null : decoded.encoding();
        WorkspaceTextCodec.LineEndings lineEndings = decoded == null
                ? WorkspaceTextCodec.detectLineEndings(originalFile) : decoded.lineEndings();
        byte[] bytes = WorkspaceTextCodec.encode(newContent, encoding, lineEndings);
        WorkspaceTextCodec.atomicWrite(filePath, bytes);

        long newMtime = Files.getLastModifiedTime(filePath).toMillis();
        long newSize = Files.size(filePath);
        WorkspaceReadFreshness.updateAfterWrite(context, absolutePath, newContent,
                newMtime, newSize, "Edit");

        if (context != null) {
            Path workspaceRoot = requireWorkspaceRoot(context);
            String relativePath = toRelativePath(workspaceRoot, filePath);
            WorkspaceFileRegistration.registerLocalFile(context, relativePath, filePath, "编辑文件");
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("filePath", agentPath);
        putHomePath(data, toHomePath(filePath, context));
        data.put("oldString", actualOldString);
        data.put("newString", actualNewString);
        data.put("originalFile", originalFile);
        data.put("structuredPatch", WorkspaceStructuredPatch.create(originalFile, newContent));
        data.put("userModified", Boolean.FALSE);
        data.put("replaceAll", replaceAll);
        if (matchStrategy != null) {
            data.put("matchStrategy", matchStrategy);
        }
        if (matchCandidateCount != null) {
            data.put("matchCandidateCount", matchCandidateCount);
        }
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

    private String ambiguousMessage(int matchCount, String oldString) {
        if (matchCount > 0) {
            return "Found " + matchCount + " matches of the string to replace, but replace_all is false. "
                    + "To replace all occurrences, set replace_all to true. To replace only one occurrence, "
                    + "please provide more context to uniquely identify the instance.\nString: " + oldString;
        }
        return "old_string is not unique in the file. Provide more surrounding context or set replace_all to true.";
    }


    /**
     * Home API 编辑路径（阶段2子段B）：8 级匹配、引号保持、原子写与
     * CAS 重应用在 Python；Java 做协议面：参数校验、先读后写判定、
     * ifMatch 取已读 version、结果/冲突副本汇报、已读与产物登记。
     * 文件在读后被改时不预判 stale——Python 重读最新内容重新应用
     * old_string，casRetried 透传到结果；3 次仍冲突时冲突副本路径
     * 在错误消息里汇报。无 userId/自定义根仍走本地路径（过渡期）。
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
        String agentPath = logicalToAgentPath(logical, context);
        boolean creating = oldString.isEmpty() && !stat.exists();
        Long ifMatch = null;
        if (creating) {
            ifMatch = 0L;
        } else if (stat.exists() && !stat.isDir()) {
            String absolutePath = homeAbsolutePath(logical, context);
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
                String message = e.getMessage();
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
        String absolutePath = homeAbsolutePath(result.path(), context);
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
        WorkspaceFileRegistration.registerLocalFile(context, result.path(),
                Path.of(absolutePath), "编辑文件");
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
