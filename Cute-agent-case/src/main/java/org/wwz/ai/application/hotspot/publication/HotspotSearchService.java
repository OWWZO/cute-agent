package org.wwz.ai.application.hotspot.publication;

import org.springframework.stereotype.Service;

import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * 搜索容量隔离：最多 4 个并发，额外 8 个排队，超过立即返回 503。
 */
@Service
public class HotspotSearchService {

    public static final int CONCURRENT = 4;
    public static final int MAX_QUEUED = 8;

    private final Semaphore running = new Semaphore(CONCURRENT);
    private final AtomicInteger queued = new AtomicInteger();

    public <T> T execute(Supplier<T> action) {
        if (running.tryAcquire()) {
            return run(action);
        }
        if (queued.incrementAndGet() > MAX_QUEUED) {
            queued.decrementAndGet();
            throw new HotspotPublicException(HotspotPublicException.Code.SEARCH_BUSY,
                    "Search is busy; retry later.", 5);
        }
        try {
            running.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new HotspotPublicException(HotspotPublicException.Code.SEARCH_BUSY,
                    "Search is busy; retry later.", 5);
        } finally {
            queued.decrementAndGet();
        }
        return run(action);
    }

    private <T> T run(Supplier<T> action) {
        try {
            return action.get();
        } finally {
            running.release();
        }
    }
}
