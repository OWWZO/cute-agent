package org.wwz.ai.domain.agent.runtime.util;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 诊断日志时间窗去重：同一 key 在窗口内只放行首次完整日志，后续返回累计次数。
 * 只影响日志输出，不改变调用方的业务判断。
 */
public final class DiagnosticLogWindow {

    private final Cache<String, AtomicInteger> hits;

    public DiagnosticLogWindow(int maximumSize, long duration, TimeUnit unit) {
        this.hits = CacheBuilder.newBuilder()
                .maximumSize(maximumSize)
                .expireAfterWrite(duration, unit)
                .build();
    }

    /**
     * @return 当前时间窗内该 key 第几次出现，首次为 1。
     */
    public int hit(String key) {
        AtomicInteger counter = hits.getIfPresent(key);
        if (counter == null) {
            AtomicInteger fresh = new AtomicInteger();
            AtomicInteger existing = hits.asMap().putIfAbsent(key, fresh);
            counter = existing == null ? fresh : existing;
        }
        return counter.incrementAndGet();
    }
}
