package org.wwz.ai.domain.agent.ledger.model;

import org.apache.commons.lang3.StringUtils;

/**
 * 会话标题的唯一收口规则：首轮截断、有效性判定与通用截断都从这里走，
 * 避免 recorder、查询服务和授权服务各复制一份 30 字逻辑后逐渐漂移。
 */
public final class SessionTitlePolicy {

    /** 首轮占位标题的字符上限。 */
    public static final int FIRST_INPUT_MAX_CHARS = 30;

    private SessionTitlePolicy() {
    }

    /**
     * 用用户首条问题生成 {@code first_input} 标题；空输入回落到统一占位标题。
     */
    public static String firstInputTitle(String queryText) {
        String normalized = StringUtils.trimToEmpty(queryText);
        if (normalized.isEmpty()) {
            return ExecutionLedgerConstants.DEFAULT_SESSION_TITLE;
        }
        return truncate(normalized, FIRST_INPUT_MAX_CHARS);
    }

    /**
     * 是否是可展示的有效标题：空白、“新对话”和后台唤醒提示都不算。
     */
    public static boolean isMeaningful(String title) {
        if (StringUtils.isBlank(title)) {
            return false;
        }
        String normalized = title.trim();
        return !ExecutionLedgerConstants.DEFAULT_SESSION_TITLE.equals(normalized)
                && !ExecutionLedgerConstants.BACKGROUND_WAKE_DISPLAY_QUERY.equals(normalized);
    }

    /** 按 Unicode code point 截断，超出上限时保留前 {@code maxChars} 个字符。 */
    public static String truncate(String value, int maxChars) {
        String normalized = StringUtils.trimToEmpty(value);
        if (maxChars <= 0 || normalized.codePointCount(0, normalized.length()) <= maxChars) {
            return normalized;
        }
        int endIndex = normalized.offsetByCodePoints(0, maxChars);
        return normalized.substring(0, endIndex);
    }

    /**
     * 按 Unicode code point 截断并在超限时追加省略号，确保结果不超过 {@code maxChars} 个字符。
     */
    public static String truncateWithEllipsis(String value, int maxChars) {
        if (maxChars <= 0 || value == null) {
            return StringUtils.defaultString(value);
        }
        int codePoints = value.codePointCount(0, value.length());
        if (codePoints <= maxChars) {
            return value;
        }
        int prefixCodePoints = Math.max(1, maxChars - 1);
        int endIndex = value.offsetByCodePoints(0, prefixCodePoints);
        return value.substring(0, endIndex) + "…";
    }
}
