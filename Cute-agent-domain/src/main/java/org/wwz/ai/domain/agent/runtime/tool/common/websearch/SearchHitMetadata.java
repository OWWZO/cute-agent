package org.wwz.ai.domain.agent.runtime.tool.common.websearch;

import java.util.List;

/**
 * provider 解析出的原始命中元数据，统一由 SearchSupport 归一化。
 */
public record SearchHitMetadata(String title,
                                String url,
                                String snippet,
                                String faviconUrl,
                                String publishedDate,
                                String author,
                                List<SearchImage> images,
                                String canonicalUrl) {

    public static SearchHitMetadata of(String title, String url, String snippet) {
        return new SearchHitMetadata(title, url, snippet, null, null, null, List.of(), null);
    }

    public SearchHitMetadata withFavicon(String favicon) {
        return new SearchHitMetadata(title, url, snippet, favicon, publishedDate, author, images, canonicalUrl);
    }

    public SearchHitMetadata withMetadata(String published, String authorValue) {
        return new SearchHitMetadata(title, url, snippet, faviconUrl, published, authorValue, images, canonicalUrl);
    }

    public SearchHitMetadata withImages(List<SearchImage> imageList) {
        return new SearchHitMetadata(title, url, snippet, faviconUrl, publishedDate, author, imageList, canonicalUrl);
    }

    public SearchHitMetadata withCanonicalUrl(String canonical) {
        return new SearchHitMetadata(title, url, snippet, faviconUrl, publishedDate, author, images, canonical);
    }
}
