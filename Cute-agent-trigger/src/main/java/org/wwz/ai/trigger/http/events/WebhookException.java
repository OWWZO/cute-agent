package org.wwz.ai.trigger.http.events;

/**
 * WebHook 适配阶段的协议错误（验签失败 / 请求体非法 / 未知来源）。
 */
public class WebhookException extends RuntimeException {

    private final int statusCode;

    public WebhookException(int statusCode, String message) {
        super(message);
        this.statusCode = statusCode;
    }

    public int statusCode() {
        return statusCode;
    }
}
