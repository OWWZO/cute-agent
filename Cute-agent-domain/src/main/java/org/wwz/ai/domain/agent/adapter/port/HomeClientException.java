package org.wwz.ai.domain.agent.adapter.port;

import java.util.Map;

/**
 * Home 文件服务调用失败：HTTP 状态与 Python {@code errorCode} 成对保留，
 * 调用方按 errorCode 分支（如 HOME_NOT_FOUND），message 只给人看。
 * {@code details} 透传 Python 错误详情（如版本冲突的 currentVersion、
 * edit CAS 耗尽的 conflictPath），无详情时为空 Map。
 */
public class HomeClientException extends RuntimeException {

    private final int status;
    private final String errorCode;
    private final Map<String, Object> details;

    public HomeClientException(int status, String errorCode, String message) {
        this(status, errorCode, message, Map.of(), null);
    }

    public HomeClientException(int status, String errorCode, String message, Throwable cause) {
        this(status, errorCode, message, Map.of(), cause);
    }

    public HomeClientException(int status, String errorCode, String message,
                               Map<String, Object> details) {
        this(status, errorCode, message, details, null);
    }

    private HomeClientException(int status, String errorCode, String message,
                                Map<String, Object> details, Throwable cause) {
        super(message, cause);
        this.status = status;
        this.errorCode = errorCode;
        this.details = details == null ? Map.of() : Map.copyOf(details);
    }

    public int getStatus() {
        return status;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public Map<String, Object> getDetails() {
        return details;
    }

    public boolean isNotFound() {
        return "HOME_NOT_FOUND".equals(errorCode);
    }

    public boolean isVersionConflict() {
        return "HOME_VERSION_CONFLICT".equals(errorCode);
    }
}
