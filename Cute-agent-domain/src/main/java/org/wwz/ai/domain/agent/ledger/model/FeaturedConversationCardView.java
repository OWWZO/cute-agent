package org.wwz.ai.domain.agent.ledger.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 精品对话卡片视图。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FeaturedConversationCardView {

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

    private LocalDateTime publishedAt;

    private LocalDateTime contentLastActiveAt;
}
