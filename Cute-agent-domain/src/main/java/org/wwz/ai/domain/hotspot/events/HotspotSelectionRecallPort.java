package org.wwz.ai.domain.hotspot.events;

import java.time.Instant;
import java.util.List;

/**
 * 已公开精选报道的召回：只读取读者已经看过的精选卡，不触发任何模型调用。
 */
public interface HotspotSelectionRecallPort {

    boolean factHasCard(long factId, String excludeArticleId, Instant now);

    List<SelectedReport> selectedReports(Instant since, Instant now, String excludeArticleId);

    List<SelectedReport> reportsAround(Instant from, Instant to, String excludeArticleId,
                                       Long excludeFactId, Instant now);

    record SelectedReport(String articleId, Long factId, String title, String originalTitle,
                          String summary, String source, boolean firstParty,
                          Instant publishedAt, Instant publicationTime, String scope,
                          String conditions, String bodyText, byte[] vector) {
    }
}
