package org.wwz.ai.domain.agent.runtime.tool.common;

import com.alibaba.fastjson.JSONObject;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.util.concurrent.UncheckedExecutionException;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.security.OutboundUrlGuard;

import java.net.URI;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * WebFetch 网页正文进程级缓存。
 *
 * <p>同一 URL 的并发请求共享一次真实抓取；只缓存成功网页内容，不缓存 prompt 抽取结果。</p>
 */
public final class WebFetchPageCache {

    static final long MAXIMUM_SIZE = 500;
    static final long EXPIRE_AFTER_WRITE_MINUTES = 10;

    private static final Cache<String, FetchedPageSnapshot> CACHE = CacheBuilder.newBuilder()
            .maximumSize(MAXIMUM_SIZE)
            .expireAfterWrite(EXPIRE_AFTER_WRITE_MINUTES, TimeUnit.MINUTES)
            .recordStats()
            .build();

    private WebFetchPageCache() {
    }

    public record FetchedPageSnapshot(
            String finalUrl,
            int statusCode,
            String statusText,
            String content,
            String contentFormat,
            String contentSource,
            int wordCount,
            JSONObject metadata,
            long cachedAt
    ) {
    }

    public static FetchedPageSnapshot getIfPresent(String url) {
        return CACHE.getIfPresent(normalizeUrl(url));
    }

    public static FetchedPageSnapshot getOrFetch(String url,
                                                 Callable<FetchedPageSnapshot> loader) throws Exception {
        return getOrFetch(url, loader, null);
    }

    public static FetchedPageSnapshot getOrFetch(String url,
                                                 Callable<FetchedPageSnapshot> loader,
                                                 boolean[] hitFlag) throws Exception {
        String key = normalizeUrl(url);
        if (!isCacheableUrl(key)) {
            return loader.call();
        }
        FetchedPageSnapshot cached = CACHE.getIfPresent(key);
        if (cached != null) {
            if (hitFlag != null && hitFlag.length > 0) {
                hitFlag[0] = true;
            }
            return cached;
        }
        try {
            return CACHE.get(key, loader);
        } catch (UncheckedExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception exception) {
                throw exception;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw e;
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception exception) {
                throw exception;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("WebFetch page cache loader failed", cause);
        }
    }

    public static void putSnapshot(String url, FetchedPageSnapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        String key = normalizeUrl(url);
        if (!isCacheableUrl(key)) {
            return;
        }
        CACHE.put(key, snapshot);
        if (StringUtils.isNotBlank(snapshot.finalUrl())) {
            String finalUrlKey = normalizeUrl(snapshot.finalUrl());
            if (!key.equals(finalUrlKey) && isCacheableUrl(finalUrlKey)) {
                CACHE.put(finalUrlKey, snapshot);
            }
        }
    }

    public static void invalidateAll() {
        CACHE.invalidateAll();
    }

    public static int size() {
        CACHE.cleanUp();
        return (int) CACHE.size();
    }

    static String normalizeUrl(String url) {
        String value = StringUtils.trimToEmpty(url);
        try {
            URI uri = URI.create(value);
            String scheme = StringUtils.defaultString(uri.getScheme()).toLowerCase(Locale.ROOT);
            String host = StringUtils.defaultString(uri.getHost()).toLowerCase(Locale.ROOT);
            if (scheme.isEmpty() || host.isEmpty()) {
                return value;
            }
            String port = uri.getPort() >= 0 ? ":" + uri.getPort() : "";
            String path = StringUtils.defaultString(uri.getPath());
            String query = uri.getQuery() == null ? "" : "?" + uri.getQuery();
            return scheme + "://" + host + port + path + query;
        } catch (Exception ignored) {
            return value;
        }
    }

    private static boolean isCacheableUrl(String url) {
        try {
            URI uri = URI.create(url);
            String scheme = StringUtils.defaultString(uri.getScheme()).toLowerCase(Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                return false;
            }
            String host = StringUtils.defaultString(uri.getHost());
            return !OutboundUrlGuard.isBlockedHostForDisplay(host);
        } catch (Exception ignored) {
            return false;
        }
    }
}
