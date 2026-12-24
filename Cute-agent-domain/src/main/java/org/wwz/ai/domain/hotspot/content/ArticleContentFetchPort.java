package org.wwz.ai.domain.hotspot.content;

public interface ArticleContentFetchPort {

    ExtractedContent fetch(String url, Object sourceConfig);
}
