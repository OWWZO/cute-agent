package org.wwz.ai.domain.agent.runtime.tool;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.llm.content.FileBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.ImageBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContentBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.TextBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.VideoBlock;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolResultBudgetPolicy;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContractRegistry;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * 单工具 observation 预算：超限把完整内容落到 Home，只回一个可续读的信封。
 * <p>
 * 对齐 zCode 的 {@code resultBudget} + {@code <persisted-output>}。落 Home
 * {@code .cute/observations} 而不是文件服务，是因为模型有 {@code workspace_read}，
 * 可以直接续读 —— 这才是“可执行的续读指令”。第二批起经 Home API 流式
 * 登记写入、list/delete 清旧，Java 不直写 Home 物理目录。
 * 落盘失败一律退回截断，绝不丢内容。
 */
@Slf4j
public final class ToolObservationBudget {

    /**
     * 默认上限：所有未单独登记的工具都走这个预算。
     * 对齐 zCode 的 {@code MAX_INLINE_OUTPUT_BYTES}（bash 30 KB）。
     */
    public static final int DEFAULT_CAP = 30_000;

    /** grep / glob / list 上限，对齐 zCode 的 MAX_GREP_MODEL_BYTES。 */
    public static final int GREP_GLOB_LIST_CAP = 20_000;

    /** read 上限：正文本身是模型要用的，比检索类宽松一些。 */
    public static final int READ_CAP = 30_000;

    /** 检索类上限：命中列表是候选集，不需要整段进上下文。 */
    public static final int SEARCH_CAP = 20_000;

    /** 信封里的预览字符数，对齐 zCode 的 PERSISTED_OUTPUT_PREVIEW_CHARS。 */
    static final int PREVIEW_CHARS = 2_000;

