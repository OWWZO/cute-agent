package org.wwz.ai.domain.agent.runtime.tool.common;

import com.alibaba.fastjson.JSON;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.artifact.ToolArtifactSource;
import org.wwz.ai.domain.agent.runtime.artifact.WorkspaceRelativePath;
import org.wwz.ai.domain.agent.runtime.dto.File;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContentBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.ResourceLinkBlock;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolObservationFormatter;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolCancellationPolicy;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolTimeoutPolicy;
import org.wwz.ai.domain.agent.runtime.util.StringUtil;
import org.wwz.ai.domain.agent.image.model.ImageGenerationExecuteCommand;
import org.wwz.ai.domain.agent.image.model.ImageGenerationExecutionResult;
import org.wwz.ai.domain.agent.image.model.WorkspaceImageFile;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.ImageGenerationToolOutput;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.ToolFileRefMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.Base64;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 图片生成工具，负责把文生图 / 图生图请求转发到 cute-tool。
 */
@Slf4j
public class ImageGenerationTool implements BaseTool {

    private static final String DESCRIPTION = "本工具用于文生图和图生图，每次调用只生成 1 张图片。用户要求基于已有图片修改、换风格、扩图时应优先调用它；此时必须显式传 fileNames 指定参考图（工作区相对路径或 http(s) URL）。未传 fileNames 时按文生图处理，不会自动复用上传图片；maskFileNames 只能配合 fileNames 使用。必须传 fileName 指定输出图片的工作区相对路径（如 output/cat.png，可省略扩展名），工具会自动创建目录并把图片写入工作区。";
    private static final String PARAMS = """
            {"type":"object","properties":{"prompt":{"type":"string","description":"图片生成或编辑指令，需要明确主体、风格、构图、质感及修改要求。"},"fileNames":{"type":"array","items":{"type":"string"},"description":"图生图参考图片列表，可填工作区相对路径（如 cat.png、output/cat.png）或 http(s) URL；非空即图生图，不传则按文生图处理。"},"maskFileNames":{"type":"array","items":{"type":"string"},"description":"可选的涂抹参考图列表，与 fileNames 一一对应；只能配合 fileNames 使用。"},"size":{"type":"string","description":"输出尺寸，例如 1024x1024、1536x1024。"},"fileName":{"type":"string","description":"必填，输出图片的工作区相对路径（含文件名，如 output/cat.png 或 output/cat）；会自动创建目录并把图片写入工作区。不能使用绝对路径、.. 或 skills/。"}},"required":["prompt","fileName"]}
            """;

    private static final int DEFAULT_TIMEOUT_SECONDS = 900;
    private static final long WORKSPACE_WRITE_TIMEOUT_SECONDS = 60L;
    private static final long MAX_IMAGE_BYTES = 32L * 1024 * 1024;
    private static final Pattern INVALID_FILE_NAME_CHARS = Pattern.compile("[<>:\"|?*\\x00-\\x1F]");

    @Override
    public String getName() {
        return "image_generation";
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.mutating(ToolSideEffectScope.WORKSPACE, false, false, false).toBuilder()
                .timeout(ToolTimeoutPolicy.timed(900_000L, 900_000L, false))
                .cancellation(ToolCancellationPolicy.supported(
                        ToolCancellationPolicy.Cleanup.BEST_EFFORT, "图片生成已取消"))
                .build();
    }

    @Override
    public String getDescription() {
        return DESCRIPTION;
    }

    @Override
    public Map<String, Object> toParams() {
        return JSON.parseObject(PARAMS);
    }

