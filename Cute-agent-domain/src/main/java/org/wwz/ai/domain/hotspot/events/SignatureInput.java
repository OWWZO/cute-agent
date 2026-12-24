package org.wwz.ai.domain.hotspot.events;

import lombok.Builder;
import lombok.Value;

import java.time.Instant;
import java.util.List;

@Value
@Builder
public class SignatureInput {
    String id;
    String title;
    String titleZh;
    String summaryZh;
    String bodyHead;
    String url;
    String sourceId;
    String sourceName;
    boolean firstParty;
    String scope;
    List<String> subjects;
    FactFrame factFrame;
    Instant publishedAt;
    Instant discoveredAt;
    String publicationTime;
    XPostRef xPost;

    @Value
    @Builder
    public static class FactFrame {
        String subject;
        String action;
        String object;
        String occurredAt;
    }

    @Value
    @Builder
    public static class XPostRef {
        String tweetId;
        String replyTo;
        String quotedTweetId;
    }
}
