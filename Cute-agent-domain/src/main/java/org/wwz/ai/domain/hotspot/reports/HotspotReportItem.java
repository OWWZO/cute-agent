package org.wwz.ai.domain.hotspot.reports;

import lombok.Builder;
import lombok.Value;
import org.wwz.ai.types.hotspot.enums.FactRole;
import org.wwz.ai.types.hotspot.enums.ParticipationMode;
import org.wwz.ai.types.hotspot.enums.SourceKind;
import org.wwz.ai.types.hotspot.enums.Tier;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 日报、周报、事件综述共用的一条公开资料视图，聚合了信源和事实信息。
 */
@Value
@Builder
public class HotspotReportItem {
    String articleId;
    String title;
    String summary;
    String url;
    String category;
    Object tags;
    BigDecimal score;
    boolean selected;
    boolean eligible;
    boolean backfill;
    Instant timelineAt;
    Instant publishedAt;
    String sourceId;
    String sourceName;
    SourceKind sourceKind;
    Tier sourceTier;
    ParticipationMode participationMode;
    boolean firstParty;
    Long factId;
    String factPublicId;
    String factTitle;
    String factConditions;
    FactRole factRole;
    Long storyId;
    String storyPublicId;
    String storyTitle;
}
