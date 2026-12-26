package org.wwz.ai.domain.hotspot.content;

import java.util.Optional;

/**
 * 读取 X 帖子附带的长文（X Article）；由付费数据源实现。
 */
public interface XArticleFetchPort {

    Optional<XArticle> fetch(String tweetId, String articleId);

    record XArticle(String title, String text, String html) {
    }
}
