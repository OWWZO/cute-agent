package org.wwz.ai.application.hotspot.operations;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.hotspot.publication.HotspotPrerenderPort;
import org.wwz.ai.domain.hotspot.publication.HotspotPrerenderPort.PrerenderResult;

/**
 * worker 预渲染任务：只刷新公开页面静态快照，失败时保留旧快照与 SPA 回退。
 */
@Slf4j
@Service
public class HotspotPrerenderJob {

    private final HotspotPrerenderPort prerenderPort;

    public HotspotPrerenderJob(HotspotPrerenderPort prerenderPort) {
        this.prerenderPort = prerenderPort;
    }

    public PrerenderResult runScheduled() {
        try {
            PrerenderResult result = prerenderPort.prerender();
            if (result.enabled()) {
                log.info("Hotspot prerender rendered={}, failed={}, note={}",
                        result.rendered(), result.failed(), result.note());
            }
            return result;
        } catch (RuntimeException e) {
            log.warn("Hotspot prerender failed, keeping SPA fallback: {}", e.getMessage());
            return new PrerenderResult(true, 0, 0, "failed");
        }
    }
}
