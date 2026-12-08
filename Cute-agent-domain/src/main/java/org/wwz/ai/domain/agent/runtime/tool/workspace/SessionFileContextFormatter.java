package org.wwz.ai.domain.agent.runtime.tool.workspace;

import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 将附件物化结果格式化为仅模型可见的附件清单。
 *
 * <p>清单只描述上传事实，不包含工具选择、读取建议或行为指导。</p>
 */
public final class SessionFileContextFormatter {

    private static final int MAX_DISPLAY_NAME_CHARS = 120;
    private static final int MAX_LISTED_FILES = 20;

    private SessionFileContextFormatter() {
    }

    public static String format(List<MaterializedSessionFile> files) {
        if (files == null || files.isEmpty()) {
            return null;
        }
        List<MaterializedSessionFile> nonNull = files.stream()
                .filter(Objects::nonNull)
                .toList();
        if (nonNull.isEmpty()) {
            return null;
        }

        StringBuilder text = new StringBuilder(256);
        text.append("<system-reminder>\n")
                .append("本轮用户随消息上传了 ").append(nonNull.size())
                .append(" 个文件，系统已尝试放入会话工作区。\n")
                .append("以下只是附件清单，不代表内容已经被读取：\n");

        int listed = Math.min(nonNull.size(), MAX_LISTED_FILES);
        for (int i = 0; i < listed; i++) {
            appendFileLine(text, nonNull.get(i));
        }
        if (nonNull.size() > MAX_LISTED_FILES) {
            text.append("- 另有 ").append(nonNull.size() - MAX_LISTED_FILES)
                    .append(" 个文件未列出\n");
        }
        if (text.charAt(text.length() - 1) != '\n') {
            text.append('\n');
        }
        text.append("</system-reminder>");
        return text.toString();
    }

    private static void appendFileLine(StringBuilder text, MaterializedSessionFile file) {
        text.append("\n- ")
                .append(escapeXml(normalizeDisplayName(file.displayName())))
                .append(" → ");
        if (file.status() == MaterializedSessionFile.Status.READY) {
            text.append("工作区路径 `")
                    .append(escapeXml(normalizeSingleLine(file.relativePath(), "")))
                    .append("`");
            appendReadyFacts(text, file);
            return;
        }
        text.append("未成功放入工作区（")
                .append(failureLabel(file.status()))
                .append("）");
    }

    private static void appendReadyFacts(StringBuilder text, MaterializedSessionFile file) {
        List<String> facts = new ArrayList<>(3);
        String mimeType = StringUtils.trimToNull(file.mimeType());
        if (mimeType != null) {
            facts.add(escapeXml(normalizeSingleLine(mimeType, "")));
        }
        if (file.fileSize() != null && file.fileSize() > 0) {
            facts.add(formatSize(file.fileSize()));
        }
        facts.add("可读取");
        text.append("（").append(String.join("，", facts)).append("）");
    }

    private static String normalizeDisplayName(String displayName) {
        String normalized = normalizeSingleLine(displayName, "未命名文件");
        if (normalized.length() <= MAX_DISPLAY_NAME_CHARS) {
            return normalized;
        }
        return normalized.substring(0, MAX_DISPLAY_NAME_CHARS - 1) + "…";
    }

    private static String normalizeSingleLine(String value, String fallback) {
        return StringUtils.defaultIfBlank(value, fallback)
                .replaceAll("[\\r\\n\\t]+", " ")
                .trim();
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double value = bytes;
        String unit = "B";
        if (value >= 1024 * 1024) {
            value /= 1024 * 1024;
            unit = "MB";
        } else if (value >= 1024) {
            value /= 1024;
            unit = "KB";
        }
        String number = String.format(Locale.ROOT, "%.1f", value);
        if (number.endsWith(".0")) {
            number = number.substring(0, number.length() - 2);
        }
        return number + " " + unit;
    }

    private static String failureLabel(MaterializedSessionFile.Status status) {
        if (status == null) {
            return "物化失败";
        }
        return switch (status) {
            case NO_SOURCE_URL -> "缺少下载地址";
            case DOWNLOAD_FAILED -> "下载失败";
            case EMPTY_CONTENT -> "文件内容为空";
            case OVERSIZED -> "文件超过大小上限";
            case INVALID_PATH -> "文件路径不合法";
            case DUPLICATE_PATH -> "工作区路径重复";
            case WRITE_FAILED -> "写入工作区失败";
            case WORKSPACE_UNAVAILABLE -> "工作区不可用";
            case READY -> "可读取";
        };
    }

    private static String escapeXml(String value) {
        return StringUtils.defaultString(value)
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
    }
}
