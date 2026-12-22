package org.wwz.ai.infrastructure.adapter.port;

import lombok.extern.slf4j.Slf4j;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpRequest;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpResponse;
import org.wwz.ai.infrastructure.http.ProxySupport;

import java.io.IOException;
import java.net.Proxy;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * 基于 OkHttp 的同步 HTTP 适配器。
 *
 * <p>发送/返回各打一条 info 日志：和远端的「请求到达」日志对比，才能区分
 * 「调用方迟迟没发出」和「发出后对端没处理」。</p>
 */
@Slf4j
@Component
public class OkHttpRemoteHttpAdapter implements RemoteHttpPort {

    private static final MediaType JSON_MEDIA_TYPE = MediaType.get("application/json; charset=utf-8");
    private static final long DEFAULT_CONNECT_TIMEOUT_SECONDS = 30L;
    private static final long DEFAULT_READ_TIMEOUT_SECONDS = 300L;
    private static final long DEFAULT_WRITE_TIMEOUT_SECONDS = 300L;
    private static final int MAX_ERROR_BODY_CHARS = 512;

    private final OkHttpClient sharedClient;

    /** 生产环境注入共享连接池；单测保留无参构造以避免依赖 Spring 容器。 */
    public OkHttpRemoteHttpAdapter() {
        this(new OkHttpClient());
    }

    @Autowired
    public OkHttpRemoteHttpAdapter(OkHttpClient sharedClient) {
        this.sharedClient = Objects.requireNonNull(sharedClient, "sharedClient must not be null");
    }

    @Override
    public String execute(RemoteHttpRequest request) throws IOException {
        RemoteHttpResponse detailed = executeDetailed(request);
        if (detailed.getStatusCode() < 200 || detailed.getStatusCode() >= 300) {
            String safeUrl = AgentBrowserCredentialRedactor.redact(request.getUrl(), null);
            String safeBody = AgentBrowserCredentialRedactor.redact(
                    StringUtils.defaultString(detailed.getBody()), null);
            if (safeBody.length() > MAX_ERROR_BODY_CHARS) {
                safeBody = safeBody.substring(0, MAX_ERROR_BODY_CHARS) + "...";
            }
            throw new IOException("HTTP request failed, code=" + detailed.getStatusCode()
                    + ", url=" + safeUrl
                    + ", body=" + safeBody);
        }
        return detailed.getBody();
    }

    @Override
    public RemoteHttpResponse executeDetailed(RemoteHttpRequest request) throws IOException {
        Objects.requireNonNull(request, "RemoteHttpRequest must not be null");
        // 每次请求基于共享连接池创建轻量客户端副本，只覆盖本次超时和重定向策略。
        RequestBody requestBody = buildRequestBody(request);
        Request.Builder requestBuilder = new Request.Builder().url(request.getUrl());
        applyHeaders(requestBuilder, request.getHeaders());
        requestBuilder.method(normalizeMethod(request.getMethod()), requestBody);

        OkHttpClient client = buildClient(request);
        long sendStartedAt = System.currentTimeMillis();
        // URL 可能带 query 中的 token / 签名；日志与错误路径使用同一套脱敏。
        String loggedUrl = AgentBrowserCredentialRedactor.redact(request.getUrl(), null);
        log.info("remote_http.send method={} url={}", request.getMethod(), loggedUrl);
        Call call = client.newCall(requestBuilder.build());
        // 用户停止时协作式取消中断不了同步 socket 读，必须把 Call.cancel
        // 挂到 run 取消令牌上，stop 才能真正打断在途请求。
        Runnable unregisterAbort = null;
        if (request.getAbortHookRegistrar() != null) {
            try {
                unregisterAbort = request.getAbortHookRegistrar().apply(call::cancel);
            } catch (RuntimeException e) {
                log.warn("remote_http abort hook registration failed url={}", loggedUrl);
            }
        }
        try (Response response = call.execute()) {
            // 读取 body 与 headers 后再关闭 Response，避免把 OkHttp 的生命周期泄漏给领域 port 调用方。
            String responseBody = response.body() == null ? null : response.body().string();
            log.info("remote_http.done url={} status={} elapsed_ms={}",
                    loggedUrl, response.code(), System.currentTimeMillis() - sendStartedAt);
            Map<String, String> headers = new LinkedHashMap<>();
            for (String name : response.headers().names()) {
                headers.put(name, response.header(name));
            }
            String finalUrl = response.request() == null || response.request().url() == null
                    ? request.getUrl()
                    : response.request().url().toString();
            return RemoteHttpResponse.builder()
                    .statusCode(response.code())
                    .statusText(StringUtils.defaultIfBlank(response.message(), String.valueOf(response.code())))
                    .headers(headers)
                    .body(responseBody)
                    .finalUrl(finalUrl)
                    .build();
        } finally {
            if (unregisterAbort != null) {
                unregisterAbort.run();
            }
        }
    }

