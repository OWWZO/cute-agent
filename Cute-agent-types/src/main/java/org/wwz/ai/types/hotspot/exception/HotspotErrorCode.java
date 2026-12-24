package org.wwz.ai.types.hotspot.exception;

/**
 * 公开 Problem JSON 与后台错误响应的稳定错误码。
 */
public enum HotspotErrorCode {

    INVALID_REQUEST("hotspot_invalid_request", 400, "请求参数不正确"),
    UNAUTHORIZED("hotspot_unauthorized", 401, "需要鉴权"),
    FORBIDDEN("hotspot_forbidden", 403, "无权访问"),
    NOT_FOUND("hotspot_not_found", 404, "内容不存在"),
    GONE("hotspot_gone", 410, "内容已撤回"),
    CONFLICT("hotspot_conflict", 409, "状态冲突"),
    DUPLICATE_SOURCE("hotspot_duplicate_source", 409, "信源已存在"),
    VERSION_CONFLICT("hotspot_version_conflict", 409, "版本冲突，请刷新后重试"),
    PAYLOAD_TOO_LARGE("hotspot_payload_too_large", 413, "请求体过大"),
    RATE_LIMITED("hotspot_rate_limited", 429, "请求过于频繁"),
    BUDGET_EXHAUSTED("hotspot_budget_exhausted", 503, "预算已耗尽"),
    SEARCH_BUSY("hotspot_search_busy", 503, "搜索繁忙，请稍后重试"),
    UPSTREAM_UNAVAILABLE("hotspot_upstream_unavailable", 502, "上游服务不可用"),
    INTERNAL_ERROR("hotspot_internal_error", 500, "服务内部错误");

    private final String code;
    private final int httpStatus;
    private final String title;

    HotspotErrorCode(String code, int httpStatus, String title) {
        this.code = code;
        this.httpStatus = httpStatus;
        this.title = title;
    }

    public String code() {
        return code;
    }

    public int httpStatus() {
        return httpStatus;
    }

    public String title() {
        return title;
    }
}