    @Override
    @SuppressWarnings("unchecked")
    public Object execute(Object input, AgentContext context) {
        try {
            // 工具调用分为四个阶段：校验 prompt、解析当前会话中的输入图片引用、
            // 委托执行内核生成产物、再把同一批文件分别登记到 artifact 和 SSE 文件事件。
            // typed output 最后返回给模型/回放链路，三种输出必须使用同一执行结果。
            Map<String, Object> params = (Map<String, Object>) input;
            String prompt = StringUtils.trimToEmpty(valueAsString(params.get("prompt")));
            if (StringUtils.isBlank(prompt)) {
                return buildFailurePayload("image_generation 执行失败：prompt 不能为空。");
            }

            String requestedOutputPath = resolveRequestedOutputPath(params.get("fileName"));
            if (requestedOutputPath == null) {
                return buildFailurePayload("image_generation 执行失败：fileName 不能为空。");
            }
            List<String> fileNames = resolveImageReferences(toStringList(params.get("fileNames")), context);
            List<String> maskFileNames = resolveImageReferences(toStringList(params.get("maskFileNames")), context);
            if (!maskFileNames.isEmpty() && fileNames.isEmpty()) {
                return buildFailurePayload("image_generation 执行失败：maskFileNames 需要同时提供 fileNames。");
            }
            ToolArtifactSource artifactSource = context.requireCurrentToolArtifactSource(getName());
            ImageGenerationExecutionResult result = context.requireRuntimeDependencies().requireImageGenerationExecutionKernel().execute(ImageGenerationExecuteCommand.builder()
                    // 图片产物目录按 session 归档，和其他工具保持一致，便于会话内统一查看文件。
                    .requestId(context.fileScopeId())
                    .prompt(prompt)
                    .fileNames(fileNames)
                    .maskFileNames(maskFileNames)
                    .fileName(resolveOutputFileName(requestedOutputPath))
                    .fileDescription(resolveOutputDescription(params.get("fileDescription"), prompt))
                    .size(StringUtils.trimToNull(valueAsString(params.get("size"))))
                    .n(1)
                    .timeoutSeconds(DEFAULT_TIMEOUT_SECONDS)
                    .build());
            writeGeneratedImageToWorkspace(result, requestedOutputPath, context);
            appendGeneratedArtifacts(result, artifactSource, context);
            emitFileMessage(result, artifactSource, context);
            return buildSuccessPayload(result);
        } catch (Exception e) {
            // context 为 null 时 requireKernel 抛的是 IllegalStateException，catch 内不能再二次 NPE
            log.error("{} image_generation error, input={}",
                    context == null ? "unknown" : context.getRequestId(), input, e);
            return buildFailurePayload("image_generation 执行失败：" + e.getMessage());
        }
    }

    private void appendGeneratedArtifacts(ImageGenerationExecutionResult result, ToolArtifactSource artifactSource, AgentContext context) {
        // artifact registry 是 ledger 可追踪文件引用的入口；这里登记的是生成结果，
        // 不是模型原始 URL，后续历史回放和前端预览都依赖这一稳定引用。
        if (!hasFiles(result)) {
            return;
        }
        for (WorkspaceImageFile fileInfo : result.getFiles()) {
            File file = File.builder()
                    .fileName(fileInfo.getFileName())
                    .relativePath(fileInfo.getRelativePath())
                    .homePath(fileInfo.getRelativePath())
                    .fileSize(fileInfo.getFileSize() == null ? null : Math.toIntExact(fileInfo.getFileSize()))
                    .ossUrl(fileInfo.getOssUrl())
                    .domainUrl(fileInfo.getDomainUrl())
                    .description(result.getSummary())
                    .isInternalFile(false)
                    .build();
            context.registerGeneratedArtifact(artifactSource, file);
        }
    }

    private void emitFileMessage(ImageGenerationExecutionResult result, ToolArtifactSource artifactSource, AgentContext context) {
        // SSE 文件事件服务于当前轮即时展示，不能替代 artifact 持久化；因此即使
        // 前端事件发送失败，typed tool result 仍由 execute 的返回值负责闭环。
        if (!hasFiles(result)) {
            return;
        }
        Map<String, Object> resultMap = new HashMap<>();
        resultMap.put("command", "生成图片");
        resultMap.put("fileListOnly", true);
        resultMap.put("fileInfo", result.getFiles());
        if (artifactSource != null) {
            resultMap.put("toolCallId", artifactSource.getToolCallId());
            resultMap.put("toolName", artifactSource.getToolName());
        }
        String messageId = StringUtil.getUUID();
        String digitalEmployee = context.getToolCollection().getDigitalEmployee(getName());
        context.getPrinter().send(messageId, "file", resultMap, digitalEmployee, true);
    }

