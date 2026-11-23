package org.wwz.ai.domain.agent.catalog.model;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.llm.ApiMode;

/**
 * Responses 探测状态对模型可选性的唯一门禁规则。
 *
 * <p>Chat Completions 不受 Responses 探测影响；Responses 只有 PASSED 可选。
 * NOT_REQUIRED 只作为非 Responses 协议的历史状态使用。</p>
 */
public final class ResponsesProbePolicy {

    public static final String PASSED = "PASSED";
    public static final String FAILED = "FAILED";
    public static final String NOT_CHECKED = "NOT_CHECKED";
    public static final String NOT_REQUIRED = "NOT_REQUIRED";

    private ResponsesProbePolicy() {
    }

    public static boolean isSelectable(String apiMode, String probeStatus) {
        if (!isResponses(apiMode)) {
            return true;
        }
        return isPassed(probeStatus);
    }

    public static boolean isResponses(String apiMode) {
        return ApiMode.fromValue(apiMode) == ApiMode.RESPONSES;
    }

    public static boolean isPassed(String probeStatus) {
        return PASSED.equalsIgnoreCase(StringUtils.trimToEmpty(probeStatus));
    }
}
