package org.wwz.ai.domain.agent.runtime.llm.retry;

/**
 * 跨基础设施边界传递的安全 provider 失败。
 *
 * <p>只保存重试和账本需要的结构化字段，不保留原始 provider 异常，避免其 URL、请求头或响应体
 * 通过日志堆栈、用户提示或序列化边界泄漏。</p>
 */
public final class LlmSanitizedProviderException extends IllegalStateException {

    private final LlmFailureClassification classification;

    public LlmSanitizedProviderException(LlmFailureClassification classification) {
        this(normalize(classification), true);
    }

    private LlmSanitizedProviderException(LlmFailureClassification normalized, boolean ignored) {
        super(normalized.message());
        this.classification = normalized;
    }

    /**
     * 不信任调用方传入的 message/providerRequestId：即使分类来自原始 provider 异常，
     * 这里也要再脱敏一次，保证跨边界对象的字段本身是安全的。
     */
    private static LlmFailureClassification normalize(LlmFailureClassification classification) {
        LlmFailureClassification source = classification == null
                ? LlmFailureClassification.of(
                LlmErrorCode.MODEL_REQUEST_FAILED,
                "LLM provider request failed",
                LlmFailureReason.UNKNOWN,
                false)
                : classification;
        return new LlmFailureClassification(
                source.code(),
                LlmProviderTextSanitizer.sanitizeMessage(source.message()),
                source.reason(),
                source.retryable(),
                source.retryAfterMs(),
                source.statusCode(),
                LlmProviderTextSanitizer.sanitizeCode(source.providerCode()),
                LlmProviderTextSanitizer.sanitizeRequestId(source.providerRequestId()));
    }

    public LlmFailureClassification classification() {
        return classification;
    }

    public String getCode() {
        return classification.code().name();
    }

    public Integer getStatusCode() {
        return classification.statusCode();
    }

    public String getProviderCode() {
        return classification.providerCode();
    }

    public String getProviderRequestId() {
        return classification.providerRequestId();
    }
}