    /**
     * 把 Agent 给的图片引用归一为下游可直接消费的字符串，按输入形态分流两条路径。
     * <ul>
     *   <li>{@code http(s)://} 与 {@code data:}：原样透传，由下游 {@code loadImageReference}
     *       的对应分支处理——网络 URL 走 HTTP GET 下载后转 data URL。</li>
     *   <li>其余视为 Home 相对路径：经 Home API 分片读转 data URL，
     *       Java 不直读 Home 物理文件（第二批）。</li>
     * </ul>
     * 解析失败（文件不存在 / 路径越界 / 绝对路径）时保留原值，交由下游报出明确错误。
     */
    private List<String> resolveImageReferences(List<String> refs, AgentContext context) {
        if (refs == null || refs.isEmpty()) {
            return new ArrayList<>();
        }
        List<String> resolved = new ArrayList<>(refs.size());
        for (String ref : refs) {
            String value = StringUtils.trimToEmpty(ref);
            if (StringUtils.isBlank(value)) {
                continue;
            }
            if (looksLikeDirectUrl(value)) {
                resolved.add(value);
                continue;
            }
            String dataUrl = readWorkspaceImageAsDataUrl(context, value);
            resolved.add(StringUtils.isNotBlank(dataUrl) ? dataUrl : value);
        }
        return resolved;
    }

    /** 参考图分片大小：3 的倍数保证逐片 base64 拼接不产生中间填充。 */
    private static final long REFERENCE_READ_CHUNK_BYTES = 12L * 1024 * 1024;

    /**
     * 经 Home API 读参考图并转 data URL。路径口径与迁移前一致：
     * 相对 Home 根（如 {@code output/cat.png}，生成图 relativePath
     * 可直接回喂）；绝对路径、{@code ..} 越界一律返回 null，
     * Python 侧再做 Home 边界与符号链接校验。分片 offset 推进，
     * 单片不超过 Home read 上限；总量超生图上限显式放弃（返回
     * null 交下游报错），不把超大图整包塞进模型请求。
     */
    private String readWorkspaceImageAsDataUrl(AgentContext context, String relativePath) {
        try {
            if (context == null || context.getRuntimeDependencies() == null
                    || context.getRuntimeDependencies().getHomeFileClient() == null
                    || !context.getRuntimeDependencies().getHomeFileClient().isAvailable()
                    || StringUtils.isBlank(context.getUserId())
                    || StringUtils.isBlank(relativePath)) {
                return null;
            }
            String logical = relativePath.trim().replace('\\', '/');
            while (logical.startsWith("./")) {
                logical = logical.substring(2);
            }
            if (logical.startsWith("/") || logical.matches("^[A-Za-z]:.*")
                    || Arrays.asList(logical.split("/")).contains("..")) {
                return null;
            }
            var client = context.getRuntimeDependencies().getHomeFileClient();
            StringBuilder base64 = new StringBuilder();
            long offset = 0;
            while (true) {
                var read = client.read(context.getUserId(), logical, "",
                        org.wwz.ai.domain.agent.adapter.port.HomeFileClient.ReadOptions
                                .bytes(offset, REFERENCE_READ_CHUNK_BYTES));
                if (read == null || !read.exists()) {
                    return null;
                }
                if (read.size() != null && read.size() > MAX_IMAGE_BYTES) {
                    log.warn("reference image too large sessionId={} path={} size={}",
                            context.getSessionId(), relativePath, read.size());
                    return null;
                }
                if (StringUtils.isNotBlank(read.contentBase64())) {
                    base64.append(read.contentBase64());
                } else if (read.content() != null) {
                    base64.append(Base64.getEncoder().encodeToString(
                            read.content().getBytes(StandardCharsets.UTF_8)));
                }
                long bytesRead = read.bytesRead() == null ? 0L : read.bytesRead();
                offset += bytesRead;
                if (!read.truncated() || bytesRead == 0) {
                    break;
                }
                if (offset > MAX_IMAGE_BYTES) {
                    return null;
                }
            }
            if (base64.isEmpty()) {
                return null;
            }
            return "data:" + mimeTypeOf(logical) + ";base64," + base64;
        } catch (Exception e) {
            log.warn("read workspace image failed sessionId={} path={}",
                    context == null ? "unknown" : context.getSessionId(), relativePath, e);
            return null;
        }
    }

    /** 参考图 mime 按扩展名判定，未知回退 image/png（与迁移前 probe 失败口径一致）。 */
    private static String mimeTypeOf(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        if (lower.endsWith(".gif")) {
            return "image/gif";
        }
        if (lower.endsWith(".webp")) {
            return "image/webp";
        }
        if (lower.endsWith(".bmp")) {
            return "image/bmp";
        }
        if (lower.endsWith(".svg")) {
            return "image/svg+xml";
        }
        return "image/png";
    }

