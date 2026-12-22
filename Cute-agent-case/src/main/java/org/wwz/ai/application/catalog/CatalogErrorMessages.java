package org.wwz.ai.application.catalog;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 目录配置（模型 / API）失败原因的人话化 + 脱敏。
 *
 * <p>此前各 catch 只回固定文案「未知失败」，用户在模型页保存失败时
 * 无从判断是重名、缺迁移还是数据库没起。这里透传根因，但严格脱敏：
 * 剥 SQL 原文、MyBatis 报错骨架、堆栈行与凭据形态（api_key / password /
 * token / Bearer / sk- 密钥 / 带账号密码的 URL），常见数据库错误直接
 * 映射成人话；实在剥不干净就只回动作 + 「查看后端日志」，绝不把
 * 原始异常消息整段甩给前端。完整堆栈仍由调用方 log.error 记录。</p>
 */
public final class CatalogErrorMessages {

    private static final int MAX_DETAIL_LENGTH = 160;

    /** key=value / key: value 形态的凭据，值一律抹掉。 */
    private static final Pattern CREDENTIAL_ASSIGNMENT = Pattern.compile(
            "(?i)(api[_-]?key|password|passwd|secret|token|authorization)"
                    + "(\\s*[:=]\\s*)([^\\s,;\"']+)");
    private static final Pattern BEARER_TOKEN = Pattern.compile(
            "(?i)bearer\\s+[A-Za-z0-9._\\-+/=]+");
    private static final Pattern SK_KEY = Pattern.compile(
            "\\bsk-[A-Za-z0-9_\\-]{8,}\\b");
    /** scheme://user:pass@host 形态 URL 里的账号密码。 */
    private static final Pattern URL_USERINFO = Pattern.compile(
            "([a-zA-Z][a-zA-Z0-9+.-]*://)[^/@\\s:]+:[^/@\\s]+@");
    private static final Pattern SQL_STATEMENT = Pattern.compile(
            "(?is)\\b(select\\s+.+?\\s+from|insert\\s+into|update\\s+\\S+\\s+set"
                    + "|delete\\s+from|create\\s+table|alter\\s+table|drop\\s+table)\\b.*");
    private static final Pattern STACK_LINE = Pattern.compile(
            "(?m)^\\s*at\\s+[\\w.$]+\\([^)]*\\)\\s*$");

    private CatalogErrorMessages() {
    }

    /**
     * @param action 动作短语，如「创建模型配置」；结果形如「创建模型配置失败：&lt;根因&gt;」
     */
    public static String userFacing(String action, Throwable error) {
        String mapped = mapKnownError(error);
        if (mapped != null) {
            return action + "失败：" + mapped;
        }
        String detail = sanitize(rootMessage(error));
        if (detail == null) {
            return action + "失败，请查看后端日志定位原因";
        }
        return action + "失败：" + detail;
    }

    /** 常见数据库 / 连接错误映射人话；命中即不再透传原文。 */
    private static String mapKnownError(Throwable error) {
        String haystack = chainText(error);
        if (containsAny(haystack,
                "duplicate entry", "duplicate key", "unique constraint",
                "unique index", "already exists")) {
            return "已存在相同标识的配置，请换一个 ID 或直接编辑已有配置";
        }
        if (containsAny(haystack,
                "unknown column", "doesn't exist", "does not exist",
                "no such table", "unknown table", "table or view does not exist")) {
            return "数据库结构与当前版本不一致（缺少表或字段），请先执行最新数据库迁移后再重试";
        }
        if (containsAny(haystack, "data too long", "too long for column",
                "value too long", "string or binary data would be truncated")) {
            return "有字段内容过长，请缩短后重试";
        }
        if (containsAny(haystack, "cannot be null", "not null constraint",
                "null value in column", "doesn't have a default value")) {
            return "有必填字段为空，请补全后重试";
        }
        if (containsAny(haystack, "foreign key constraint",
                "a foreign key constraint fails")) {
            return "该配置仍被其他配置引用，无法完成此操作";
        }
        if (containsAny(haystack, "access denied for user",
                "password authentication failed")) {
            return "数据库账号权限不足或凭据不正确，请检查数据库配置";
        }
        if (containsAny(haystack, "communications link failure",
                "connection refused", "could not connect", "connection timed out",
                "unable to acquire jdbc connection", "cannotgetjdbcconnection",
                "failed to obtain jdbc connection", "connection is closed")) {
            return "连不上数据库，请确认数据库服务已启动后重试";
        }
        if (containsAny(haystack, "lock wait timeout", "deadlock")) {
            return "数据库正忙（锁等待或死锁），请稍后重试";
        }
        return null;
    }

