package org.wwz.ai.domain.agent.runtime.llm;

import org.apache.commons.lang3.StringUtils;

/**
 * API 连接使用的 LLM 请求协议。
 *
 * <p>协议属于 API 连接而不是单次调用；旧配置缺失时现在默认按 Responses 处理。</p>
 */
public enum ApiMode {

    CHAT_COMPLETIONS("chat_completions"),
    RESPONSES("responses");

    private final String value;

    ApiMode(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static ApiMode fromValue(String value) {
        if (StringUtils.isBlank(value)) {
            return RESPONSES;
        }
        for (ApiMode mode : values()) {
            if (mode.value.equalsIgnoreCase(value.trim())) {
                return mode;
            }
        }
        throw new IllegalArgumentException("不支持的 API 协议: " + value);
    }
}