    private OkHttpClient buildClient(RemoteHttpRequest request) {
        boolean followRedirects = request.getFollowRedirects() == null || Boolean.TRUE.equals(request.getFollowRedirects());
        OkHttpClient.Builder builder = sharedClient.newBuilder()
                .connectTimeout(resolveTimeout(request.getConnectTimeoutSeconds(), DEFAULT_CONNECT_TIMEOUT_SECONDS), TimeUnit.SECONDS)
                .readTimeout(resolveTimeout(request.getReadTimeoutSeconds(), DEFAULT_READ_TIMEOUT_SECONDS), TimeUnit.SECONDS)
                .writeTimeout(resolveTimeout(request.getWriteTimeoutSeconds(), DEFAULT_WRITE_TIMEOUT_SECONDS), TimeUnit.SECONDS)
                .callTimeout(resolveTimeout(request.getCallTimeoutSeconds(), request.getReadTimeoutSeconds(), DEFAULT_READ_TIMEOUT_SECONDS), TimeUnit.SECONDS)
                .followRedirects(followRedirects)
                .followSslRedirects(followRedirects);
        Proxy proxy = ProxySupport.parse(request.getProxy());
        if (proxy != null) {
            builder.proxy(proxy);
        }
        return builder.build();
    }

    private RequestBody buildRequestBody(RemoteHttpRequest request) {
        String method = normalizeMethod(request.getMethod());
        // 无 body 的方法必须传 null；其余方法即使 body 为空也保留 JSON media type，兼容远端网关的解析约定。
        if ("GET".equals(method) || "DELETE".equals(method) || "HEAD".equals(method)) {
            return null;
        }
        String contentType = resolveContentType(request.getHeaders());
        MediaType mediaType = StringUtils.isNotBlank(contentType)
                ? MediaType.parse(contentType)
                : JSON_MEDIA_TYPE;
        return RequestBody.create(StringUtils.defaultString(request.getBody()), mediaType);
    }

    private String resolveContentType(Map<String, String> headers) {
        if (headers == null) {
            return null;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && "content-type".equalsIgnoreCase(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    private void applyHeaders(Request.Builder requestBuilder, Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            return;
        }
        headers.forEach((key, value) -> {
            if (StringUtils.isNotBlank(key) && value != null) {
                requestBuilder.addHeader(key, value);
            }
        });
    }

    private String normalizeMethod(String method) {
        return StringUtils.defaultIfBlank(method, "POST").trim().toUpperCase();
    }

    private long resolveTimeout(Long timeoutSeconds, long defaultValue) {
        return timeoutSeconds == null || timeoutSeconds <= 0 ? defaultValue : timeoutSeconds;
    }

    private long resolveTimeout(Long preferred, Long fallback, long defaultValue) {
        if (preferred != null && preferred > 0) {
            return preferred;
        }
        if (fallback != null && fallback > 0) {
            return fallback;
        }
        return defaultValue;
    }
}
