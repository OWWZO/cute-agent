package org.wwz.ai.domain.agent.runtime.llm;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.apache.commons.lang3.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 工具参数预览脱敏、窗口截断与流式计数。
 *
 * <p>只用于实时预览，不改变实际执行参数。无法解析的半截 JSON 也会先按键名脱敏，
 * 再按长度截断，避免预览成为新的敏感信息泄漏面。</p>
 *
 * <p>窗口口径（第 2 批定死）：预览文本总长不超过 {@link #DEFAULT_MAX_LENGTH}
 * （4096）字符；超长时保留头部 {@link #HEAD_LENGTH}（1024）字符与尾部
 * {@code 4096 - 1024 - 标记长} 字符，中间以 {@link #TRUNCATED} 连接。
 * 头部保住 path 等前置字段与正文开头，尾部让大文件生成过程始终看得见最新内容；
 * 旧口径只截头部，超过 4096 后预览文本与去重指纹一起冻结。</p>
 *
 * <p>计数口径：{@code argumentsLength} 是未截断的原始参数长度；
 * {@code bodyLength}/{@code bodyLineCount} 是按工具正文字段（与前端
 * {@code toolStreamPreview} 同一套候选键）解码出的正文长度与行数。
 * 三者都不依赖窗口文本，增量通道（appendText）下可原样复用做校验与计数。</p>
 */
public final class ToolArgumentPreviewSanitizer {

    public static final int DEFAULT_MAX_LENGTH = 4096;
    /** 头+尾窗口的头部长度；尾部长度 = 上限 - 头部 - {@link #TRUNCATED} 标记长。 */
    public static final int HEAD_LENGTH = 1024;
    public static final String REDACTED = "[REDACTED]";
    public static final String TRUNCATED = "...[truncated]";

    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "password", "passwd", "token", "secret", "apikey", "api_key",
            "authorization", "cookie", "credential", "privatekey", "private_key",
            "access_token", "refresh_token", "session_token"
    );


    private static final Pattern SECRET_LIKE_TEXT = Pattern.compile(
            // 左边界避免把 task-management / disk-usage 这类普通单词误判成 key。
            "(?i)((?<![A-Za-z0-9])sk-[A-Za-z0-9_-]{8,}|Bearer\\s+[A-Za-z0-9._-]{8,})");

    /**
     * 尾部半截密钥形态：s/sk/sk-abc、b/be/.../Bearer abc 还没长到
     * 脱敏阈值，先扣住不发；等它长成密钥被整段脱敏、或被后续字符
     * 证明只是普通词，再随下一片段发出。敏感 JSON 值不需要扣：
     * 值一开口就整段换成 REDACTED，值本身从不进入脱敏文本，
     * 跨片段切分也不会漏。
     */
    private static final Pattern PARTIAL_SECRET_TAIL = Pattern.compile(
            "(?i)(?:(?<![A-Za-z0-9])s(?:k(?:-[A-Za-z0-9_-]*)?)?"
                    + "|(?<![A-Za-z])b(?:e(?:a(?:r(?:e(?:r(?:\\s+[A-Za-z0-9._-]*)?)?)?)?)?)?)$");

    /** 脱敏全文扣掉尾部半截密钥后的稳定前缀。 */
    static String stablePrefix(String sanitized) {
        if (sanitized == null) {
            return null;
        }
        java.util.regex.Matcher tail = PARTIAL_SECRET_TAIL.matcher(sanitized);
        return tail.find() ? sanitized.substring(0, tail.start()) : sanitized;
    }

    /** 工具别名归一化，与前端 {@code normalizeToolName} 的入参流相关子集保持一致。 */
    private static final Map<String, String> TOOL_ALIASES = Map.ofEntries(
            Map.entry("write_file", "write"),
            Map.entry("workspace_write", "write"),
            Map.entry("edit_file", "edit"),
            Map.entry("file_edit", "edit"),
            Map.entry("workspace_edit", "edit"),
            Map.entry("multiedit", "multi_edit"),
            Map.entry("multiedits", "multi_edit"),
            Map.entry("shell", "bash"),
            Map.entry("run", "bash"),
            Map.entry("exec", "bash"),
            Map.entry("execute", "bash"),
            Map.entry("execute_command", "bash"),
            Map.entry("code_interpreter", "bash"),
            Map.entry("agent", "task"),
            Map.entry("subagent", "task"),
            Map.entry("agent_dispatch", "task"),
            Map.entry("web_search", "search"),
            Map.entry("internal_search", "search"),
            Map.entry("fetch", "web_fetch"),
            Map.entry("url_fetch", "web_fetch"),
            Map.entry("urlfetch", "web_fetch"));

    /** 正文字段候选键，与前端 {@code BODY_KEYS_BY_TOOL} 保持一致。 */
    private static final Map<String, List<String>> BODY_KEYS_BY_TOOL = Map.ofEntries(
            Map.entry("write", List.of("content", "contents", "text", "body", "code", "html", "markdown")),
            Map.entry("edit", List.of("new_string", "newString", "replacement", "content", "text")),
            Map.entry("multi_edit", List.of("new_string", "newString", "replacement", "content", "text")),
            Map.entry("exec_command", List.of("command", "cmd", "script")),
            Map.entry("write_stdin", List.of("chars")),
            Map.entry("code_execution", List.of("source", "workspaceFile", "workspace_file")),
            Map.entry("code_mode", List.of("source", "workspaceFile", "workspace_file")),
            Map.entry("bash", List.of("command", "cmd", "script", "code", "source")),
            Map.entry("code_execute", List.of("code", "script", "command", "source")),
            Map.entry("search", List.of("query", "q", "pattern", "regex")),
            Map.entry("grep", List.of("pattern", "query", "regex", "q")),
            Map.entry("web_fetch", List.of("url", "uri")),
            Map.entry("task", List.of("prompt", "description", "title", "query")),
            Map.entry("todo", List.of("description", "title", "prompt")));

    private static final List<String> DEFAULT_BODY_KEYS = List.of(
            "content", "code", "text", "body", "command", "new_string", "newString",
            "html", "markdown", "prompt", "query", "script", "source");

    private ToolArgumentPreviewSanitizer() {
    }

    /**
     * 一帧工具入参预览：窗口文本 + 未截断计数。
     *
     * @param text            脱敏后的头+尾窗口文本，长度不超过上限
     * @param truncated       原始参数是否超过窗口（前端据此明示截断）
     * @param argumentsLength 未截断的原始参数长度
     * @param bodyLength      已解码正文长度（抽不到正文为 0）
     * @param bodyLineCount   已解码正文行数（末尾换行不虚报新行，抽不到为 0）
     */
    public record Preview(String text,
                          boolean truncated,
                          int argumentsLength,
                          int bodyLength,
                          int bodyLineCount,
                          String stableText) {
    }

    public static String sanitize(String rawArguments) {
        return sanitize(rawArguments, DEFAULT_MAX_LENGTH);
    }

    public static String sanitize(String rawArguments, int maxLength) {
        return preview(null, rawArguments, maxLength).text();
    }

    public static Preview preview(String toolName, String rawArguments) {
        return preview(toolName, rawArguments, DEFAULT_MAX_LENGTH);
    }

    public static Preview preview(String toolName, String rawArguments, int maxLength) {
        if (rawArguments == null) {
            return new Preview(null, false, 0, 0, 0, null);
        }
        int limit = maxLength <= 0 ? DEFAULT_MAX_LENGTH : maxLength;
        String sanitized = sanitizeParsedJson(rawArguments);
        if (sanitized == null) {
            sanitized = redactSensitiveJsonValues(rawArguments);
        }
        if (sanitized != null) {
            sanitized = SECRET_LIKE_TEXT.matcher(sanitized).replaceAll(REDACTED);
        }
        boolean truncated = sanitized != null && sanitized.length() > limit;
        String body = toolName == null ? "" : extractBody(toolName, rawArguments);
        return new Preview(
                window(sanitized, limit),
                truncated,
                rawArguments.length(),
                body.length(),
                countBodyLines(body),
                stablePrefix(sanitized));
    }

    public static Map<String, Object> sanitizeMap(Map<String, Object> value) {
        if (value == null) {
            return null;
        }
        Object sanitized = sanitizeValue(value);
        if (!(sanitized instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((key, item) -> result.put(String.valueOf(key), item));
        return result;
    }

    public static Object sanitizeValue(Object value) {
        return sanitizeValue(value, true);
    }

    private static Object sanitizeValue(Object value, boolean truncateStrings) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> target = new LinkedHashMap<>();
            map.forEach((key, item) -> {
                String name = String.valueOf(key);
                target.put(name, isSensitiveKey(name)
                        ? REDACTED
                        : sanitizeValue(item, truncateStrings));
            });
            return target;
        }
        if (value instanceof List<?> list) {
            return list.stream()
                    .map(item -> sanitizeValue(item, truncateStrings))
                    .toList();
        }
        if (value instanceof String text) {
            // 键名不敏感不代表值安全：note/header 这类键里同样可能直接放密钥。
            String redacted = SECRET_LIKE_TEXT.matcher(text).replaceAll(REDACTED);
            return truncateStrings ? truncateHead(redacted, DEFAULT_MAX_LENGTH) : redacted;
        }
        return value;
    }

    /**
     * 半截 JSON 的敏感值脱敏（手工扫描，不用正则：长值会让
     * {@code (?:\\.|[^"\\])*} 这类交替组在 Java 正则引擎里栈溢出）。
     *
     * <p>已闭合与未闭合（流式生成到一半）的值都整段换成 {@link #REDACTED}：
     * 尾部窗口会把最新内容带到前端，未闭合的密钥尾巴、以及键落在被省略
     * 中间段的超长值，都不能在窗口里剩下片段。键名引号前是反斜杠的是
     * 正文里转义过的示例代码，不误伤。</p>
     */
    private static String redactSensitiveJsonValues(String raw) {
        StringBuilder out = null;
        int copied = 0;
        int cursor = 0;
        while (cursor < raw.length()) {
            int keyStart = raw.indexOf('"', cursor);
            if (keyStart < 0) {
                break;
            }
            cursor = keyStart + 1;
            if (keyStart > 0 && raw.charAt(keyStart - 1) == '\\') {
                continue;
            }
            int keyEnd = -1;
            for (int i = keyStart + 1; i < raw.length(); i++) {
                char current = raw.charAt(i);
                if (current == '\\') {
                    i++;
                } else if (current == '"') {
                    keyEnd = i;
                    break;
                }
            }
            if (keyEnd < 0) {
                break;
            }
            // 键名先解转义再判敏感，与完整 JSON 解析路径同一口径：
            // myPassword / pass\u0077ord 这类未闭合时也不能漏值。
            String key = decodeJsonString(raw, keyStart + 1);
            if (!isSensitiveKey(key)) {
                continue;
            }
            int valueQuote = skipColonAndWhitespace(raw, keyEnd + 1);
            if (valueQuote < 0) {
                continue;
            }
            int valueEnd = valueQuote + 1;
            while (valueEnd < raw.length()) {
                char current = raw.charAt(valueEnd);
                if (current == '\\') {
                    valueEnd += 2;
                    continue;
                }
                if (current == '"') {
                    break;
                }
                valueEnd++;
            }
            if (out == null) {
                out = new StringBuilder(raw.length());
            }
            out.append(raw, copied, valueQuote + 1).append(REDACTED);
            copied = Math.min(valueEnd, raw.length());
            cursor = copied;
        }
        if (out == null) {
            return raw;
        }
        out.append(raw, copied, raw.length());
        return out.toString();
    }

    /** @return {@code : "..."} 中值开引号的下标，不是字符串值时返回 -1。 */
    private static int skipColonAndWhitespace(String raw, int from) {
        int cursor = from;
        while (cursor < raw.length() && Character.isWhitespace(raw.charAt(cursor))) {
            cursor++;
        }
        if (cursor >= raw.length() || raw.charAt(cursor) != ':') {
            return -1;
        }
        cursor++;
        while (cursor < raw.length() && Character.isWhitespace(raw.charAt(cursor))) {
            cursor++;
        }
        return cursor < raw.length() && raw.charAt(cursor) == '"' ? cursor : -1;
    }

    private static String sanitizeParsedJson(String rawArguments) {
        if (StringUtils.isBlank(rawArguments)) {
            return rawArguments;
        }
        try {
            Object parsed = JSON.parse(rawArguments);
            // 预览路径不预截字符串值：先截头再开窗，尾部窗口只剩截断处的内容，
            // 看不到参数真正的尾巴。总长由后面的头+尾窗口统一收口。
            return JSON.toJSONString(sanitizeValue(parsed, false));
        } catch (Exception ignored) {
            return null;
        }
    }

    private static boolean isSensitiveKey(String key) {
        if (key == null) {
            return false;
        }
        String normalized = key.replaceAll("[^A-Za-z0-9]", "").toLowerCase(Locale.ROOT);
        return SENSITIVE_KEYS.stream()
                .map(candidate -> candidate.replaceAll("[^A-Za-z0-9]", ""))
                .anyMatch(normalized::contains);
    }

    /** 头+尾窗口：总长不超过 {@code maxLength}，尾部随生成持续滑动。 */
    private static String window(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        int head = Math.min(HEAD_LENGTH, maxLength / 4);
        int tail = Math.max(0, maxLength - head - TRUNCATED.length());
        return value.substring(0, head) + TRUNCATED
                + value.substring(value.length() - tail);
    }

    /** 结构化 input 的字符串值仍只截头部：它要被当完整值解析，拼尾巴只会更坏。 */
    private static String truncateHead(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        int keep = Math.max(0, maxLength - TRUNCATED.length());
        return value.substring(0, keep) + TRUNCATED;
    }

    /**
     * 从累计参数里抽已解码正文（计数用，不上网）。
     * 完整 JSON 直接取字段；半截 JSON 按前端同款扫描解码转义。
     */
    private static String extractBody(String toolName, String rawArguments) {
        String normalized = toolName.trim().toLowerCase(Locale.ROOT).replaceAll("[\\s-]+", "_");
        String key = TOOL_ALIASES.getOrDefault(normalized, normalized);
        List<String> keys = BODY_KEYS_BY_TOOL.getOrDefault(key, DEFAULT_BODY_KEYS);
        try {
            Object parsed = JSON.parse(rawArguments);
            if (parsed instanceof JSONObject object) {
                for (String candidate : keys) {
                    Object value = object.get(candidate);
                    if (value instanceof String text && !text.isEmpty()) {
                        return text;
                    }
                }
            }
        } catch (Exception ignored) {
            // 半截 JSON 走下面的文本扫描。
        }
        for (String candidate : keys) {
            String scanned = scanStringField(candidate, rawArguments);
            if (!scanned.isEmpty()) {
                return scanned;
            }
        }
        return "";
    }

    /** 扫描 {@code "key": "..."} 的字符串值并解码转义；值未闭合时取到文本末尾。 */
    private static String scanStringField(String key, String source) {
        String needle = "\"" + key + "\"";
        int from = 0;
        while (true) {
            int keyIndex = source.indexOf(needle, from);
            if (keyIndex < 0) {
                return "";
            }
            from = keyIndex + needle.length();
            // 正文里转义过的 \"key\" 不是字段名，跳过继续找真正的键。
            if (keyIndex > 0 && source.charAt(keyIndex - 1) == '\\') {
                continue;
            }
            int cursor = from;
            while (cursor < source.length() && Character.isWhitespace(source.charAt(cursor))) {
                cursor++;
            }
            if (cursor >= source.length() || source.charAt(cursor) != ':') {
                continue;
            }
            cursor++;
            while (cursor < source.length() && Character.isWhitespace(source.charAt(cursor))) {
                cursor++;
            }
            if (cursor >= source.length() || source.charAt(cursor) != '"') {
                continue;
            }
            return decodeJsonString(source, cursor + 1);
        }
    }

    private static String decodeJsonString(String source, int start) {
        StringBuilder out = new StringBuilder();
        for (int i = start; i < source.length(); i++) {
            char current = source.charAt(i);
            if (current == '"') {
                break;
            }
            if (current != '\\' || i + 1 >= source.length()) {
                if (current != '\\') {
                    out.append(current);
                }
                continue;
            }
            char next = source.charAt(++i);
            switch (next) {
                case 'n' -> out.append('\n');
                case 't' -> out.append('\t');
                case 'r' -> out.append('\r');
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 'u' -> {
                    if (i + 4 < source.length()) {
                        String hex = source.substring(i + 1, i + 5);
                        try {
                            out.append((char) Integer.parseInt(hex, 16));
                            i += 4;
                        } catch (NumberFormatException ignored) {
                            out.append(next);
                        }
                    } else {
                        out.append(next);
                    }
                }
                default -> out.append(next);
            }
        }
        return out.toString();
    }

    /** 与前端 {@code countToolStreamBodyLines} 同口径：末尾换行不虚报新的一行。 */
    private static int countBodyLines(String body) {
        if (body.isEmpty()) {
            return 0;
        }
        String normalized = body.replace("\r\n", "\n").replace('\r', '\n');
        int lines = 1;
        for (int i = 0; i < normalized.length(); i++) {
            if (normalized.charAt(i) == '\n') {
                lines++;
            }
        }
        return normalized.endsWith("\n") ? lines - 1 : lines;
    }
}