    private boolean looksLikeDirectUrl(String value) {
        String lower = value.toLowerCase(Locale.ROOT);
        return lower.startsWith("http://")
                || lower.startsWith("https://")
                || lower.startsWith("data:")
                || lower.contains("/preview/")
                || lower.contains("/download/");
    }

    private String resolveRequestedOutputPath(Object rawValue) {
        String raw = StringUtils.trimToEmpty(valueAsString(rawValue));
        if (StringUtils.isBlank(raw)) {
            return null;
        }
        if (raw.endsWith("/") || raw.endsWith("\\")) {
            throw new IllegalArgumentException("fileName 必须包含文件名，不能以路径分隔符结尾。");
        }
        String safe = WorkspaceRelativePath.sanitize(raw);
        if (StringUtils.isBlank(safe)) {
            throw new IllegalArgumentException("fileName 必须是合法的工作区相对路径，不能是绝对路径、盘符、.. 或包含非法字符。");
        }
        List<String> segments = new ArrayList<>();
        for (String segment : safe.split("/")) {
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if ("..".equals(segment)) {
                throw new IllegalArgumentException("fileName 必须是工作区内的相对路径，不能使用 ..。");
            }
            if (INVALID_FILE_NAME_CHARS.matcher(segment).find()
                    || segment.endsWith(".")
                    || segment.endsWith(" ")) {
                throw new IllegalArgumentException("fileName 包含非法文件名字符：" + raw);
            }
            segments.add(segment);
        }
        if (segments.isEmpty()) {
            throw new IllegalArgumentException("fileName 必须包含文件名。");
        }
        if ("skills".equalsIgnoreCase(segments.get(0))) {
            throw new IllegalArgumentException("fileName 不能写入 skills/ 虚拟技能目录，请使用普通工作区路径。");
        }
        return String.join("/", segments);
    }

    private String resolveOutputFileName(String requestedOutputPath) {
        int slash = requestedOutputPath.lastIndexOf('/');
        return slash >= 0 ? requestedOutputPath.substring(slash + 1) : requestedOutputPath;
    }

    /**
     * 生成图字节流式写 Home（第二批）：下载流直传 Python 登记落位
     * （边传哈希、原子落位、记账），Java 不写临时文件、不整图进内存。
     * 路径口径不变：fileName 相对 Home 根，relativePath 即 homePath；
     * 登记返回带票 previewUrl 覆盖展示 URL，历史按 relativePath 重签。
     * 无 Home 身份/服务、超上限、空内容一律显式报错，不降级本地写。
     */
    private void writeGeneratedImageToWorkspace(ImageGenerationExecutionResult result,
                                                String requestedOutputPath,
                                                AgentContext context) {
        WorkspaceImageFile generatedFile = firstGeneratedFile(result);
        if (generatedFile == null) {
            throw new IllegalStateException("图片生成未返回文件，无法写入工作区路径：" + requestedOutputPath);
        }
        if (context == null || StringUtils.isBlank(context.getUserId())) {
            throw new IllegalStateException("当前会话无 Home 身份，无法写入工作区 fileName：" + requestedOutputPath);
        }
        String resultFileName = requireResultFileName(generatedFile);
        int slash = requestedOutputPath.lastIndexOf('/');
        String relativePath = slash >= 0
                ? requestedOutputPath.substring(0, slash + 1) + resultFileName
                : resultFileName;
        String downloadUrl = StringUtil.firstNonBlank(
                generatedFile.getDownloadUrl(),
                generatedFile.getOssUrl(),
                generatedFile.getPreviewUrl(),
                generatedFile.getDomainUrl());
        if (StringUtils.isBlank(downloadUrl)) {
            throw new IllegalStateException("图片生成结果缺少可下载地址，无法写入工作区：" + relativePath);
        }
        ToolArtifactSource source = context.getCurrentToolArtifactSource();
        String captureId = (source == null
                ? StringUtils.defaultIfBlank(context.getSessionId(), "image")
                : StringUtils.defaultIfBlank(source.getToolCallId(), "image"))
                + ":" + relativePath;
        org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceFileRegistration
                .LocalFileRegistrationResult registration;
        try (InputStream content = context.requireRuntimeDependencies()
                .requireFileArtifactPort()
                .openStream(downloadUrl, WORKSPACE_WRITE_TIMEOUT_SECONDS, MAX_IMAGE_BYTES)) {
            registration = org.wwz.ai.domain.agent.runtime.tool.workspace
                    .WorkspaceFileRegistration.registerHomeStream(
                            context, relativePath, content, captureId,
                            MAX_IMAGE_BYTES, false, null);
        } catch (IOException e) {
            throw new IllegalStateException("下载生成图片失败，无法写入工作区："
                    + relativePath + "：" + e.getMessage(), e);
        }
        if (registration == null || !registration.isSuccess()) {
            throw new IllegalStateException("写入工作区图片失败：" + relativePath + "："
                    + (registration == null ? "登记无响应"
                    : StringUtils.defaultIfBlank(registration.getMessage(),
                            registration.getReason())));
        }
        generatedFile.setFileName(resultFileName);
        generatedFile.setRelativePath(registration.getRelativePath());
        generatedFile.setFileSize(registration.getFileSize());
        String previewUrl = registration.getResponse() == null
                ? null : registration.getResponse().getOssUrl();
        if (StringUtils.isNotBlank(previewUrl)) {
            generatedFile.setPreviewUrl(previewUrl);
            generatedFile.setDomainUrl(previewUrl);
            generatedFile.setOssUrl(previewUrl);
        }
    }

