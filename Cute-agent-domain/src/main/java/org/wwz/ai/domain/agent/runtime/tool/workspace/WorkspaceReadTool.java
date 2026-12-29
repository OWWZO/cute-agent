package org.wwz.ai.domain.agent.runtime.tool.workspace;

import org.wwz.ai.domain.agent.adapter.port.HomeClientException;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.llm.content.ImageBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolOutputSchemas;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolResultBudgetPolicy;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 对齐 ZCode Read：文本 token 预算/续读、unchanged stub、缺失建议与图片基础能力。
 */
public class WorkspaceReadTool extends AbstractWorkspacePathTool {

    public static final String FILE_UNCHANGED_STUB =
            "Wasted call — file unchanged since your last Read. Refer to that earlier tool_result instead.";

    public static final long READ_MAX_FILE_SIZE_BYTES = 256L * 1024;
    public static final int READ_MAX_OUTPUT_TOKENS = 25_000;
    public static final int READ_DEFAULT_MAX_LINES = 2_000;
    public static final long READ_IMAGE_MAX_BASE64_BYTES = 5L * 1024 * 1024;
    public static final long READ_IMAGE_MAX_INPUT_BYTES = 20L * 1024 * 1024;
    private static final int READ_TOKEN_BUDGET_PARTIAL_TARGET =
            (int) Math.floor(READ_MAX_OUTPUT_TOKENS * 0.85);
    private static final int ESTIMATED_TOKEN_CHAR_DIVISOR = 3;

    private static final Set<String> UNSUPPORTED_BINARY_EXTENSIONS = Set.of(
            "7z", "a", "bin", "bz2", "class", "dll", "dmg", "dylib", "exe", "gz",
            "jar", "o", "pyc", "rar", "so", "tar", "tgz", "wasm", "zip");
    private static final Set<String> BLOCKING_DEVICE_PATHS = Set.of(
            "/dev/console", "/dev/fd/0", "/dev/fd/1", "/dev/fd/2", "/dev/full",
            "/dev/random", "/dev/stderr", "/dev/stdin", "/dev/stdout", "/dev/tty",
            "/dev/urandom", "/dev/zero");
    private static final Set<String> VIDEO_EXTENSIONS = Set.of(
            "mp4", "mov", "webm", "mkv", "m4v", "avi");
    private static final Set<String> SUPPORTED_IMAGE_EXTENSIONS = Set.of(
            "jpg", "jpeg", "png", "gif", "webp");

    public WorkspaceReadTool(WorkspaceService workspaceService, WorkspaceRuntimeOptions workspaceRuntimeOptions) {
        super(workspaceService, workspaceRuntimeOptions);
    }

    @Override
    public String getName() {
        return "workspace_read";
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.readOnly(ToolSideEffectScope.NONE, true, true).toBuilder()
                .outputSchema(ToolOutputSchemas.workspaceRead())
                .resultBudget(ToolResultBudgetPolicy.builder()
                        .maxInlineBytes((int) READ_MAX_FILE_SIZE_BYTES)
                        .maxModelBytes((int) READ_MAX_FILE_SIZE_BYTES)
                        .strategy(ToolResultBudgetPolicy.Strategy.TRUNCATE)
                        .build())
                .build();
    }

