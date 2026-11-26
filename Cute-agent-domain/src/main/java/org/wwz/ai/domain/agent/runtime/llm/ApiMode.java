package org.wwz.ai.domain.agent.runtime.llm;

import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * API 连接使用的 LLM 请求协议。
 *
 * <p>协议属于 API 连接而不是单次调用；旧配置缺失时现在默认按 Responses 处理。</p>
 */
public enum ApiMode {

    CHAT_COMPLETIONS("chat_completions"),
    RESPONSES("responses");

    private static final Logger log = LoggerFactory.getLogger(ApiMode.class);

    private final String value;

    ApiMode(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    /**
     * 运行时解析：未知值按默认 Responses 兜底并告警。
     * <p>协议值来自数据库，一个脏配置不该让整次请求直接崩掉；
     * 写入期用 {@link #parseStrict(String)} 拦截非法值。</p>
     */
    public static ApiMode fromValue(String value) {
        if (StringUtils.isBlank(value)) {
            return RESPONSES;
        }
        ApiMode matched = match(value);
        if (matched != null) {
            return matched;
        }
        log.warn("未知 API 协议配置，按 responses 处理: value={}", value);
        return RESPONSES;
    }

    /** 写入期严格解析：非法值直接拒绝，避免脏配置落库。 */
    public static ApiMode parseStrict(String value) {
        if (StringUtils.isBlank(value)) {
            return RESPONSES;
        }
        ApiMode matched = match(value);
        if (matched != null) {
            return matched;
        }
        throw new IllegalArgumentException("不支持的 API 协议: " + value);
    }

    private static ApiMode match(String value) {
        String normalized = value.trim();
        for (ApiMode mode : values()) {
            if (mode.value.equalsIgnoreCase(normalized)) {
                return mode;
            }
        }
        return null;
    }
}
