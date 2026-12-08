package org.wwz.ai.domain.agent.rag.capability;

import java.net.ConnectException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.Locale;

/**
 * 区分“等一等就会好”和“配置本身错了”。
 *
 * <p>未知异常默认按瞬时失败处理：宁可多试几次，也不要把可恢复的依赖抖动
 * 永久关闭。</p>
 */
public final class CapabilityFailureClassifier {

    private CapabilityFailureClassifier() {
    }

    public enum Kind {
        TRANSIENT,
        PERMANENT
    }

    public static Kind classify(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof UnknownHostException) {
                return Kind.PERMANENT;
            }
            if (current instanceof ConnectException
                    || current instanceof SocketTimeoutException
                    || current instanceof SocketException) {
                return Kind.TRANSIENT;
            }
            if (current instanceof IllegalArgumentException) {
                return Kind.PERMANENT;
            }
            if (current.getMessage() != null && isPermanentMessage(current.getMessage())) {
                return Kind.PERMANENT;
            }
        }
        return Kind.TRANSIENT;
    }

    private static boolean isPermanentMessage(String message) {
        String normalized = message.toLowerCase(Locale.ROOT);
        return normalized.contains("not configured")
                || normalized.contains("未配置")
                || normalized.contains("client is unavailable")
                || normalized.contains("host 为空");
    }
}
