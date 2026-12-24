package org.wwz.ai.infrastructure.hotspot.provider;

import org.wwz.ai.domain.agent.runtime.llm.retry.LlmFailureInspector;
import org.wwz.ai.domain.hotspot.provider.HotspotProviderFailurePolicy;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;
import org.wwz.ai.types.hotspot.exception.HotspotFailureKind;

import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.PortUnreachableException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.channels.ClosedChannelException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 付费调用失败分类，口径与 AIHOT receipts.failureKind 对齐。
 */
public final class ProviderFailureClassifier {

    private static final Pattern ERROR_STATUS = Pattern.compile(
            "(?:HTTP|status(?: code)?|returned)\\s*[:=]?\\s*(4\\d{2}|5\\d{2})",
            Pattern.CASE_INSENSITIVE);

    private ProviderFailureClassifier() {
    }

    public static HotspotFailureKind classify(Throwable error) {
        return classify("", error);
    }

    public static HotspotFailureKind classify(String service, Throwable error) {
        if (error == null) {
            return HotspotFailureKind.OTHER;
        }
        Throwable unwrapped = LlmFailureInspector.unwrap(error);
        for (Throwable current : LlmFailureInspector.causeChain(unwrapped)) {
            if (current instanceof HotspotException hotspot) {
                HotspotFailureKind mapped = mapHotspotException(hotspot);
                if (mapped != null) {
                    return mapped;
                }
            }
        }
        String message = messageOf(unwrapped);
        if (isOffMessage(message)) {
            return HotspotFailureKind.OFF;
        }
        if (isUnusableMessage(message)) {
            return HotspotFailureKind.UNUSABLE;
        }
        // 连接层失败说明请求没有送达服务商，可安全重试，属于 outage 而不是 unknown。
        if (isConnectFailure(unwrapped, message)) {
            return HotspotFailureKind.OUTAGE;
        }
        Integer status = LlmFailureInspector.statusCode(unwrapped);
        if (status == null) {
            status = statusFromMessage(message);
        }
        if (status != null) {
            if (status == 401 || status == 402 || status == 403) {
                return HotspotFailureKind.REFUSED;
            }
            if (status == 429) {
                return providerAccessRefused(service, "HTTP 429: " + message)
                        ? HotspotFailureKind.REFUSED : HotspotFailureKind.OUTAGE;
            }
            if (status == 400 || status == 422) {
                return HotspotFailureKind.REFUSED;
            }
            if (status >= 500 || status == 408) {
                return HotspotFailureKind.OUTAGE;
            }
        }
        // 没有拿到响应（读超时、连接被对端断开）：可能已计费，不能自动重发。
        if (LlmFailureInspector.isTimeoutFailure(unwrapped, LlmFailureInspector.errorCode(unwrapped), null)
                || isTimeoutMessage(message)) {
            return HotspotFailureKind.UNKNOWN;
        }
        if (hasCause(unwrapped, SocketException.class)
                || hasCause(unwrapped, ClosedChannelException.class)
                || hasCause(unwrapped, IOException.class)) {
            return HotspotFailureKind.UNKNOWN;
        }
        if (LlmFailureInspector.isProviderMarkedRetryable(unwrapped)) {
            return HotspotFailureKind.OUTAGE;
        }
        return HotspotFailureKind.OTHER;
    }

    private static Integer statusFromMessage(String message) {
        Matcher matcher = ERROR_STATUS.matcher(message);
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : null;
    }

    private static boolean isConnectTimeout(String message) {
        String lower = message.toLowerCase(Locale.ROOT);
        return lower.contains("connect timeout") || lower.contains("connect timed out");
    }

    private static boolean isConnectFailure(Throwable error, String message) {
        return hasCause(error, ConnectException.class)
                || hasCause(error, UnknownHostException.class)
                || hasCause(error, NoRouteToHostException.class)
                || hasCause(error, PortUnreachableException.class)
                || (hasCause(error, SocketTimeoutException.class) && isConnectTimeout(message));
    }

    private static boolean isTimeoutMessage(String message) {
        String lower = message.toLowerCase(Locale.ROOT);
        return lower.contains("timeout")
                || lower.contains("timed out")
                || lower.contains("deadline exceeded");
    }

    public static boolean isUnknown(Throwable error) {
        return classify(error) == HotspotFailureKind.UNKNOWN;
    }

    public static boolean providerAccessRefused(String service, String error) {
        return HotspotProviderFailurePolicy.providerAccessRefused(service, error);
    }

    public static boolean providerSpendingRefused(String service, String error) {
        return HotspotProviderFailurePolicy.providerSpendingRefused(service, error);
    }

    public static String stopKey(String service, String model) {
        return HotspotProviderFailurePolicy.stopKey(service, model);
    }

    private static HotspotFailureKind mapHotspotException(HotspotException error) {
        HotspotErrorCode code = error.getErrorCode();
        if (code == HotspotErrorCode.BUDGET_EXHAUSTED) {
            return HotspotFailureKind.BUDGET;
        }
        if (code == HotspotErrorCode.RATE_LIMITED) {
            return HotspotFailureKind.OUTAGE;
        }
        if (code == HotspotErrorCode.UPSTREAM_UNAVAILABLE) {
            String message = messageOf(error).toLowerCase(Locale.ROOT);
            if (message.contains("no usable model") || message.contains("not configured")) {
                return HotspotFailureKind.OFF;
            }
            if (message.contains("empty model response") || message.contains("embedding unavailable")) {
                return HotspotFailureKind.UNUSABLE;
            }
            // 熔断开启等同于服务商暂时不可达：与 AIHOT CircuitOpenError 一样按 outage 处理。
            if (message.contains("temporarily paused")) {
                return HotspotFailureKind.OUTAGE;
            }
            if (message.contains("receipt outcome unknown") || message.contains("still in flight")) {
                return message.contains("still in flight")
                        ? HotspotFailureKind.BUSY : HotspotFailureKind.UNKNOWN;
            }
        }
        return null;
    }

    private static boolean isOffMessage(String message) {
        String lower = message.toLowerCase(Locale.ROOT);
        return lower.contains("model calls are disabled")
                || lower.contains("api_key 未配置")
                || lower.contains("api key 未配置")
                || lower.contains("no usable model")
                || lower.contains("model is not configured");
    }

    private static boolean isUnusableMessage(String message) {
        String lower = message.toLowerCase(Locale.ROOT);
        return lower.contains("unusable output")
                || lower.contains("empty model response")
                || lower.contains("embedding unavailable");
    }

    private static String messageOf(Throwable error) {
        if (error == null) {
            return "";
        }
        String message = error.getMessage();
        return message == null ? "" : message;
    }

    private static boolean hasCause(Throwable error, Class<? extends Throwable> type) {
        for (Throwable current : LlmFailureInspector.causeChain(error)) {
            if (type.isInstance(current)) {
                return true;
            }
        }
        return false;
    }

}
