package org.wwz.ai.domain.agent.runtime.tool.workspace;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.artifact.WorkspaceRelativePath;
import org.wwz.ai.domain.agent.runtime.command.AgentExecutionFile;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Composer 附件占位符协议：用户可见 token 校验与模型可见 asset token 展开。
 *
 * <p>正文中的 {@code [Image #1]}、{@code [File #2]}、{@code [Asset #3]} 是附件与文字
 * 位置关系的唯一事实源；展开后保留在原位置，不再额外生成平行附件清单。</p>
 */
public final class AssetPlaceholderExpander {

    public static final String KIND_IMAGE = "image";
    public static final String KIND_FILE = "file";

    private static final Pattern USER_PLACEHOLDER =
            Pattern.compile("\\[(Image|File|Asset) #([1-9][0-9]*)\\]");
    private static final String DEFAULT_MIME_TYPE = "application/octet-stream";
    private static final String DEFAULT_DISPLAY_NAME = "未命名文件";

    private AssetPlaceholderExpander() {
    }

    public static boolean hasPlaceholder(String text) {
        return StringUtils.isNotBlank(text) && USER_PLACEHOLDER.matcher(text).find();
    }

    public static String normalizeKind(String rawKind) {
        String normalized = StringUtils.trimToNull(rawKind);
        if (normalized == null) {
            return null;
        }
        String lower = normalized.toLowerCase(java.util.Locale.ROOT);
        if (KIND_IMAGE.equals(lower) || KIND_FILE.equals(lower)) {
            return lower;
        }
        return null;
    }

    /**
     * 在请求准入阶段校验协议结构，避免错误绑定进入 run 后才被发现。
     */
    public static void validateRequest(String query, List<AgentExecutionFile> files) {
        List<AgentExecutionFile> nonNullFiles = files == null
                ? List.of()
                : files.stream().filter(Objects::nonNull).toList();
        if (nonNullFiles.isEmpty()) {
            // 没有附件时，正文里的 [Image #1] 是在讨论协议写法，不是附件引用。
            // 旧实现无条件扫描正文，会把正常提问判成非法请求。
            return;
        }
        Map<Integer, AgentExecutionFile> filesBySlot = new LinkedHashMap<>();
        for (AgentExecutionFile file : nonNullFiles) {
            Integer slot = file.getSlot();
            if (slot == null || slot <= 0) {
                throw new IllegalArgumentException("附件缺少有效的 slot");
            }
            String kind = normalizeKind(file.getAssetKind());
            if (kind == null) {
                throw new IllegalArgumentException("附件 #" + slot + " 缺少有效类型");
            }
            if (!WorkspaceRelativePath.isSafe(file.getRelativePath())) {
                throw new IllegalArgumentException("附件 #" + slot + " 缺少合法的工作区路径");
            }
            if (filesBySlot.put(slot, file) != null) {
                throw new IllegalArgumentException("附件 slot 重复: #" + slot);
            }
        }

        Set<Integer> seenTokens = new HashSet<>();
        Matcher matcher = USER_PLACEHOLDER.matcher(StringUtils.defaultString(query));
        while (matcher.find()) {
            int slot = parseSlot(matcher.group(2));
            if (!seenTokens.add(slot)) {
                throw new IllegalArgumentException("正文占位符重复: #" + slot);
            }
            AgentExecutionFile file = filesBySlot.get(slot);
            if (file == null) {
                throw new IllegalArgumentException("正文引用的附件 #" + slot
                        + " 不存在；如果你只是在讨论协议写法，请用反引号包裹");
            }
            String expectedKind = tokenKind(matcher.group(1));
            if (expectedKind != null
                    && !expectedKind.equals(normalizeKind(file.getAssetKind()))) {
                throw new IllegalArgumentException("附件 #" + slot + " 类型与占位符不一致");
            }
        }
    }

    /**
     * 将用户正文中的占位符原位展开为模型可见 asset token。
     */
    public static String expand(String query,
                                List<MaterializedSessionFile> materializedFiles) {
        String userQuery = StringUtils.defaultString(query);
        if (!hasPlaceholder(userQuery)) {
            return userQuery;
        }
        Map<Integer, MaterializedSessionFile> filesBySlot = new LinkedHashMap<>();
        if (materializedFiles != null) {
            for (MaterializedSessionFile file : materializedFiles) {
                if (file == null || file.slot() == null) {
                    continue;
                }
                if (filesBySlot.put(file.slot(), file) != null) {
                    throw new IllegalArgumentException("物化结果 slot 重复: #" + file.slot());
                }
            }
        }
        if (filesBySlot.isEmpty()) {
            // 无附件时占位符只是正文：保持原样，不能因为“引用不存在”拒绝整条消息。
            return userQuery;
        }

        Matcher matcher = USER_PLACEHOLDER.matcher(userQuery);
        StringBuffer expanded = new StringBuffer(userQuery.length() + 64);
        Set<Integer> seenTokens = new HashSet<>();
        while (matcher.find()) {
            int slot = parseSlot(matcher.group(2));
            if (!seenTokens.add(slot)) {
                throw new IllegalArgumentException("正文占位符重复: #" + slot);
            }
            MaterializedSessionFile file = filesBySlot.get(slot);
            if (file == null) {
                throw new IllegalArgumentException("正文引用的附件 #" + slot
                        + " 不存在；如果你只是在讨论协议写法，请用反引号包裹");
            }
            String token = renderAssetToken(slot, file, matcher.group(1));
            matcher.appendReplacement(expanded, Matcher.quoteReplacement(token));
        }
        matcher.appendTail(expanded);
        return expanded.toString();
    }

    private static String renderAssetToken(int slot,
                                           MaterializedSessionFile file,
                                           String rawTokenKind) {
        String kind = normalizeKind(file.assetKind());
        if (kind == null) {
            kind = StringUtils.defaultString(file.mimeType()).toLowerCase(java.util.Locale.ROOT)
                    .startsWith("image/") ? KIND_IMAGE : KIND_FILE;
        }
        String expectedKind = tokenKind(rawTokenKind);
        if (expectedKind != null && !expectedKind.equals(kind)) {
            throw new IllegalArgumentException("附件 #" + slot + " 类型与占位符不一致");
        }
        if (file.status() != MaterializedSessionFile.Status.READY) {
            throw new IllegalArgumentException("附件 #" + slot + " 未成功放入工作区");
        }
        String relativePath = WorkspaceRelativePath.sanitize(file.relativePath());
        if (StringUtils.isBlank(relativePath)) {
            throw new IllegalArgumentException("附件 #" + slot + " 缺少合法的工作区路径");
        }
        String displayName = StringUtils.defaultIfBlank(
                file.displayName(), DEFAULT_DISPLAY_NAME).trim();
        String mimeType = StringUtils.defaultIfBlank(
                file.mimeType(), DEFAULT_MIME_TYPE).trim();
        long size = file.fileSize() == null ? 0L : file.fileSize();
        return "[asset:" + slot
                + " kind=" + kind
                + " name=\"" + escapeAttribute(displayName) + "\""
                + " path=\"" + escapeAttribute(relativePath) + "\""
                + " mime=\"" + escapeAttribute(mimeType) + "\""
                + " size=" + size + "]";
    }

    private static String tokenKind(String rawTokenKind) {
        if ("Image".equals(rawTokenKind)) {
            return KIND_IMAGE;
        }
        if ("File".equals(rawTokenKind)) {
            return KIND_FILE;
        }
        return null;
    }

    private static int parseSlot(String rawSlot) {
        try {
            int slot = Integer.parseInt(rawSlot);
            if (slot <= 0) {
                throw new NumberFormatException("slot must be positive");
            }
            return slot;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("附件占位符编号无效: #" + rawSlot);
        }
    }

    private static String escapeAttribute(String value) {
        return StringUtils.defaultString(value)
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\r", "\\r")
                .replace("\n", "\\n")
                .replace("\t", "\\t");
    }
}
