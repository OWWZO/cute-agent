package org.wwz.ai.domain.agent.runtime.tool.common;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 承载 WebFetch 真实抓取阶段的结构化失败信息，避免失败 payload 被 Guava 当作成功 value 缓存。
 */
final class WebFetchPageFetchException extends RuntimeException {

    private final Map<String, Object> detail;

    WebFetchPageFetchException(String message, Map<String, Object> detail) {
        super(message);
        this.detail = Collections.unmodifiableMap(new LinkedHashMap<>(detail));
    }

    Map<String, Object> detail() {
        return detail;
    }
}