    /** 剥掉 SQL / 堆栈 / 凭据后的人话细节；剥不干净返回 null 走兜底文案。 */
    static String sanitize(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = raw;
        // MyBatis / JDBC 报错骨架：### Error ... ### SQL: ... 一律从标记处截断。
        for (String marker : new String[]{
                "### Error", "### SQL", "### Cause", "The error may exist",
                "The error may involve", "; SQL [", "SQL state [", "SQLState"}) {
            int index = text.indexOf(marker);
            if (index >= 0) {
                text = text.substring(0, index);
            }
        }
        text = STACK_LINE.matcher(text).replaceAll("");
        text = SQL_STATEMENT.matcher(text).replaceAll("");
        // Bearer 必须先于 key=value 抹：否则 "Authorization: Bearer xxx"
        // 会被 assignment 只吃掉 Bearer 一词、把 token 本体留下来。
        text = BEARER_TOKEN.matcher(text).replaceAll("Bearer ***");
        text = SK_KEY.matcher(text).replaceAll("sk-***");
        text = URL_USERINFO.matcher(text).replaceAll("$1***@");
        text = CREDENTIAL_ASSIGNMENT.matcher(text).replaceAll("$1$2***");
        // 只留第一行有意义的文字：多行细节通常是参数转储 / 堆栈残片。
        for (String line : text.split("\\R")) {
            String candidate = line.trim().replaceAll("\\s+", " ");
            candidate = candidate.replaceAll("[;:,]+$", "").trim();
            if (candidate.length() < 4) {
                continue;
            }
            if (looksSensitive(candidate)) {
                return null;
            }
            return candidate.length() <= MAX_DETAIL_LENGTH
                    ? candidate
                    : candidate.substring(0, MAX_DETAIL_LENGTH) + "…";
        }
        return null;
    }

    /** 脱敏后仍残留未抹掉的凭据形态就整段放弃，避免半截凭据漏出。
     *  只提字段名（如 "invalid api_key"）不算泄漏，可以透传。 */
    private static boolean looksSensitive(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.contains("jdbc:")) {
            return true;
        }
        var assignment = CREDENTIAL_ASSIGNMENT.matcher(text);
        while (assignment.find()) {
            if (!"***".equals(assignment.group(3))) {
                return true;
            }
        }
        return SK_KEY.matcher(text).find()
                || BEARER_TOKEN.matcher(text).find()
                || URL_USERINFO.matcher(text).find();
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error;
        String message = null;
        while (current != null) {
            if (current.getMessage() != null && !current.getMessage().isBlank()) {
                message = current.getMessage();
            }
            current = current.getCause();
        }
        return message;
    }

    private static String chainText(Throwable error) {
        StringBuilder builder = new StringBuilder();
        Throwable current = error;
        while (current != null) {
            builder.append(current.getClass().getName()).append(' ');
            if (current.getMessage() != null) {
                builder.append(current.getMessage()).append(' ');
            }
            current = current.getCause();
        }
        return builder.toString().toLowerCase(Locale.ROOT);
    }

    private static boolean containsAny(String haystack, String... needles) {
        for (String needle : needles) {
            if (haystack.contains(needle)) {
                return true;
            }
        }
        return false;
    }
}
