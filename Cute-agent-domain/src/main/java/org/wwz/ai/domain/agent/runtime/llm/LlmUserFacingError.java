package org.wwz.ai.domain.agent.runtime.llm;

import org.wwz.ai.domain.agent.runtime.llm.retry.LlmErrorCode;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmFailureClassification;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmFailureClassifier;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmFailureReason;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmProviderStreamException;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmSanitizedProviderException;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 将 LLM 调用异常映射为前端可展示的中文提示，避免把网关状态码/堆栈原文直接推给用户。
 */
public final class LlmUserFacingError {

    public static final String CANCELLED_MESSAGE = "大模型请求已取消";

    private static final Pattern STATUS_IN_MESSAGE = Pattern.compile("(?:status\\s*code|http\\s*status|http)[^0-9]{0,16}(\\d{3})",
            Pattern.CASE_INSENSITIVE);
    /** 形如 {@code Unknown status code [524]} 的状态码，同样只编译一次。 */
    private static final Pattern STATUS_IN_BRACKETS = Pattern.compile("\\[(\\d{3})]");
    private static final Pattern BARE_HTTP_STATUS = Pattern.compile("(?:^|\\s)([1-5]\\d{2}):\\s",
            Pattern.CASE_INSENSITIVE);

    private static final Set<Integer> TIMEOUT_STATUS_CODES = Set.of(408, 504, 522, 524);
    private static final Set<Integer> UNAVAILABLE_STATUS_CODES = Set.of(500, 502, 503, 520, 521, 523, 525, 527);
    private static final Set<Integer> RATE_LIMIT_STATUS_CODES = Set.of(429);

    private LlmUserFacingError() {
    }

    public static String toUserMessage(Throwable throwable) {
        if (throwable == null) {
            return "大模型请求失败，请稍后重试";
        }

        String structured = structuredMessage(throwable);
        if (structured != null) {
            return structured;
        }

        Integer status = extractStatusCode(throwable);
        String lower = collectMessages(throwable).toLowerCase(Locale.ROOT);

        if (containsAny(lower, "user_stop", "cancelled", "canceled")) {
            return CANCELLED_MESSAGE;
        }
        if (status != null && TIMEOUT_STATUS_CODES.contains(status)
                || containsAny(lower, "timeout", "timed out", "gateway timeout", "read timed out", "connect timed out")) {
            return "大模型请求超时，请稍后重试";
        }
        if (status != null && RATE_LIMIT_STATUS_CODES.contains(status)
                || containsAny(lower, "too many requests", "rate limit", "rate_limit")) {
            return "大模型请求过于频繁，请稍后重试";
        }
        if (status != null && UNAVAILABLE_STATUS_CODES.contains(status)
                || containsAny(lower, "service unavailable", "bad gateway", "temporarily unavailable", "overloaded")) {
            return "大模型服务暂时不可用，请稍后重试";
        }
        if (containsAny(lower, "connection reset", "connection aborted", "connection error",
                "connection closed", "broken pipe", "premature close", "unexpected end-of-input",
                "empty response", "empty body", "response body is empty")) {
            return "大模型连接中断，请稍后重试";
        }
        if (containsAny(lower, "invalid request parameters")
                || containsAny(lower, "invalid model request")
                || containsAny(lower, "parameter") && containsAny(lower, "not supported")) {
            return "大模型请求参数不兼容，请稍后重试";
        }
        if (containsAny(lower, "context exceeded") || containsAny(lower, "context window")) {
            return "大模型上下文过长，请精简输入后重试";
        }
        if (containsAny(lower, "server_error") || containsAny(lower, "server error")) {
            return "大模型服务暂时不可用，请稍后重试";
        }
        return "大模型请求失败，请稍后重试";
    }