    private static final int MAX_MEDIA_BLOCKS = 8;
    private static final int MAX_MEDIA_BYTES = 10 * 1024 * 1024;
    private static final Set<String> ALLOWED_IMAGE_TYPES = Set.of(
            "image/png", "image/jpeg", "image/jpg", "image/gif", "image/webp");
    private static final Set<String> ALLOWED_VIDEO_TYPES = Set.of(
            "video/mp4", "video/webm", "video/quicktime");
    private static final Set<String> ALLOWED_FILE_TYPES = Set.of(
            "application/pdf",
            "text/plain",
            "text/markdown",
            "text/csv",
            "application/json",
            "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.ms-excel",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    private static final String OBSERVATION_DIR = ".cute/observations";

    /** 每次落盘最多保留的观测文件数：超出按修改时间删最旧的，避免长会话无界占用工作区。 */
    private static final int MAX_PERSISTED_FILES = 200;

    /** 批量工具并行执行时同一毫秒可能撞名，序号保证文件互不覆盖。 */
    private static final java.util.concurrent.atomic.AtomicLong PERSIST_SEQ =
            new java.util.concurrent.atomic.AtomicLong();

    private ToolObservationBudget() {
    }

    /**
     * 空工具名或工作区不可用时返回原文本（截断由 {@code maxObserve} 兜底）。
     */
    public static ModelContent apply(AgentContext context, String toolName, ModelContent content) {
        if (content == null) {
            return null;
        }
        ToolResultBudgetPolicy budget = context == null || toolName == null
                ? null
                : ToolContractRegistry.resolveResultBudget(toolName, context);
        ModelContent boundedMedia = boundMedia(content, budget);
        if (context == null || toolName == null) {
            return boundedMedia;
        }
        String observation = boundedMedia.text();
        if (budget == null) {
            return boundedMedia;
        }
        int cap = budget.getMaxModelBytes();
        // 按 UTF-8 字节判定：中文正文 3 字节/字符，用 length() 会让实际入模量翻三倍。
        if (utf8Length(observation) <= cap) {
            return boundedMedia;
        }
        boolean artifactEnabled = budget.isArtifactEnabled()
                && budget.getStrategy() == ToolResultBudgetPolicy.Strategy.ARTIFACT;
        String relative = artifactEnabled ? persist(context, toolName, observation) : null;
        if (relative == null) {
            return truncateTextBlocks(boundedMedia, cap);
        }
        int previewChars = Math.min(budget.getPreviewChars(), observation.length());
        return replaceTextWithEnvelope(
                boundedMedia,
                envelope(utf8Length(observation), relative, observation.substring(0, previewChars)));
    }

    private static ModelContent boundMedia(ModelContent content, ToolResultBudgetPolicy budget) {
        List<ModelContentBlock> blocks = new ArrayList<>(content.blocks().size());
        int binaryMediaCount = 0;
        long totalMediaBytes = 0;
        long mediaBudget = budget == null
                ? ToolResultBudgetPolicy.DEFAULT_MAX_MEDIA_BYTES
                : budget.getMaxMediaBytes();
        for (ModelContentBlock block : content.blocks()) {
            if (!isBinaryMedia(block)) {
                blocks.add(block);
                continue;
            }
            binaryMediaCount++;
            long bytes = mediaBytes(block);
            if (binaryMediaCount > MAX_MEDIA_BLOCKS) {
                blocks.add(new TextBlock(mediaOmitted(block, bytes,
                        "max " + MAX_MEDIA_BLOCKS + " media blocks")));
            } else if (bytes > MAX_MEDIA_BYTES) {
                blocks.add(new TextBlock(mediaOmitted(block, bytes,
                        "max " + MAX_MEDIA_BYTES + " bytes")));
            } else if (!isAllowedMediaType(block)) {
                blocks.add(new TextBlock(mediaOmitted(block, bytes,
                        "unsupported media type " + mediaTypeOf(block))));
            } else if (totalMediaBytes + bytes > mediaBudget) {
                // 单块都合规，但合计会撑爆请求体：只给文本占位，让模型知道有媒体但不会带入。
                blocks.add(new TextBlock(mediaOmitted(block, bytes,
                        "total media budget " + mediaBudget + " bytes")));
            } else {
                totalMediaBytes += bytes;
                blocks.add(block);
            }
        }
        return ModelContent.of(blocks);
    }

    private static boolean isBinaryMedia(ModelContentBlock block) {
        if (block instanceof ImageBlock || block instanceof VideoBlock) {
            return true;
        }
        return block instanceof FileBlock file && StringUtils.isNotBlank(file.getDataUrl());
    }

    private static boolean isAllowedMediaType(ModelContentBlock block) {
        String mediaType = normalizeMediaType(mediaTypeOf(block));
        if (block instanceof ImageBlock) {
            return ALLOWED_IMAGE_TYPES.contains(mediaType);
        }
        if (block instanceof VideoBlock) {
            return ALLOWED_VIDEO_TYPES.contains(mediaType);
        }
        if (block instanceof FileBlock) {
            return ALLOWED_FILE_TYPES.contains(mediaType);
        }
        return true;
    }

    private static String normalizeMediaType(String mediaType) {
        return StringUtils.defaultString(mediaType).trim().toLowerCase(java.util.Locale.ROOT);
    }

    private static String mediaTypeOf(ModelContentBlock block) {
        if (block instanceof ImageBlock image) {
            return image.getMediaType();
        }
        if (block instanceof VideoBlock video) {
            return video.getMediaType();
        }
        if (block instanceof FileBlock file) {
            return file.getMediaType();
        }
        return null;
    }

    private static ModelContent truncateTextBlocks(ModelContent content, int cap) {
        List<ModelContentBlock> blocks = new ArrayList<>(content.blocks().size());
        int remaining = cap;
        for (ModelContentBlock block : content.blocks()) {
            if (!(block instanceof TextBlock textBlock)) {
                blocks.add(block);
                continue;
            }
            String text = StringUtils.defaultString(textBlock.getText());
            if (remaining <= 0) {
                continue;
            }
            int bytes = utf8Length(text);
            if (bytes <= remaining) {
                blocks.add(new TextBlock(text));
                remaining -= bytes;
            } else {
                blocks.add(new TextBlock(truncateToUtf8Bytes(text, remaining)));
                remaining = 0;
            }
        }
        return ModelContent.of(blocks);
    }

    /** 按字节上限截断，且不切断多字节字符。 */
    public static String truncateToUtf8Bytes(String text, int maxBytes) {
        if (text == null || maxBytes <= 0) {
            return "";
        }
        if (utf8Length(text) <= maxBytes) {
            return text;
        }
        int noticeBytes = utf8Length(ToolObservationSerializer.TRUNCATION_NOTICE);
        int bodyBudget = Math.max(0, maxBytes - noticeBytes);
        int used = 0;
        int index = 0;
        while (index < text.length()) {
            int codePoint = text.codePointAt(index);
            int bytes = utf8Length(new String(Character.toChars(codePoint)));
            if (used + bytes > bodyBudget) {
                break;
            }
            used += bytes;
            index += Character.charCount(codePoint);
        }
        return text.substring(0, index) + ToolObservationSerializer.TRUNCATION_NOTICE;
    }

    public static int utf8Length(String text) {
        return text == null ? 0 : text.getBytes(StandardCharsets.UTF_8).length;
    }

    private static ModelContent replaceTextWithEnvelope(ModelContent content, String envelope) {
        List<ModelContentBlock> blocks = new ArrayList<>(content.blocks().size());
        boolean placed = false;
        for (ModelContentBlock block : content.blocks()) {
            if (block instanceof TextBlock) {
                if (!placed) {
                    blocks.add(new TextBlock(envelope));
                    placed = true;
                }
                continue;
            }
            blocks.add(block);
        }
        if (!placed) {
            blocks.add(0, new TextBlock(envelope));
        }
        return ModelContent.of(blocks);
    }

    private static long mediaBytes(ModelContentBlock block) {
        String dataUrl = null;
        if (block instanceof ImageBlock image) {
            dataUrl = image.getDataUrl();
        } else if (block instanceof VideoBlock video) {
            dataUrl = video.getDataUrl();
        } else if (block instanceof FileBlock file) {
            dataUrl = file.getDataUrl();
        }
        if (StringUtils.isBlank(dataUrl)) {
            return 0;
        }
        int comma = dataUrl.indexOf(',');
        int base64Length = comma >= 0 ? dataUrl.length() - comma - 1 : dataUrl.length();
        return Math.max(0, (base64Length * 3L) / 4L);
    }

    private static String mediaOmitted(ModelContentBlock block, long bytes, String reason) {
        String type = block instanceof ImageBlock ? "image"
                : block instanceof VideoBlock ? "video"
                : block instanceof FileBlock ? "file" : "media";
        String mediaType = mediaTypeOf(block);
        return "[" + type + " omitted: " + StringUtils.defaultIfBlank(mediaType, type)
                + (bytes > 0 ? ", " + bytes + " bytes" : "")
                + ", " + reason + "]";
    }

    /**
     * 观察内容流式写 Home {@code .cute/observations} 并返回 Home 相对
     * 路径（信封口径不变，模型拿它 workspace_read 续读）。无 Home
     * 身份/服务或登记失败返回 null，调用方退回截断不丢内容。
     * 内容已在内存（observation 本身），这里以字节流登记避免再拼
     * 临时文件；超 artifact 上限显式失败退截断。
     */
    private static String persist(AgentContext context, String toolName, String observation) {
        if (context.getRuntimeDependencies() == null
                || context.getRuntimeDependencies().getHomeFileClient() == null
                || !context.getRuntimeDependencies().getHomeFileClient().isAvailable()
                || StringUtils.isBlank(context.getUserId())) {
            return null;
        }
        String fileName = safeToolName(toolName) + "-" + System.currentTimeMillis()
                + "-" + PERSIST_SEQ.incrementAndGet() + ".txt";
        String homePath = OBSERVATION_DIR + "/" + fileName;
        try {
            byte[] bytes = observation.getBytes(StandardCharsets.UTF_8);
            var client = context.getRuntimeDependencies().getHomeFileClient();
            client.registerArtifactStream(context.getUserId(), homePath,
                    new ByteArrayInputStream(bytes),
                    "observation:" + fileName, context.getSessionId(),
                    org.wwz.ai.domain.agent.adapter.port.HomeFileClient.MAX_ARTIFACT_BYTES,
                    false);
            pruneOldObservations(context, homePath);
            return homePath;
        } catch (Exception e) {
            log.warn("persist oversized observation failed, tool={}", toolName, e);
            return null;
        }
    }

    /**
     * 工具名来自 MCP / Python / 外部工具注册，不可信：只保留安全字符集，
     * 去掉首尾的点与横线，避免 {@code ..} 或绝对路径参与文件名拼接。
     */
    static String safeToolName(String toolName) {
        String cleaned = toolName == null ? "" : toolName.trim().replaceAll("[^A-Za-z0-9._-]+", "-");
        cleaned = cleaned.replaceAll("^[.-]+|[.-]+$", "");
        if (cleaned.isBlank()) {
            return "tool";
        }
        return cleaned.length() <= 80 ? cleaned : cleaned.substring(0, 80);
    }

    /**
     * 保留最新的 {@link #MAX_PERSISTED_FILES} 个观测文件：经 Home API
     * list 按修改时间排序、delete 进回收站并记账，Java 不本地 list/删。
     * 清理失败不影响本次落盘（内容已落 Home、信封已可续读），仅记录日志。
     */
    private static void pruneOldObservations(AgentContext context, String keepHomePath) {
        try {
            var client = context.getRuntimeDependencies().getHomeFileClient();
            java.util.List<org.wwz.ai.domain.agent.adapter.port.HomeFileClient.Entry> all =
                    new ArrayList<>();
            String cursor = null;
            do {
                var listing = client.list(context.getUserId(), OBSERVATION_DIR, "",
                        cursor, MAX_PERSISTED_FILES + 100);
                if (listing == null || listing.entries() == null) {
                    return;
                }
                all.addAll(listing.entries());
                cursor = listing.nextCursor();
            } while (StringUtils.isNotBlank(cursor));
            java.util.List<org.wwz.ai.domain.agent.adapter.port.HomeFileClient.Entry> files =
                    all.stream()
                            .filter(entry -> !entry.isDir())
                            .sorted(Comparator.comparingLong(
                                    entry -> entry.mtimeMs() == null
                                            ? Long.MAX_VALUE : entry.mtimeMs()))
                            .collect(java.util.stream.Collectors.toList());
            int excess = files.size() - MAX_PERSISTED_FILES;
            for (int i = 0; i < excess; i++) {
                String candidate = files.get(i).path();
                if (candidate != null && !candidate.equals(keepHomePath)) {
                    client.delete(context.getUserId(), candidate, context.getSessionId());
                }
            }
        } catch (Exception e) {
            log.warn("prune persisted observations failed", e);
        }
    }

    private static String envelope(int bytes, String path, String preview) {
        return "<persisted-output>\n"
                + "Output too large (" + (bytes / 1024) + " KB). Full output saved to: " + path + "\n\n"
                + "Read it with workspace_read({ file_path: \"" + path + "\" }).\n"
                + "exec_command/E2B cannot see .cute/ because the sandbox sync skips dot-directories.\n\n"
                + "Preview (first 2 KB):\n"
                + preview + "\n"
                + "</persisted-output>";
    }

}
