package org.wwz.ai.infrastructure.http;

import lombok.extern.slf4j.Slf4j;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okio.Buffer;
import org.apache.commons.lang3.StringUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Java -> cute-tool 全局 HMAC 签名拦截器（架构降熵 P0 批次3）。
 *
 * <p>挂在共享 OkHttpClient 上作为 network interceptor：所有经共享客户端发出的
 * cute-tool 请求（RemoteHttpPort 工具调用、CuteFileGateway 上传、
 * CuteToolFileArtifactAdapter 上传等）自动带签名头，调用方无需改代码；
 * 重定向/重试时逐跳重签（新 nonce），也不会把签名头带到非 cute-tool 主机。</p>
 *
 * <p>协议与 Python {@code cute_tool.util.internal_auth} 逐字节一致：
 * canonical = METHOD \n PATH_WITH_QUERY \n TIMESTAMP \n NONCE \n SHA256(body)，
 * HMAC-SHA256 hex，请求头 X-Cute-Timestamp / X-Cute-Nonce / X-Cute-Signature。
 * multipart / one-shot 流式 body 无法在发送前预签 hash，改签空 body 并带
 * X-Cute-Body-Mode: unsigned（body 完整性不覆盖，仍须持有密钥才能伪造）。</p>
 *
 * <p>密钥来自 CUTE_TOOL_SHARED_SECRET，未配时回退 CUTE_INTERNAL_EVENT_SECRET
 * （与 Python 侧同一回退）；两者都空时不签名，cute-tool 侧只放行 loopback。</p>
 */
@Slf4j
public class CuteToolAuthInterceptor implements Interceptor {

    static final String HEADER_TIMESTAMP = "X-Cute-Timestamp";
    static final String HEADER_NONCE = "X-Cute-Nonce";
    static final String HEADER_SIGNATURE = "X-Cute-Signature";
    static final String HEADER_BODY_MODE = "X-Cute-Body-Mode";
    static final String BODY_MODE_UNSIGNED = "unsigned";

    /** cute-tool 路由前缀；共享客户端同时服务外部 API，只签这些路径。 */
    private static final List<String> CUTE_TOOL_PATH_PREFIXES = List.of(
            "/v1/tool/",
            "/v1/file_tool/",
            "/v1/shell/",
            "/v1/sop/",
            "/v1/documents/",
            "/v1/mrag/",
            "/v1/home/"
    );

    private final String secret;

    public CuteToolAuthInterceptor(String sharedSecret, String internalSecretFallback) {
        String resolved = StringUtils.trimToEmpty(sharedSecret);
        if (resolved.isEmpty()) {
            resolved = StringUtils.trimToEmpty(internalSecretFallback);
        }
        this.secret = resolved;
        if (this.secret.isEmpty()) {
            log.warn("cute-tool auth: CUTE_TOOL_SHARED_SECRET 未配置"
                    + "（且无 CUTE_INTERNAL_EVENT_SECRET 回退），请求不带签名；"
                    + "cute-tool 侧仅放行 loopback 来源");
        }
    }

    @Override
    public Response intercept(Chain chain) throws IOException {
        Request request = chain.request();
        if (secret.isEmpty() || !isCuteToolPath(request.url().encodedPath())
                || request.header(HEADER_SIGNATURE) != null) {
            // 已带签名（如 ShellCompletionWatcher 预签）不重复签，避免覆盖其 nonce。
            return chain.proceed(request);
        }
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000L);
        String nonce = UUID.randomUUID().toString().replace("-", "");
        return chain.proceed(signRequest(request, secret, timestamp, nonce));
    }

    static boolean isCuteToolPath(String encodedPath) {
        if (encodedPath == null) {
            return false;
        }
        for (String prefix : CUTE_TOOL_PATH_PREFIXES) {
            if (encodedPath.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    static Request signRequest(Request request, String secret,
                               String timestamp, String nonce) throws IOException {
        String pathWithQuery = request.url().encodedPath();
        String query = request.url().encodedQuery();
        if (StringUtils.isNotBlank(query)) {
            pathWithQuery = pathWithQuery + "?" + query;
        }
        RequestBody body = request.body();
        boolean unsignedBody = body != null && (body.isOneShot() || isMultipart(body));
        byte[] bodyBytes = new byte[0];
        if (body != null && !unsignedBody) {
            Buffer buffer = new Buffer();
            body.writeTo(buffer);
            bodyBytes = buffer.readByteArray();
        }
        String signature = sign(secret, request.method(), pathWithQuery,
                timestamp, nonce, bodyBytes);
        Request.Builder builder = request.newBuilder()
                .header(HEADER_TIMESTAMP, timestamp)
                .header(HEADER_NONCE, nonce)
                .header(HEADER_SIGNATURE, signature);
        if (unsignedBody) {
            builder.header(HEADER_BODY_MODE, BODY_MODE_UNSIGNED);
        }
        return builder.build();
    }

    static String sign(String secret, String method, String pathWithQuery,
                       String timestamp, String nonce, byte[] body) {
        String canonical = StringUtils.defaultString(method).trim().toUpperCase(Locale.ROOT)
                + "\n" + StringUtils.defaultString(pathWithQuery)
                + "\n" + StringUtils.defaultString(timestamp).trim()
                + "\n" + StringUtils.defaultString(nonce).trim()
                + "\n" + sha256Hex(body == null ? new byte[0] : body);
        return hmacSha256Hex(secret, canonical);
    }

    private static boolean isMultipart(RequestBody body) {
        MediaType contentType = body.contentType();
        return contentType != null && "multipart".equals(contentType.type());
    }

    private static String sha256Hex(byte[] payload) {
        try {
            return toHex(MessageDigest.getInstance("SHA-256").digest(payload));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String hmacSha256Hex(String secret, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(
                    secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return toHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", e);
        }
    }

    private static String toHex(byte[] digest) {
        StringBuilder hex = new StringBuilder(digest.length * 2);
        for (byte value : digest) {
            hex.append(String.format("%02x", value));
        }
        return hex.toString();
    }
}
