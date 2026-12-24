package org.wwz.ai.domain.hotspot.publication;

/**
 * 公开页面预渲染端口：worker 定时生成静态 HTML 快照，失败时保留既有快照与 SPA 回退。
 */
public interface HotspotPrerenderPort {

    PrerenderResult prerender();

    record PrerenderResult(boolean enabled, int rendered, int failed, String note) {
    }
}