    @Override
    public String getDescription() {
        return withWorkspaceHint(
                "Reads a file from the session workspace.\n"
                        + "- `file_path` is required; use a workspace-relative path, a workspace-internal absolute path, or skills/... .\n"
                        + "- Reads the whole file by default, capped at 256KB and about " + READ_MAX_OUTPUT_TOKENS
                        + " estimated tokens (larger files return a partial view or an error); "
                        + "use `offset` and `limit` (lines) for long files.\n"
                        + "- Text results use cat -n format, with line numbers starting at 1.\n"
                        + "- Reads images (PNG, JPG, GIF, WebP) and presents them as image media when the model supports images.\n"
                        + "- Binary files, PDF and video files are rejected explicitly.\n"
                        + "- Do NOT re-read a file you just edited to verify.");
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("file_path", Map.of(
                "type", "string",
                "description", "The file path to read (workspace-relative, workspace-internal absolute, or skills/...)"));
        properties.put("offset", Map.of(
                "type", "integer",
                "minimum", 0,
                "description", "The line number to start reading from (line 1 is the first line). Only provide when the file is too large to read at once."));
        properties.put("limit", Map.of(
                "type", "integer",
                "minimum", 1,
                "description", "The number of lines to read. Only provide when the file is too large to read at once."));

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", List.of("file_path"));
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext context) {
        try {
            Map<String, Object> params = requireInputMap(input);
            String rawPath = String.valueOf(params.get("file_path") == null ? "" : params.get("file_path")).trim();
            String preflight = preflightReadPath(rawPath);
            if (preflight != null) {
                return argumentError("read_invalid_path", preflight,
                        "Use a readable text or supported image file in the workspace.");
            }
            if (useHomeClient(context)) {
                // 阶段1读路径切换：有 userId + HomeFileClient 时走 Python Home API，
                // cwd 为基准；无 userId 或 client 缺失走旧本地路径（过渡期）。
                return executeHomeRead(params, rawPath, context);
            }
            Path filePath = requireFilePath(params, context, false);
            String agentPath = toAgentPath(filePath, context);
            if (Files.isDirectory(filePath)) {
                return argumentError("read_path_is_directory",
                        "File path is a directory: " + agentPath,
                        "Use workspace_list or workspace_glob to inspect directories.");
            }
            if (!Files.exists(filePath)) {
                return argumentError("read_file_not_found", missingFileMessage(filePath),
                        "Check the path, or use workspace_glob to find the file.");
            }

            String extension = extension(filePath);
            if (SUPPORTED_IMAGE_EXTENSIONS.contains(extension)) {
                return readImage(filePath, agentPath, extension, context);
            }
            if (VIDEO_EXTENSIONS.contains(extension)) {
                return argumentError("read_unsupported_video",
                        "Video files are not supported by workspace_read yet: " + agentPath,
                        "This capability is deferred; do not retry as text.");
            }
            if ("pdf".equals(extension)) {
                return argumentError("read_unsupported_pdf",
                        "PDF files are not supported by workspace_read yet: " + agentPath,
                        "This capability is deferred; do not retry as text.");
            }
            if ("bmp".equals(extension) || "tif".equals(extension) || "tiff".equals(extension)) {
                return argumentError("read_unsupported_image",
                        "Unsupported image format: ." + extension
                                + ". workspace_read supports PNG, JPEG, GIF and WebP.",
                        "Convert the image to PNG/JPEG/GIF/WebP first.");
            }

            Long offset = readOptionalLong(params, "offset");
            Long limit = readOptionalLong(params, "limit");
            if (offset != null && (offset < 0 || offset > 9_007_199_254_740_991L)) {
                return argumentError("read_invalid_offset", "offset must be a non-negative integer", "Pass offset >= 0.");
            }
            if (limit != null && (limit <= 0 || limit > 9_007_199_254_740_991L)) {
                return argumentError("read_invalid_limit", "limit must be a positive integer", "Pass limit >= 1.");
            }

            String absolutePath = filePath.toAbsolutePath().normalize().toString();
            long mtimeMs = Files.getLastModifiedTime(filePath).toMillis();
            long sizeBytes = Files.size(filePath);
            Long cacheOffset = offset == null ? 1L : offset;

            if (context != null) {
                WorkspaceFileReadState cached = context.getWorkspaceFileReadState(
                        absolutePath, cacheOffset, limit);
                if (cached != null && isCachedReadFresh(cached, mtimeMs, sizeBytes)) {
                    Map<String, Object> unchanged = new LinkedHashMap<>();
                    unchanged.put("type", "file_unchanged");
                    unchanged.put("filePath", agentPath);
                    putHomePath(unchanged, toHomePath(filePath, context));
                    return okResult(unchanged);
                }
            }

            long offsetLine = offset == null || offset <= 1 ? 0L : offset - 1;
            WorkspaceTextCodec.TextRange range;
            try {
                range = WorkspaceTextCodec.readRange(filePath,
                        limit == null ? READ_MAX_FILE_SIZE_BYTES : null, offsetLine, limit);
            } catch (WorkspaceTextCodec.WorkspaceTextTooLargeException e) {
                return argumentError("read_file_too_large", e.getMessage(),
                        "Use offset and limit parameters to read portions of the file.");
            } catch (WorkspaceTextCodec.WorkspaceUnsupportedTextException e) {
                return argumentError("read_unsupported_encoding",
                        e.getMessage() + ": " + agentPath,
                        "Only UTF-8, UTF-16LE and GB2312/GBK/GB18030 text files are supported.");
            }

            return finishTextRead(context, agentPath, toHomePath(filePath, context),
                    absolutePath, mtimeMs, sizeBytes,
                    offset, limit, range.content(),
                    (int) Math.min(Integer.MAX_VALUE, range.totalLines()),
                    range.numLines(), range.bytesRead());
        } catch (WorkspaceAccessException e) {
            log.warn("{} workspace_read failed, input={}", requestId(context), input, e);
            return accessError("read", e,
                    "Use a workspace-relative path to a readable text or image file, or skills/<name>/...");
        } catch (IOException e) {
            log.error("{} workspace_read io error, input={}", requestId(context), input, e);
            return argumentError("read_io_error", "workspace_read failed to read file: " + e.getMessage(),
                    "Check that the file is readable, then retry.");
        } catch (Exception e) {
            log.error("{} workspace_read error, input={}", requestId(context), input, e);
            return argumentError("read_execute_failed", "workspace_read execute failed: " + e.getMessage(),
                    "Check the input parameters and retry.");
        }
    }


