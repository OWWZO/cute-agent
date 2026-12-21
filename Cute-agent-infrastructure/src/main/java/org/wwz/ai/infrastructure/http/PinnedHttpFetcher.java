package org.wwz.ai.infrastructure.http;

import okhttp3.Dns;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.conversation.favicon.FaviconFetchPort;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillPackageDownloadPort;
import org.wwz.ai.domain.agent.security.OutboundUrlGuard;

import javax.net.SocketFactory;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Locale;

/**
 * 只连接 {@link OutboundUrlGuard} 已验证地址的 HTTP 下载器。
 *
 * <p>请求 URL 始终保持原始主机名，因此 Host 头和 HTTPS SNI / 证书校验仍按原主机执行；
 * 自定义 DNS 只返回校验阶段得到的固定地址，连接阶段不会再次解析域名。</p>
 */
@Component
public final class PinnedHttpFetcher implements SkillPackageDownloadPort, FaviconFetchPort {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(60);
    private static final Duration FAVICON_CONNECT_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration FAVICON_CALL_TIMEOUT = Duration.ofSeconds(4);
    private static final OkHttpClient BASE_CLIENT = new OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT)
            .callTimeout(CALL_TIMEOUT)
            .proxy(Proxy.NO_PROXY)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .build();
    private static final OkHttpClient FAVICON_BASE_CLIENT = new OkHttpClient.Builder()
            .connectTimeout(FAVICON_CONNECT_TIMEOUT)
            .callTimeout(FAVICON_CALL_TIMEOUT)
            .proxy(Proxy.NO_PROXY)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .build();

    private final OutboundUrlGuard.HostResolver resolver;
    private final SocketFactory socketFactory;

    public PinnedHttpFetcher() {
        this(InetAddress::getAllByName, SocketFactory.getDefault());
    }

    PinnedHttpFetcher(OutboundUrlGuard.HostResolver resolver, SocketFactory socketFactory) {
        this.resolver = resolver;
        this.socketFactory = socketFactory;
    }

    /**
     * 下载 URL，逐跳校验重定向并限制响应体大小。
     */
    @Override
    public byte[] download(String rawUrl, int maxRedirects, long maxBytes) throws IOException {
        return fetchUrl(rawUrl, maxRedirects, maxBytes);
    }

    byte[] fetchUrl(String rawUrl, int maxRedirects, long maxBytes) throws IOException {
        String currentUrl = rawUrl;
        for (int redirect = 0; redirect <= maxRedirects; redirect++) {
            OutboundUrlGuard.ValidatedHttpUrl target =
                    OutboundUrlGuard.resolveHttpUrl(currentUrl, resolver);
            FetchResult result = fetchOnce(target, maxBytes);
            if (isRedirect(result.status())) {
                if (result.location() == null || result.location().isBlank()) {
                    throw new IOException("下载失败：重定向缺少 Location");
                }
                URI next = target.uri().resolve(result.location().trim());
                currentUrl = next.toString();
                continue;
            }
            if (result.status() != 200) {
                throw new IOException("下载失败：HTTP " + result.status());
            }
            return result.body();
        }
        throw new IOException("下载失败：重定向次数超过 " + maxRedirects);
    }

    /**
     * 按 URL 取回站点图标/页面响应：不因非 200 抛错，交给上层按候选顺序继续尝试。
     * 超过 maxBytes 时只读取前 maxBytes 字节并标记 truncated，避免大响应拖垮内存。
     */
    @Override
    public FaviconFetchPort.Result fetch(String rawUrl, int maxRedirects, int maxBytes)
            throws IOException {
        String currentUrl = rawUrl;
        for (int redirect = 0; redirect <= maxRedirects; redirect++) {
            OutboundUrlGuard.ValidatedHttpUrl target =
                    OutboundUrlGuard.resolveHttpUrl(currentUrl, resolver);
            ResourceFetch result = fetchResourceOnce(target, maxBytes);
            if (isRedirect(result.status())) {
                if (result.location() == null || result.location().isBlank()) {
                    return new FaviconFetchPort.Result(result.status(), result.contentType(),
                            target.uri().toString(), new byte[0], false);
                }
                URI next = target.uri().resolve(result.location().trim());
                currentUrl = next.toString();
                continue;
            }
            return new FaviconFetchPort.Result(result.status(), result.contentType(),
                    target.uri().toString(), result.body(), result.truncated());
        }
        throw new IOException("下载失败：重定向次数超过 " + maxRedirects);
    }

    private ResourceFetch fetchResourceOnce(OutboundUrlGuard.ValidatedHttpUrl target, int maxBytes)
            throws IOException {
        OkHttpClient client = FAVICON_BASE_CLIENT.newBuilder()
                .dns(pinnedDns(target))
                .socketFactory(socketFactory)
                .build();
        Request request = new Request.Builder()
                .url(target.uri().toString())
                .get()
                .build();
        try (Response response = client.newCall(request).execute()) {
            String contentType = response.header("Content-Type");
            if (isRedirect(response.code())) {
                return new ResourceFetch(response.code(), response.header("Location"),
                        contentType, new byte[0], false);
            }
            if (response.code() != 200 || response.body() == null) {
                return new ResourceFetch(response.code(), null,
                        contentType, new byte[0], false);
            }
            try (InputStream input = response.body().byteStream()) {
                ReadOutcome outcome = readLimitedOutcome(input, maxBytes);
                return new ResourceFetch(response.code(), null, contentType,
                        outcome.body(), outcome.truncated());
            }
        }
    }

    private FetchResult fetchOnce(OutboundUrlGuard.ValidatedHttpUrl target, long maxBytes)
            throws IOException {
        OkHttpClient client = BASE_CLIENT.newBuilder()
                .dns(pinnedDns(target))
                .socketFactory(socketFactory)
                .build();
        Request request = new Request.Builder()
                .url(target.uri().toString())
                .get()
                .build();
        try (Response response = client.newCall(request).execute()) {
            if (isRedirect(response.code())) {
                return new FetchResult(
                        response.code(), response.header("Location"), new byte[0]);
            }
            ResponseBody body = response.body();
            if (response.code() != 200) {
                return new FetchResult(response.code(), null, new byte[0]);
            }
            if (body == null) {
                return new FetchResult(response.code(), null, new byte[0]);
            }
            if (body.contentLength() > maxBytes) {
                throw new IOException("技能包超过 32MB");
            }
            try (InputStream input = body.byteStream()) {
                return new FetchResult(response.code(), null, readLimited(input, maxBytes));
            }
        }
    }

    private static Dns pinnedDns(OutboundUrlGuard.ValidatedHttpUrl target) {
        return hostname -> {
            if (!target.host().equals(hostname.toLowerCase(Locale.ROOT))) {
                throw new UnknownHostException(hostname);
            }
            return target.addresses();
        };
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private static byte[] readLimited(InputStream input, long maxBytes) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0L;
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > maxBytes) {
                throw new IOException("技能包超过 32MB");
            }
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    private static ReadOutcome readLimitedOutcome(InputStream input, long maxBytes)
            throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0L;
        int read;
        while (total < maxBytes) {
            int toRead = (int) Math.min(buffer.length, maxBytes - total);
            read = input.read(buffer, 0, toRead);
            if (read == -1) {
                break;
            }
            output.write(buffer, 0, read);
            total += read;
        }
        boolean truncated = total >= maxBytes && input.read() != -1;
        return new ReadOutcome(output.toByteArray(), truncated);
    }

    private record FetchResult(int status, String location, byte[] body) {
    }

    private record ResourceFetch(int status,
                                 String location,
                                 String contentType,
                                 byte[] body,
                                 boolean truncated) {
    }

    private record ReadOutcome(byte[] body, boolean truncated) {
    }
}
