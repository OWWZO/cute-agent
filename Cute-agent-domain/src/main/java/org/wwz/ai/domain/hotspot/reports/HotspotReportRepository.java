package org.wwz.ai.domain.hotspot.reports;

import org.wwz.ai.domain.hotspot.model.Report;
import org.wwz.ai.types.hotspot.enums.ReportKind;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface HotspotReportRepository {

    Optional<Report> find(ReportKind kind, String key);

    List<Report> listDailies(String startKey, String endKey);

    List<String> listKeys(ReportKind kind);

    List<HotspotReportItem> periodReports(Instant start, Instant end);

    List<HotspotReportItem> listedItems(Instant start, Instant end);

    List<HotspotReportItem> listItemsByArticleIds(List<String> articleIds);

    Report save(Report report, String reason);

    List<Report> listContainingItem(String articleId);

    Report updateContent(Report report, Object content, String reason);

    List<ItemClassification> listClassifications(List<String> articleIds);

    record ItemClassification(String articleId, String category, Object tags) {
    }
}