    /**
     * 文本读收尾（本地与 Home API 共用）：token 上限、partial view、
     * 已读登记（mtime/size/revisionId/contentHash）与结果形状保持一致。
     */
    private ToolResultPayload finishTextRead(AgentContext context, String agentPath,
                                             String homePath,
                                             String absolutePath, long mtimeMs, long sizeBytes,
                                             Long offset, Long limit, String selectedContent,
                                             int totalLines, int numLines, long bytesRead) {
        return finishTextRead(context, agentPath, homePath, absolutePath, mtimeMs, sizeBytes,
                offset, limit, selectedContent, totalLines, numLines, bytesRead, null);
    }

    private ToolResultPayload finishTextRead(AgentContext context, String agentPath,
                                             String homePath,
                                             String absolutePath, long mtimeMs, long sizeBytes,
                                             Long offset, Long limit, String selectedContent,
                                             int totalLines, int numLines, long bytesRead,
                                             Long fileVersion) {
        long outputStartLine = offset == null ? 1L : offset;
        boolean normalizedEmpty = selectedContent.isEmpty() && numLines == 0
                && outputStartLine == 1 && totalLines == 0;
        if (normalizedEmpty) {
            numLines = 1;
            totalLines = 1;
        }

        boolean truncated = false;
        boolean truncatedByTokenCap = false;
        String partialViewNotice = null;
        String outputContent = selectedContent;
        int estTokens = estimateTokens(selectedContent);
        if (estTokens > READ_MAX_OUTPUT_TOKENS) {
            boolean allowPartialFallback = (offset == null || offset <= 1) && limit == null;
            if (!allowPartialFallback) {
                String message = "File content (" + estTokens + " tokens) exceeds maximum allowed tokens ("
                        + READ_MAX_OUTPUT_TOKENS + "). Use offset and limit parameters to read specific portions "
                        + "of the file, or search for specific content instead of reading the whole file.";
                return argumentError("read_output_too_many_tokens", message,
                        "Narrow the range with offset/limit or use workspace_grep.");
            }
            String[] contentLines = selectedContent.split("\n", -1);
            int prefixLines = findLargestPrefixWithinTokenBudget(contentLines);
            if (prefixLines > 0) {
                outputContent = String.join("\n",
                        java.util.Arrays.asList(contentLines).subList(0, prefixLines));
                numLines = prefixLines;
                long endLine = outputStartLine + prefixLines - 1;
                partialViewNotice = "The file is too large to display in full (" + estTokens
                        + " estimated tokens, limit " + READ_MAX_OUTPUT_TOKENS + "). "
                        + "Showing a partial view of lines " + outputStartLine + "-" + endLine
                        + " of " + totalLines + ". Use Read with offset " + (endLine + 1)
                        + " and limit " + READ_DEFAULT_MAX_LINES
                        + " to continue, or use a search tool to find a specific section.";
                truncated = true;
                truncatedByTokenCap = true;
            } else {
                int charCount = findLargestPrefixCharsWithinTokenBudget(selectedContent);
                if (charCount <= 0) {
                    return argumentError("read_output_too_many_tokens",
                            "File content (" + estTokens + " tokens) exceeds maximum allowed tokens ("
                                    + READ_MAX_OUTPUT_TOKENS + ").",
                            "Use offset and limit to read a smaller range.");
                }
                outputContent = selectedContent.substring(0, charCount);
                numLines = 1;
                partialViewNotice = "The file is too large to display in full (" + estTokens
                        + " estimated tokens, limit " + READ_MAX_OUTPUT_TOKENS + "). "
                        + "Showing a partial view of the first line because the first line alone exceeds "
                        + "the token budget. Use Read with a smaller range or use a search tool to find "
                        + "a specific section.";
                truncated = true;
                truncatedByTokenCap = true;
            }
        }

        String outputHash = WorkspaceReadStateStore.sha256Hex(outputContent);
        if (context != null) {
            context.markWorkspaceFileRead(WorkspaceFileReadState.builder()
                    .absolutePath(absolutePath)
                    .offset(offset)
                    .limit(limit)
                    .mtimeMs((long) Math.floor(mtimeMs))
                    .sizeBytes(sizeBytes)
                    .revisionId(WorkspaceReadFreshness.revisionId(mtimeMs, sizeBytes))
                    .fileVersion(fileVersion)
                    .contentHash(outputHash)
                    .partialView(truncatedByTokenCap)
                    .truncatedByTokenCap(truncatedByTokenCap)
                    .sourceTool("Read")
                    .readAt(System.currentTimeMillis())
                    .build());
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("type", "text");
        data.put("filePath", agentPath);
        putHomePath(data, homePath);
        data.put("content", outputContent);
        data.put("numLines", numLines);
        data.put("startLine", outputStartLine);
        data.put("totalLines", totalLines);
        data.put("sizeBytes", sizeBytes);
        data.put("bytesRead", bytesRead);
        data.put("truncated", truncated);
        if (truncatedByTokenCap) {
            data.put("truncatedByTokenCap", Boolean.TRUE);
        }
        if (partialViewNotice != null) {
            data.put("partialViewNotice", partialViewNotice);
        }
        return okResult(data);
    }

    /**
     * Home API 读路径（阶段1）：stat 定性、bytes 模式取内容后用本地 codec
     * 解码切片（编码/换行语义与旧路径一致）；超过 Python 单次上限的大文件
     * 用行模式。已读登记的 absolutePath 仍用 Home 物理路径（过渡期），
     * 使本地 write/edit 的先读后写判定能认到这次读取；阶段3再换逻辑路径。
     */
    private ToolResultPayload executeHomeRead(Map<String, Object> params, String rawPath,
                                              AgentContext context) {
        if (rawPath.isBlank()) {
            throw new WorkspaceAccessException(
                    "path is required (received keys: " + params.keySet() + "; required: [file_path])");
        }
        if (rawPath.matches(".*[*?\\[\\]].*")) {
            throw new WorkspaceAccessException(
                    "path must be a concrete file or directory, not a wildcard pattern: " + rawPath
                            + ". Put wildcard matching in pattern and pass only a directory or file path in path.");
        }
        HomeInput input = toHomeInput(rawPath, context);
        String ownerId = context.getUserId();
        HomeFileClient.HomeStat stat;
        try {
            stat = homeFileClient.stat(ownerId, input.path(), input.cwd());
        } catch (HomeClientException e) {
            if ("HOME_PATH_INVALID".equals(e.getErrorCode())) {
                throw new WorkspaceAccessException(e.getMessage());
            }
            throw e;
        }
        String agentPath = logicalToAgentPath(stat.path(), context);
        if (!stat.exists()) {
            return argumentError("read_file_not_found",
                    "File does not exist. Note: your current working directory is .",
                    "Check the path, or use workspace_glob to find the file.");
        }
        if (stat.isDir()) {
            return argumentError("read_path_is_directory",
                    "File path is a directory: " + agentPath,
                    "Use workspace_list or workspace_glob to inspect directories.");
        }
        String extension = extensionOf(stat.path());
        if (SUPPORTED_IMAGE_EXTENSIONS.contains(extension)) {
            return readHomeImage(input, stat, agentPath, extension, context);
        }
        if (VIDEO_EXTENSIONS.contains(extension)) {
            return argumentError("read_unsupported_video",
                    "Video files are not supported by workspace_read yet: " + agentPath,
                    "This capability is deferred; do not retry as text.");
        }
        if ("pdf".equals(extension)) {
            return argumentError("read_unsupported_pdf",
                    "PDF files are not supported by workspace_read yet: " + agentPath,
                    "This capability is deferred; do not retry as text.");
        }
        if ("bmp".equals(extension) || "tif".equals(extension) || "tiff".equals(extension)) {
            return argumentError("read_unsupported_image",
                    "Unsupported image format: ." + extension
                            + ". workspace_read supports PNG, JPEG, GIF and WebP.",
                    "Convert the image to PNG/JPEG/GIF/WebP first.");
        }
        Long offset = readOptionalLong(params, "offset");
        Long limit = readOptionalLong(params, "limit");
        if (offset != null && (offset < 0 || offset > 9_007_199_254_740_991L)) {
            return argumentError("read_invalid_offset", "offset must be a non-negative integer", "Pass offset >= 0.");
        }
        if (limit != null && (limit <= 0 || limit > 9_007_199_254_740_991L)) {
            return argumentError("read_invalid_limit", "limit must be a positive integer", "Pass limit >= 1.");
        }
        long mtimeMs = stat.mtimeMs() == null ? 0L : stat.mtimeMs();
        long sizeBytes = stat.size() == null ? 0L : stat.size();
        String absolutePath = homeAbsolutePath(stat.path(), context);
        Long cacheOffset = offset == null ? 1L : offset;
        if (context != null) {
            WorkspaceFileReadState cached = context.getWorkspaceFileReadState(
                    absolutePath, cacheOffset, limit);
            if (cached != null && isCachedReadFresh(cached, mtimeMs, sizeBytes)) {
                Map<String, Object> unchanged = new LinkedHashMap<>();
                unchanged.put("type", "file_unchanged");
                unchanged.put("filePath", agentPath);
                putHomePath(unchanged, logicalHomePath(stat.path()));
                return okResult(unchanged);
            }
        }
        if (limit == null && sizeBytes > READ_MAX_FILE_SIZE_BYTES) {
            return argumentError("read_file_too_large",
                    "File content (" + WorkspaceTextCodec.formatFileSize(sizeBytes)
                            + ") exceeds maximum allowed size ("
                            + WorkspaceTextCodec.formatFileSize(READ_MAX_FILE_SIZE_BYTES)
                            + "). Use offset and limit parameters to read specific portions "
                            + "of the file, or search for specific content instead of reading the whole file.",
                    "Use offset and limit parameters to read portions of the file.");
        }
        if (sizeBytes <= HOME_READ_MAX_BYTES) {
            byte[] bytes = readHomeBytes(input, ownerId, sizeBytes);
            WorkspaceTextCodec.DecodedText decoded;
            try {
                decoded = WorkspaceTextCodec.decode(bytes);
            } catch (WorkspaceTextCodec.WorkspaceUnsupportedTextException e) {
                return argumentError("read_unsupported_encoding",
                        e.getMessage() + ": " + agentPath,
                        "Only UTF-8, UTF-16LE and GB2312/GBK/GB18030 text files are supported.");
            }
            List<String> lines = decoded.content().isEmpty()
                    ? List.of() : List.of(decoded.content().split("\n", -1));
            long start = offset == null || offset <= 1 ? 0L : offset - 1;
            start = Math.min(start, lines.size());
            long end = limit == null ? lines.size()
                    : Math.min((long) lines.size(), start + limit);
            List<String> selected = lines.subList((int) start, (int) Math.max(start, end));
            return finishTextRead(context, agentPath, logicalHomePath(stat.path()),
                    absolutePath, mtimeMs, sizeBytes,
                    offset, limit, String.join("\n", selected),
                    lines.size(), selected.size(), bytes.length, stat.version());
        }
        // 大文件行模式：Python 侧切片，只回选中行；编码语义阶段2在 Python 对齐。
        int offsetLine = offset == null || offset <= 1 ? 1
                : (int) Math.min(offset, Integer.MAX_VALUE);
        int limitLines = limit == null ? READ_DEFAULT_MAX_LINES
                : (int) Math.min(limit, Integer.MAX_VALUE);
        HomeFileClient.HomeRead read = homeFileClient.read(ownerId, input.path(), input.cwd(),
                HomeFileClient.ReadOptions.lines(offsetLine, limitLines, HOME_READ_MAX_BYTES));
        String content = read.content() == null ? "" : read.content()
                .replace("\r\n", "\n").replace('\r', '\n');
        int numLines = read.endLine() != null && read.offsetLine() != null
                && read.endLine() >= read.offsetLine()
                ? read.endLine() - read.offsetLine() + 1 : 0;
        int totalLines = read.totalLines() == null ? numLines : read.totalLines();
        long bytesRead = read.bytesRead() == null ? 0L : read.bytesRead();
        return finishTextRead(context, agentPath, logicalHomePath(stat.path()),
                absolutePath, mtimeMs, sizeBytes,
                offset, limit, content, totalLines, numLines, bytesRead, stat.version());
    }

    /** Python Home read 单次 limitBytes 上限（MAX_LIMIT_BYTES）。 */
    private static final long HOME_READ_MAX_BYTES = 16L * 1024 * 1024;

    private byte[] readHomeBytes(HomeInput input, String ownerId, long sizeBytes) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        long offset = 0L;
        while (offset < sizeBytes || (sizeBytes == 0 && offset == 0)) {
            long chunk = Math.min(HOME_READ_MAX_BYTES, Math.max(1L, sizeBytes - offset));
            HomeFileClient.HomeRead read = homeFileClient.read(
                    ownerId, input.path(), input.cwd(),
                    HomeFileClient.ReadOptions.bytes(offset, chunk));
            byte[] bytes = decodeHomeContent(read);
            out.write(bytes, 0, bytes.length);
            if (bytes.length == 0 || !read.truncated()) {
                break;
            }
            offset += bytes.length;
        }
        return out.toByteArray();
    }

