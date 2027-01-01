package org.wwz.ai.domain.agent.ledger.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 精品对话公共详情。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FeaturedConversationPublicDetail {

    private String featuredId;

    /** spec 034 第 6 批：feed_units.unit_id。 */
    private String unitId;

    /** spec 034 第 6 批：feed_units.unit_kind。 */
    private String unitKind;

    private String sessionId;

    private String title;

    private String summary;

    private String coverUrl;

    private List<String> tags;

    private String status;

    private LocalDateTime publishedAt;

    private LocalDateTime contentLastActiveAt;

    /**
     * 公共历史内容是否可读取。null 表示调用方未显式设置；消费方应按
     * {@code Boolean.TRUE.equals(getContentAvailable())} 处理，不能直接拆箱。
     */
    private Boolean contentAvailable;

    private String contentUnavailableReason;

    /** 会话轻量历史摘要；正文由 {@code /rows} 的 canonical 行快照提供。 */
    private ConversationHistoryPage historyPage;

    /**
     * 标签以只读副本返回，避免调用方通过 getter 改动公共详情载荷。
     */
    public List<String> getTags() {
        return tags == null ? null : Collections.unmodifiableList(new ArrayList<>(tags));
    }
}
