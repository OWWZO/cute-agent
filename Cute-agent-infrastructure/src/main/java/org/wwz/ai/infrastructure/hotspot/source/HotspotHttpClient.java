package org.wwz.ai.infrastructure.hotspot.source;

import okhttp3.OkHttpClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okhttp3.MediaType;
import org.springframework.stereotype.Component;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 热点抓取 HTTP 客户端：逐跳 SSRF 校验、条件请求、超时、大小限制和可选代理。
 */
@Component
public class HotspotHttpClient {

    private static final Logger log = LoggerFactory.getLogger(HotspotHttpClient.class);
    private static final int MAX_REDIRECTS = 5;

    private final HotspotProperties properties;
    private final OutboundUrlGuard guard;

    public HotspotHttpClient(HotspotProperties properties) {
        this.properties = properties;
        this.guard = new OutboundUrlGuard(Set.copyOf(properties.getFetch().getPrivateHosts()));
    }

    public HttpResult get(String rawUrl, Map<String, String> headers, Set<String> extraPrivateHosts)
            throws IOException {
        return request(rawUrl, "GET", null, headers, extraPrivateHosts,
                properties.getFetch().getReadTimeoutSeconds());
    }

    public HttpResult get(String rawUrl, Map<String, String> headers, Set<String> extraPrivateHosts,
                          int readTimeoutSeconds) throws IOException {
        return request(rawUrl, "GET", null, headers, extraPrivateHosts, readTimeoutSeconds);
    }

    public HttpResult postJson(String rawUrl, String jsonBody, Map<String, String> headers,
                               Set<String> extraPrivateHosts) throws IOException {
        return request(rawUrl, "POST", jsonBody, headers, extraPrivateHosts,
                properties.getFetch().getReadTimeoutSeconds());
    }

    private HttpResult request(String rawUrl, String method, String body,
                               Map<String, String> headers, Set<String> extraPrivateHosts,
                               int readTimeoutSeconds)
            throws IOException {
        String currentUrl = rawUrl;
        for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
            OutboundUrlGuard.Validated target = guard.resolve(currentUrl, extraPrivateHosts);
            HttpResult result = requestOnce(target, method, body, headers, readTimeoutSeconds);
            if (isRedirect(result.status())) {
                if (result.location() == null || result.location().isBlank()) {
                    throw new IOException("redirect missing Location: " + result.status());
                }
                URI next = target.uri().resolve(result.location().trim());
                currentUrl = next.toString();
                continue;
            }
            return result;
        }
        throw new IOException("redirect limit exceeded: " + MAX_REDIRECTS);
    }

    public OutboundUrlGuard guard() {
        return guard;
    }

    private HttpResult requestOnce(OutboundUrlGuard.Validated target, String method, String requestBody,
                                   Map<String, String> headers, int readTimeoutSeconds)
            throws IOException {
        Proxy proxy = proxy();
        try {
            return executeOnce(target, method, requestBody, headers, readTimeoutSeconds, proxy);
        } catch (IOException e) {
            if (proxy == null) {
                throw e;
            }
            // 代理与直连互备：境外源直连常超时、代理也可能没开，任一通即可。
            log.warn("Hotspot fetch via proxy failed for {}, retrying direct: {}",
                    target.host(), e.getMessage());
            return executeOnce(target, method, requestBody, headers, readTimeoutSeconds, null);
        }
    }

    private HttpResult executeOnce(OutboundUrlGuard.Validated target, String method, String requestBody,
                                   Map<String, String> headers, int readTimeoutSeconds, Proxy proxy)
            throws IOException {
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .connectTimeout(Duration.ofSeconds(properties.getFetch().getConnectTimeoutSeconds()))
                .readTimeout(Duration.ofSeconds(readTimeoutSeconds))
                .callTimeout(Duration.ofSeconds(readTimeoutSeconds + 10L))
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .dns(guard.pinnedDns(target, proxy == null ? null : proxyHost()));
        if (proxy != null) {
            builder.proxy(proxy);
        } else {
            builder.proxy(Proxy.NO_PROXY);
        }
        Request.Builder request = new Request.Builder().url(target.uri().toString());
        if ("POST".equalsIgnoreCase(method)) {
            request.post(RequestBody.create(requestBody == null ? "" : requestBody,
                    MediaType.parse("application/json")));
        } else {
            request.get();
        }
        if (headers != null) {
            headers.forEach(request::header);
        }
        try (Response response = builder.build().newCall(request.build()).execute()) {
            String etag = response.header("ETag");
            String lastModified = response.header("Last-Modified");
            String contentType = response.header("Content-Type");
            String location = response.header("Location");
            if (response.code() == 304) {
                return new HttpResult(304, target.uri().toString(), contentType, etag, lastModified,
                        location, new byte[0], true);
            }
            ResponseBody body = response.body();
            byte[] bytes = body == null ? new byte[0] : readLimited(body.byteStream(),
                    properties.getFetch().getMaxBytes());
            return new HttpResult(response.code(), target.uri().toString(), contentType,
                    etag, lastModified, location, bytes, false);
        }
    }

    private String proxyHost() {
        String raw = properties.getFetch().getProxyUrl();
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return URI.create(raw.trim()).getHost();
    }

    private Proxy proxy() {
        String raw = properties.getFetch().getProxyUrl();
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(raw.trim());
            if (uri.getHost() == null || uri.getHost().isBlank()) {
                throw new IllegalArgumentException("代理地址缺少 host");
            }
            int port = uri.getPort() > 0 ? uri.getPort() : 8080;
            return new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(uri.getHost(), port));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("hotspot.fetch.proxy-url 非法: " + raw, e);
        }
    }

    private static byte[] readLimited(InputStream input, long maxBytes) throws IOException {
        try (InputStream in = input) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            long total = 0L;
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new IOException("response exceeds max bytes: " + maxBytes);
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    public record HttpResult(int status, String finalUrl, String contentType, String etag,
                             String lastModified, String location, byte[] body, boolean notModified) {
        public String text() {
            return new String(body, java.nio.charset.StandardCharsets.UTF_8);
        }
    }
}
