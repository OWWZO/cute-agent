package org.wwz.ai.domain.agent.runtime.tool.common.websearch;

import java.util.List;

/**
 * 一条归一化后的搜索结果。
 */
public record SearchHit(String title,
                        String url,
                        String snippet,
                        String faviconUrl,
                        String publishedDate,
                        String author,
                        List<SearchImage> images,
                        String canonicalUrl,
                        String normalizedUrl) {

    public SearchHit {
        images = images == null ? List.of() : List.copyOf(images);
    }
}
