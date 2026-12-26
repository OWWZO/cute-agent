package org.wwz.ai.domain.hotspot.operations;

import java.util.Optional;

/**
 * 已存帖子作者查询：X 账号改名检查用。
 */
public interface HotspotTweetLookupPort {

    Optional<TweetAuthor> lookupTweet(String tweetId, String purpose, String subject, String window);

    record TweetAuthor(String screenName, String userId) {
    }
}