    private WorkspaceImageFile firstGeneratedFile(ImageGenerationExecutionResult result) {
        if (!hasFiles(result)) {
            return null;
        }
        for (WorkspaceImageFile file : result.getFiles()) {
            if (file != null) {
                return file;
            }
        }
        return null;
    }

    private String requireResultFileName(WorkspaceImageFile file) {
        String value = StringUtils.trimToEmpty(file.getFileName()).replace('\\', '/');
        int slash = value.lastIndexOf('/');
        if (slash >= 0) {
            value = value.substring(slash + 1);
        }
        if (StringUtils.isBlank(value)) {
            throw new IllegalStateException("图片生成结果缺少文件名，无法写入工作区");
        }
        return value;
    }

    private String resolveOutputDescription(Object rawValue, String prompt) {
        String description = StringUtils.trimToEmpty(valueAsString(rawValue));
        if (StringUtils.isNotBlank(description)) {
            return description;
        }
        return StringUtils.abbreviate(prompt, 80);
    }

    private List<String> toStringList(Object rawValue) {
        if (rawValue == null) {
            return new ArrayList<>();
        }
        if (rawValue instanceof List<?> rawList) {
            return rawList.stream()
                    .map(this::valueAsString)
                    .filter(StringUtils::isNotBlank)
                    .map(StringUtils::trim)
                    .collect(Collectors.toCollection(ArrayList::new));
        }
        String text = valueAsString(rawValue);
        if (StringUtils.isBlank(text)) {
            return new ArrayList<>();
        }
        return Arrays.stream(text.split("[,，]"))
                .map(StringUtils::trim)
                .filter(StringUtils::isNotBlank)
                .collect(Collectors.toCollection(ArrayList::new));
    }

    private String valueAsString(Object rawValue) {
        return rawValue == null ? null : String.valueOf(rawValue);
    }

