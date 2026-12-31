package org.wwz.ai.domain.agent.memory.file;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 记忆文件层路径约定（spec 034 第 4 批）：Home 根相对路径为唯一口径。
 * <ul>
 *   <li>{@code MEMORY.md}：核心层，常驻注入，上限 {@link #CORE_CHAR_LIMIT} 字符</li>
 *   <li>{@code memory/topics/*.md}：主题细节</li>
 *   <li>{@code memory/people/*.md} / {@code memory/groups/*.md}：人物与群组页</li>
 *   <li>{@code memory/YYYY-MM-DD.md}：每日蒸馏笔记</li>
 *   <li>{@code memory/side-chats/<chat>/**}：侧聊天独立记忆，与主记忆隔离</li>
 * </ul>
 * 白名单校验在此单点收敛：memory_get / HTTP / 投影器共用，路径穿越一律拒绝。
 */
public final class MemoryPaths {

    public static final String CORE_PATH = "MEMORY.md";
    public static final String MEMORY_DIR = "memory";
    public static final String TOPICS_DIR = "memory/topics";
    public static final String PEOPLE_DIR = "memory/people";
    public static final String GROUPS_DIR = "memory/groups";
    public static final String SIDE_CHATS_DIR = "memory/side-chats";
    public static final String IMPORTED_CURATED_PATH = "memory/topics/imported-curated.md";

    /** 核心层字符上限；超限细节下沉主题文件，核心只留结论与指针。 */
    public static final int CORE_CHAR_LIMIT = 40_000;

    private static final Pattern DAILY_NOTE = Pattern.compile("memory/\\d{4}-\\d{2}-\\d{2}\\.md");
    private static final Pattern SAFE_SEGMENT = Pattern.compile("[A-Za-z0-9_\\-\\u4e00-\\u9fff.]+");

    private MemoryPaths() {
    }

    /**
     * 归一并校验记忆路径；合法返回 Home 相对 POSIX 路径，非法返回 null。
     * 拒绝：绝对路径、盘符、{@code ..} 穿越、反斜杠、空段、非 .md 文件、
     * 白名单目录之外的 memory 子路径。
     */
    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String path = raw.trim().replace('\\', '/');
        while (path.startsWith("./")) {
            path = path.substring(2);
        }
        if (path.isEmpty() || path.startsWith("/") || path.matches("^[A-Za-z]:.*")
                || path.contains("//") || !path.toLowerCase(Locale.ROOT).endsWith(".md")) {
            return null;
        }
        String[] segments = path.split("/");
        for (String segment : segments) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)
                    || !SAFE_SEGMENT.matcher(segment).matches()) {
                return null;
            }
        }
        if (CORE_PATH.equals(path)) {
            return path;
        }
        if (!path.startsWith(MEMORY_DIR + "/")) {
            return null;
        }
        if (DAILY_NOTE.matcher(path).matches()) {
            return path;
        }
        // memory/<dir>/... 只允许 topics/people/groups/side-chats 四个目录
        if (segments.length >= 3) {
            String dir = segments[1];
            if ("topics".equals(dir) || "people".equals(dir) || "groups".equals(dir)
                    || "side-chats".equals(dir)) {
                return path;
            }
        }
        return null;
    }

    public static boolean isMemoryPath(String raw) {
        return normalize(raw) != null;
    }

    public static boolean isCorePath(String path) {
        return CORE_PATH.equals(normalize(path));
    }

    public static boolean isDailyNote(String path) {
        String normalized = normalize(path);
        return normalized != null && DAILY_NOTE.matcher(normalized).matches();
    }

    /** tier：核心层 core，其余 detail。 */
    public static String tierOf(String path) {
        return isCorePath(path) ? "core" : "detail";
    }

    /** 每日笔记路径（Asia/Shanghai 日期由调用方传入）。 */
    public static String dailyNotePath(java.time.LocalDate date) {
        return MEMORY_DIR + "/" + date + ".md";
    }
}
