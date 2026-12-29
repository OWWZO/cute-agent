package org.wwz.ai.domain.agent.adapter.port;

/**
 * Home 文件服务调用失败：HTTP 状态与 Python {@code errorCode} 成对保留，
 * 调用方按 errorCode 分支（如 HOME_NOT_FOUND），message 只给人看。
 */
public class HomeClientException extends RuntimeException {

    private final int status;
    private final String errorCode;

    public HomeClientException(int status, String errorCode, String message) {
        super(message);
        this.status = status;
        this.errorCode = errorCode;
    }

    public HomeClientException(int status, String errorCode, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
        this.errorCode = errorCode;
    }

    public int getStatus() {
        return status;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public boolean isNotFound() {
        return "HOME_NOT_FOUND".equals(errorCode);
    }
}