    /**
     * 生图结果需要同时保留 prompt、摘要和图片文件引用，便于后续 replay 还原。
     */
    private ToolResultPayload buildSuccessPayload(ImageGenerationExecutionResult result) {
        // 返回结构同时保留摘要、生成参数和稳定文件引用：摘要给模型继续推理，
        // fileRefs/produced_files 给 ledger、replay 及后续步骤复用。
        String summary = normalizeSummary(result);
        ImageGenerationToolOutput structuredOutput = ImageGenerationToolOutput.builder()
                .prompt(result.getPrompt())
                .mode(result.getMode())
                .summary(summary)
                .size(result.getSize())
                .batchCount(result.getBatchCount())
                .sourceImageCount(result.getSourceImageCount())
                .maskImageCount(result.getMaskImageCount())
                .usedFallback(result.getUsedFallback())
                .fileRefs(ToolFileRefMapper.fromWorkspaceImageFiles(result.getFiles()))
                .build();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("tool", "image_generation");
        data.put("ok", Boolean.TRUE);
        data.put("summary", summary);
        data.put("prompt", result.getPrompt());
        data.put("mode", result.getMode());
        data.put("size", result.getSize());
        if (result.getBatchCount() != null) {
            data.put("batchCount", result.getBatchCount());
        }
        if (hasFiles(result)) {
            List<Map<String, Object>> produced = new ArrayList<>();
            for (WorkspaceImageFile file : result.getFiles()) {
                if (file == null) {
                    continue;
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("file_name", file.getFileName());
                if (StringUtils.isNotBlank(file.getRelativePath())) {
                    row.put("relative_path", file.getRelativePath());
                }
                row.put("mimeType", file.getMimeType());
                String url = StringUtil.firstNonBlank(
                        file.getPreviewUrl(), file.getDomainUrl(), file.getDownloadUrl(), file.getOssUrl());
                if (StringUtils.isNotBlank(url)) {
                    row.put("url", url);
                }
                produced.add(row);
            }
            data.put("produced_files", produced);
            boolean hasWorkspacePath = result.getFiles().stream()
                    .anyMatch(file -> file != null && StringUtils.isNotBlank(file.getRelativePath()));
            data.put("hint", hasWorkspacePath
                    ? "Use produced_files.relative_path (workspace path) with workspace_read or fileNames when the generated image is needed downstream."
                    : "Use produced_files.url when the generated image is needed downstream.");
        }
        ToolResultPayload payload = ToolResultPayload.fromData(data, structuredOutput);
        ModelContent base = ToolObservationFormatter.formatContent(getName(), data, false);
        List<ModelContentBlock> blocks = new ArrayList<>();
        if (base != null) {
            blocks.addAll(base.blocks());
        }
        if (hasFiles(result)) {
            for (WorkspaceImageFile file : result.getFiles()) {
                if (file == null) {
                    continue;
                }
                String url = StringUtil.firstNonBlank(
                        file.getPreviewUrl(), file.getDomainUrl(), file.getDownloadUrl(), file.getOssUrl());
                if (StringUtils.isNotBlank(url)) {
                    blocks.add(new ResourceLinkBlock(url, file.getFileName(), "Generated image"));
                }
            }
        }
        if (!blocks.isEmpty()) {
            payload.setModelContent(ModelContent.of(blocks));
        }
        return payload;
    }

    /**
     * 图片生成失败时返回最小 typed output，避免 rich tool 退化成纯字符串。
     */
    private ToolResultPayload buildFailurePayload(String message) {
        return ToolResultPayload.failure(
                message,
                message,
                ImageGenerationToolOutput.builder()
                        .summary(message)
                        .build(),
                message
        );
    }

    private String normalizeSummary(ImageGenerationExecutionResult result) {
        String summary = result == null ? null : StringUtils.trimToNull(result.getSummary());
        if (hasFiles(result)) {
            String fileNames = result.getFiles().stream()
                    .map(WorkspaceImageFile::getFileName)
                    .filter(StringUtils::isNotBlank)
                    .collect(Collectors.joining("、"));
            if (StringUtils.isBlank(summary)) {
                summary = "已生成图片文件：" + fileNames;
            }
        }
        return StringUtils.defaultIfBlank(summary, "image_generation 执行完成");
    }

    private boolean hasFiles(ImageGenerationExecutionResult result) {
        return result != null && result.getFiles() != null && !result.getFiles().isEmpty();
    }

    private Map<String, Object> buildStringParam(String description) {
        Map<String, Object> param = new HashMap<>();
        param.put("type", "string");
        param.put("description", description);
        return param;
    }

    private Map<String, Object> buildIntegerParam(String description) {
        Map<String, Object> param = new HashMap<>();
        param.put("type", "integer");
        param.put("description", description);
        return param;
    }

    private Map<String, Object> buildEnumParam(String description, List<String> enumValues) {
        Map<String, Object> param = buildStringParam(description);
        param.put("enum", enumValues);
        return param;
    }

    private Map<String, Object> buildStringArrayParam(String description) {
        Map<String, Object> param = new HashMap<>();
        param.put("type", "array");
        param.put("description", description);

        Map<String, Object> items = new HashMap<>();
        items.put("type", "string");
        param.put("items", items);
        return param;
    }

}
