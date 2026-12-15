package org.wwz.ai.domain.agent.ledger.model;

import org.apache.commons.lang3.StringUtils;

/**
 * 会话标题来源。
 * <p>优先级：{@code custom > delegated > generated > first_input > default}。
 * 自动写回只允许覆盖 {@link #DEFAULT} 与 {@link #FIRST_INPUT}；用户手动标题与
 * 父 Agent 派发标题一旦写入就不再被自动逻辑改写。
 */
public enum SessionTitleSource {

    /** 还没有有效标题，允许首轮或 AI 填充。 */
    DEFAULT("default"),

    /** 首条用户输入截断；首轮 AI 标题可以替换它。 */
    FIRST_INPUT("first_input"),

    /** 后台 AI 生成的标题。 */
    GENERATED("generated"),

    /** 父 Agent 派发子任务时指定的任务短描述。 */
    DELEGATED("delegated"),

    /** 用户手动重命名；优先级最高。 */
    CUSTOM("custom");

    private final String code;

    SessionTitleSource(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    /**
     * 解析持久化值。未知值按 {@link #DEFAULT} 处理，绝不回落到 {@link #CUSTOM}，
     * 避免脏数据把自动标题永久锁死。
     */
    public static SessionTitleSource fromCode(String value) {
        if (StringUtils.isBlank(value)) {
            return DEFAULT;
        }
        String normalized = value.trim();
        for (SessionTitleSource source : values()) {
            if (source.code.equalsIgnoreCase(normalized)) {
                return source;
            }
        }
        return DEFAULT;
    }

    /** 自动标题（首轮截断 / AI 生成）是否允许覆盖该来源。 */
    public boolean isAutoWritable() {
        return this == DEFAULT || this == FIRST_INPUT;
    }
}
