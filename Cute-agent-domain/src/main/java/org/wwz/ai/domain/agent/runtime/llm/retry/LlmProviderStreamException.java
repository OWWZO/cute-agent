package org.wwz.ai.domain.agent.runtime.llm.retry;

/**
 * 流式 provider 失败的结构化包装。
 *
 * <p>Spring AI / Reactor 的流式错误经常只有裸文本（例如 {@code 502: Unknown}），
 * 状态码、provider request id 和响应体会在适配器边界丢失。这里在进入领域层前
 * 尽量把三者保留下来，重试分类和账本都从这里读取，而不是再猜文本。
 */
public class LlmProviderStreamException extends RuntimeException {

    private final Integer statusCode;
    private final String providerRequestId;
    private final String responseBody;

    private LlmProviderStreamException(String message,
                                       Integer statusCode,
                                       String providerRequestId,
                                       String responseBody) {
        // 原始 cause 可能携带 URL、请求头或响应体；结构化的 status/requestId 已单独保留，
        // 这里不再挂原始异常，避免它通过堆栈或日志再次泄漏。
        super(message);
        this.statusCode = statusCode;
        this.providerRequestId = providerRequestId;
        this.responseBody = responseBody;
    }

    /**
     * 只在上游异常确实带有结构化信息时包装；没有额外信息时保留原异常，
     * 避免改变普通网络错误的既有分类行为。
     */
    public static Throwable wrap(Throwable error) {
        if (error == null || error instanceof LlmProviderStreamException) {
            return error;
        }
        Integer statusCode = LlmFailureInspector.statusCode(error);
        String providerRequestId = LlmFailureInspector.providerRequestId(error);
        String responseBody = LlmFailureInspector.responseBody(error);
        if (statusCode == null && providerRequestId == null && responseBody == null) {
            return error;
        }
        String message = LlmProviderTextSanitizer.sanitizeMessage(error.getMessage());
        return new LlmProviderStreamException(
                message,
                statusCode,
                LlmProviderTextSanitizer.sanitizeRequestId(providerRequestId),
                LlmProviderTextSanitizer.sanitizeResponseBody(responseBody));
    }

    public Integer getStatusCode() {
        return statusCode;
    }

    public String getProviderRequestId() {
        return providerRequestId;
    }

    public String getResponseBody() {
        return responseBody;
    }
}
