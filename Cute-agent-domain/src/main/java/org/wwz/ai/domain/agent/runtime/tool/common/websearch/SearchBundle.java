package org.wwz.ai.domain.agent.runtime.tool.common.websearch;

import java.util.List;

/**
 * 一次 provider 搜索的产出。
 */
public record SearchBundle(List<SearchHit> hits,
                           String summary,
                           SearchTimeFilter timeFilter,
                           SearchImageResult imageResult) {

    public SearchBundle {
        hits = hits == null ? List.of() : List.copyOf(hits);
    }
}
