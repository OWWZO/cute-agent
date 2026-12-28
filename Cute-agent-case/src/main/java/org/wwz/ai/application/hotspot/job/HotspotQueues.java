package org.wwz.ai.application.hotspot.job;

import java.util.List;

public final class HotspotQueues {

    public static final String CONTENT_ANALYZE = "content.analyze";
    public static final String CONTENT_EXTRACT_BODY = "content.extract-body";
    public static final String CONTENT_ENGLISH_DEMAND = "content.english-demand";
    public static final String EVENTS_GROUP = "events.group";
    public static final String EVENTS_GROUP_SIGNAL = "events.group-signal";
    public static final String EVENTS_REMATCH = "events.rematch";
    public static final String EVENTS_DIGEST = "events.digest";
    public static final String SOURCES_FETCH = "sources.fetch";
    public static final String SOURCES_FETCH_X = "sources.fetch-x";
    public static final String NOTIFY_SELECTED = "notify.selected";
    public static final String PUBLICATION_REPUBLISH_SOURCE = "publication.republish-source";
    public static final String MEDIA_PREPARE = "media.prepare";

    public static final List<String> ALL = List.of(
            CONTENT_ANALYZE, CONTENT_EXTRACT_BODY, CONTENT_ENGLISH_DEMAND,
            EVENTS_GROUP, EVENTS_GROUP_SIGNAL, EVENTS_REMATCH, EVENTS_DIGEST,
            SOURCES_FETCH, SOURCES_FETCH_X, NOTIFY_SELECTED,
            PUBLICATION_REPUBLISH_SOURCE, MEDIA_PREPARE);

    /**
     * 跨队列调度顺序：抓取与归组是流水线入口和精选门槛，先于分析/正文等积压型队列。
     * 分发器按此顺序轮询，单队列积压不会饿死其他队列。
     */
    public static final List<String> PRIORITY_ORDER = List.of(
            SOURCES_FETCH, SOURCES_FETCH_X,
            EVENTS_GROUP, EVENTS_GROUP_SIGNAL,
            CONTENT_ANALYZE, CONTENT_EXTRACT_BODY,
            EVENTS_REMATCH, EVENTS_DIGEST,
            NOTIFY_SELECTED, MEDIA_PREPARE,
            PUBLICATION_REPUBLISH_SOURCE, CONTENT_ENGLISH_DEMAND);

    private HotspotQueues() {
    }
}