    /**
     * 已跨过脱敏边界的异常不再依赖原始文案：先读结构化状态码和分类原因，
     * 避免脱敏后 message 变成固定文案而丢失超时/限流等用户提示。
     */
    private static String structuredMessage(Throwable throwable) {
        LlmFailureClassification classification;
        if (throwable instanceof LlmSanitizedProviderException sanitized) {
            classification = sanitized.classification();
        } else if (throwable instanceof LlmProviderStreamException stream) {
            classification = LlmFailureClassifier.classify(stream);
        } else {
            return null;
        }
        Integer status = classification.statusCode();
        if (status != null && TIMEOUT_STATUS_CODES.contains(status)) {
            return "大模型请求超时，请稍后重试";
        }
        if (status != null && RATE_LIMIT_STATUS_CODES.contains(status)) {
            return "大模型请求过于频繁，请稍后重试";
        }
        if (status != null && UNAVAILABLE_STATUS_CODES.contains(status)) {
            return "大模型服务暂时不可用，请稍后重试";
        }
        if (classification.reason() == LlmFailureReason.TIMEOUT) {
            return "大模型请求超时，请稍后重试";
        }
        if (classification.reason() == LlmFailureReason.CANCELLED) {
            return CANCELLED_MESSAGE;
        }
        if (classification.reason() == LlmFailureReason.RATE_LIMITED) {
            return "大模型请求过于频繁，请稍后重试";
        }
        if (classification.reason() == LlmFailureReason.CONTEXT_EXCEEDED) {
            return "大模型上下文过长，请精简输入后重试";
        }
        if (classification.reason() == LlmFailureReason.SERVER_ERROR
                || classification.reason() == LlmFailureReason.PROVIDER_OVERLOADED) {
            return "大模型服务暂时不可用，请稍后重试";
        }
        if (classification.reason() == LlmFailureReason.NETWORK_ERROR
                || classification.reason() == LlmFailureReason.PROXY_ERROR
                || classification.reason() == LlmFailureReason.TLS_ERROR) {
            return "大模型连接中断，请稍后重试";
        }
        if (classification.code() == LlmErrorCode.INVALID_MODEL_REQUEST
                || classification.code() == LlmErrorCode.INVALID_MODEL_RESPONSE
                || classification.code() == LlmErrorCode.MODEL_CONTEXT_EXCEEDED) {
            return classification.code() == LlmErrorCode.MODEL_CONTEXT_EXCEEDED
                    ? "大模型上下文过长，请精简输入后重试"
                    : "大模型请求参数不兼容，请稍后重试";
        }
        return null;
    }

    private static String collectMessages(Throwable throwable) {
        StringBuilder sb = new StringBuilder();
        Throwable current = throwable;
        while (current != null) {
            if (current.getMessage() != null && !current.getMessage().isBlank()) {
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append(current.getMessage());
            }
            current = current.getCause();
        }
        return sb.toString();
    }

    private static Integer extractStatusCode(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            Integer fromMethod = invokeStatusCode(current);
            if (fromMethod != null) {
                return fromMethod;
            }
            String message = current.getMessage();
            if (message != null) {
                Matcher matcher = STATUS_IN_MESSAGE.matcher(message);
                if (matcher.find()) {
                    return Integer.parseInt(matcher.group(1));
                }
                matcher = BARE_HTTP_STATUS.matcher(message);
                if (matcher.find()) {
                    return Integer.parseInt(matcher.group(1));
                }
                // Unknown status code [524]
                Matcher bracket = STATUS_IN_BRACKETS.matcher(message);
                if (message.toLowerCase(Locale.ROOT).contains("status") && bracket.find()) {
                    return Integer.parseInt(bracket.group(1));
                }
            }
            current = current.getCause();
        }
        return null;
    }

    private static Integer invokeStatusCode(Throwable throwable) {
        try {
            var method = throwable.getClass().getMethod("getStatusCode");
            Object value = method.invoke(throwable);
            if (value instanceof Integer integer) {
                return integer;
            }
            if (value != null) {
                String text = String.valueOf(value);
                if (text.matches("\\d+")) {
                    return Integer.parseInt(text);
                }
                try {
                    var valueMethod = value.getClass().getMethod("value");
                    Object raw = valueMethod.invoke(value);
                    if (raw instanceof Integer integer) {
                        return integer;
                    }
                } catch (Exception ignore) {
                    // ignore
                }
            }
        } catch (Exception ignore) {
            // ignore
        }
        try {
            var method = throwable.getClass().getMethod("getRawStatusCode");
            Object value = method.invoke(throwable);
            if (value instanceof Integer integer) {
                return integer;
            }
        } catch (Exception ignore) {
            // ignore
        }
        return null;
    }

    private static boolean containsAny(String text, String... markers) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        for (String marker : markers) {
            if (text.contains(marker)) {
                return true;
            }
        }
        return false;
    }
}