    private static byte[] decodeHomeContent(HomeFileClient.HomeRead read) {
        if (read.contentBase64() != null) {
            return Base64.getDecoder().decode(read.contentBase64());
        }
        return read.content() == null ? new byte[0]
                : read.content().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private ToolResultPayload readHomeImage(HomeInput input, HomeFileClient.HomeStat stat,
                                            String agentPath, String extension,
                                            AgentContext context) {
        if (context == null || !context.isSupportsImage()) {
            return argumentError("read_image_unsupported_model",
                    "The current model does not support image input, so image files cannot be read: " + agentPath,
                    "Switch to a model with supportsImage enabled, or inspect the image with another tool.");
        }
        long size = stat.size() == null ? 0L : stat.size();
        if (size > READ_IMAGE_MAX_INPUT_BYTES) {
            return argumentError("read_image_input_too_large",
                    "Image size (" + WorkspaceTextCodec.formatFileSize(size)
                            + ") exceeds maximum allowed input size (20MB): " + agentPath,
                    "Crop or compress the image before reading it.");
        }
        byte[] bytes = readHomeBytes(input, context.getUserId(), size);
        return readImageBytes(bytes, agentPath, logicalHomePath(stat.path()), extension);
    }

    private static String extensionOf(String logicalPath) {
        String name = logicalPath == null ? "" : logicalPath;
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase();
    }

    private String preflightReadPath(String rawPath) {
        if (rawPath.isEmpty()) {
            return null;
        }
        String lower = rawPath.toLowerCase();
        if (BLOCKING_DEVICE_PATHS.contains(lower)) {
            return "Cannot read '" + rawPath + "': this device file would block or produce infinite output.";
        }
        int slash = Math.max(lower.lastIndexOf('/'), lower.lastIndexOf('\\'));
        String basename = slash >= 0 ? lower.substring(slash + 1) : lower;
        int dot = basename.lastIndexOf('.');
        if (dot > 0) {
            String extension = basename.substring(dot + 1);
            if (UNSUPPORTED_BINARY_EXTENSIONS.contains(extension)) {
                return "This tool cannot read binary files. The file appears to be a binary ."
                        + extension + " file. Please use appropriate tools for binary file analysis.";
            }
        }
        return null;
    }

    private ToolResultPayload readImage(Path filePath, String agentPath, String extension,
                                        AgentContext context) throws IOException {
        if (context == null || !context.isSupportsImage()) {
            return argumentError("read_image_unsupported_model",
                    "The current model does not support image input, so image files cannot be read: " + agentPath,
                    "Switch to a model with supportsImage enabled, or inspect the image with another tool.");
        }
        long size = Files.size(filePath);
        if (size > READ_IMAGE_MAX_INPUT_BYTES) {
            return argumentError("read_image_input_too_large",
                    "Image size (" + WorkspaceTextCodec.formatFileSize(size)
                            + ") exceeds maximum allowed input size (20MB): " + agentPath,
                    "Crop or compress the image before reading it.");
        }
        byte[] bytes = Files.readAllBytes(filePath);
        return readImageBytes(bytes, agentPath, toHomePath(filePath, context), extension);
    }

    private ToolResultPayload readImageBytes(byte[] bytes, String agentPath, String homePath, String extension) {
        String base64 = Base64.getEncoder().encodeToString(bytes);
        if (base64.length() > READ_IMAGE_MAX_BASE64_BYTES) {
            return argumentError("read_image_base64_too_large",
                    "Image base64 payload exceeds maximum allowed size (5MB): " + agentPath,
                    "Crop or compress the image before reading it.");
        }
        if (!isValidImage(bytes, extension)) {
            return argumentError("read_image_invalid",
                    "Image file is invalid or does not match its extension: " + agentPath,
                    "Check that the file is a valid PNG, JPEG, GIF or WebP image.");
        }
        String mimeType = switch (extension) {
            case "jpg", "jpeg" -> "image/jpeg";
            case "gif" -> "image/gif";
            case "webp" -> "image/webp";
            default -> "image/png";
        };
        Map<String, Object> dimensions = readDimensions(bytes);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("type", "image");
        data.put("filePath", agentPath);
        putHomePath(data, homePath);
        data.put("base64", base64);
        data.put("mimeType", mimeType);
        data.put("originalSize", bytes.length);
        data.put("transformedSize", bytes.length);
        data.put("resized", Boolean.FALSE);
        data.put("compressed", Boolean.FALSE);
        data.put("compressionStrategy", "original");
        if (dimensions != null) {
            data.put("dimensions", dimensions);
        }
        String dataUrl = "data:" + mimeType + ";base64," + base64;
        ModelContent content = ModelContent.of(List.of(new ImageBlock(mimeType, dataUrl, null)));
        return okResult(data).toBuilder().modelContent(content).build();
    }

    private Map<String, Object> readDimensions(byte[] bytes) {
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
            if (image == null || image.getWidth() <= 0 || image.getHeight() <= 0) {
                return null;
            }
            Map<String, Object> dimensions = new LinkedHashMap<>();
            dimensions.put("originalWidth", image.getWidth());
            dimensions.put("originalHeight", image.getHeight());
            dimensions.put("displayWidth", image.getWidth());
            dimensions.put("displayHeight", image.getHeight());
            return dimensions;
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isValidImage(byte[] bytes, String extension) {
        if (bytes == null || bytes.length < 4) {
            return false;
        }
        return switch (extension) {
            case "jpg", "jpeg" -> isJpeg(bytes);
            case "png" -> isPng(bytes);
            case "gif" -> isGif(bytes);
            case "webp" -> isWebp(bytes);
            default -> false;
        };
    }

    private static boolean isJpeg(byte[] bytes) {
        if ((bytes[0] & 0xff) != 0xff || (bytes[1] & 0xff) != 0xd8
                || (bytes[2] & 0xff) != 0xff) {
            return false;
        }
        return readImageMetadata(bytes) != null;
    }

    private static boolean isPng(byte[] bytes) {
        byte[] signature = {(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a};
        if (bytes.length < signature.length) {
            return false;
        }
        for (int index = 0; index < signature.length; index++) {
            if (bytes[index] != signature[index]) {
                return false;
            }
        }
        return readImageMetadata(bytes) != null;
    }

    private static boolean isGif(byte[] bytes) {
        if (bytes.length < 6) {
            return false;
        }
        String header = new String(bytes, 0, 6, java.nio.charset.StandardCharsets.US_ASCII);
        return ("GIF87a".equals(header) || "GIF89a".equals(header)) && readImageMetadata(bytes) != null;
    }

    private static boolean isWebp(byte[] bytes) {
        if (bytes.length < 16) {
            return false;
        }
        if (bytes[0] != 'R' || bytes[1] != 'I' || bytes[2] != 'F' || bytes[3] != 'F'
                || bytes[8] != 'W' || bytes[9] != 'E' || bytes[10] != 'B' || bytes[11] != 'P') {
            return false;
        }
        long declaredSize = (bytes[4] & 0xffL) | ((bytes[5] & 0xffL) << 8)
                | ((bytes[6] & 0xffL) << 16) | ((bytes[7] & 0xffL) << 24);
        if (declaredSize + 8 > bytes.length) {
            return false;
        }
        String chunk = new String(bytes, 12, 4, java.nio.charset.StandardCharsets.US_ASCII);
        return "VP8 ".equals(chunk) || "VP8L".equals(chunk) || "VP8X".equals(chunk);
    }

    private static BufferedImage readImageMetadata(byte[] bytes) {
        try {
            return ImageIO.read(new ByteArrayInputStream(bytes));
        } catch (Exception e) {
            return null;
        }
    }

    private boolean isCachedReadFresh(WorkspaceFileReadState entry, long mtimeMs, long sizeBytes) {
        if (entry.isPartialView()) {
            return false;
        }
        return (long) Math.floor(entry.getMtimeMs()) == (long) Math.floor(mtimeMs)
                && entry.getSizeBytes() == sizeBytes;
    }

    private static String extension(Path filePath) {
        String name = filePath.getFileName() == null ? "" : filePath.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase();
    }

    private static int estimateTokens(String text) {
        long sum = 0;
        for (int index = 0; index < text.length(); index++) {
            char current = text.charAt(index);
            sum += (current >= '\u4e00' && current <= '\u9fff') ? 2 : 1;
        }
        return (int) Math.ceil((double) sum / ESTIMATED_TOKEN_CHAR_DIVISOR);
    }

    private static int findLargestPrefixWithinTokenBudget(String[] lines) {
        int low = 0;
        int high = lines.length;
        while (low < high) {
            int mid = (int) Math.ceil((low + high) / 2.0);
            String candidate = String.join("\n",
                    java.util.Arrays.asList(lines).subList(0, mid));
            if (estimateTokens(candidate) <= READ_TOKEN_BUDGET_PARTIAL_TARGET) {
                low = mid;
            } else {
                high = mid - 1;
            }
        }
        return low;
    }

    private static int findLargestPrefixCharsWithinTokenBudget(String content) {
        int low = 0;
        int high = content.length();
        while (low < high) {
            int mid = (int) Math.ceil((low + high) / 2.0);
            if (estimateTokens(content.substring(0, mid)) <= READ_TOKEN_BUDGET_PARTIAL_TARGET) {
                low = mid;
            } else {
                high = mid - 1;
            }
        }
        return low;
    }
}
