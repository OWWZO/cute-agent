package org.wwz.ai.domain.agent.runtime.tool.workspace;

import lombok.Builder;
import lombok.Value;

import java.nio.file.Path;
import java.text.Normalizer;

/**
 * 对齐 ZCode ReadFileStateEntry 的最小元数据。
 * {@code offset}/{@code limit} 是 range view；只有 token cap 截断才标记 partial view。
 */
@Value
@Builder(toBuilder = true)
public class WorkspaceFileReadState {

    String absolutePath;

    /** 读取时传入的 offset；null 表示未提供（语义为 1）。 */
    Long offset;

    /** 读取时传入的 limit；null 表示未提供。 */
    Long limit;

    /** 读取时的文件 mtime（毫秒）。 */
    long mtimeMs;

    long sizeBytes;

    /** mtime:<millis>:size:<bytes>。 */
    String revisionId;

    /** Home 文件 version（home_file 写入 seq）；本地路径读取为 null。write/edit 的 ifMatch 基线。 */
    Long fileVersion;

    /** 文件全文（或读取范围 normalized LF 文本）SHA-256。 */
    String contentHash;

    /** 文件原始字节 SHA-256（Python stat hash 同口径）；已读判定比 hash 用。 */
    String fileHash;

    boolean partialView;

    boolean truncatedByTokenCap;

    /** Read / Write / Edit。 */
    String sourceTool;

    /** 最近一次写入状态的时间（epoch millis）。 */
    long readAt;

    public String stateKey() {
        return key(absolutePath, offset, limit);
    }

    public static String key(String absolutePath, Long offset, Long limit) {
        return normalizeForComparison(absolutePath)
                + "\u0000"
                + (offset == null ? 1 : offset)
                + "\u0000"
                + (limit == null ? "" : String.valueOf(limit));
    }

    public static String pathKey(String absolutePath) {
        return normalizeForComparison(absolutePath);
    }

    public static String normalizeForComparison(String absolutePath) {
        if (absolutePath == null || absolutePath.isBlank()) {
            return "";
        }
        // 第三批：Home 已读登记 key 是逻辑身份 home:<owner>/<相对路径>，
        // 不是宿主路径，不能过 Path.of（Windows 上冒号非法）。
        if (absolutePath.startsWith("home:")) {
            return Normalizer.normalize(
                    absolutePath.replace('\\', '/').trim(), Normalizer.Form.NFC);
        }
        String normalized = Path.of(absolutePath).toAbsolutePath().normalize().toString();
        if (normalized.startsWith("\\\\?\\UNC\\")) {
            normalized = "\\\\" + normalized.substring("\\\\?\\UNC\\".length());
        } else if (normalized.startsWith("\\\\?\\") && normalized.length() >= 7
                && normalized.charAt(5) == ':') {
            normalized = normalized.substring(4);
        }
        if (normalized.length() >= 2 && normalized.charAt(1) == ':'
                && Character.isLetter(normalized.charAt(0))) {
            normalized = Character.toUpperCase(normalized.charAt(0)) + normalized.substring(1);
        }
        return Normalizer.normalize(normalized, Normalizer.Form.NFC);
    }
}
