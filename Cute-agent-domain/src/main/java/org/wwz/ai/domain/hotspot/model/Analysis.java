package org.wwz.ai.domain.hotspot.model;

import lombok.Builder;
import lombok.Value;
import org.wwz.ai.types.hotspot.enums.AnalysisOrigin;
import org.wwz.ai.types.hotspot.enums.Relevance;

import java.math.BigDecimal;
import java.time.Instant;

@Value
@Builder
public class Analysis {
    Long id;
    String articleId;
    int inputRevision;
    AnalysisOrigin origin;
    String model;
    String promptVersion;
    Object receiptIds;
    Relevance relevance;
    String category;
    Object tags;
    Object subjects;
    String titleZh;
    String summaryZh;
    String reasonZh;
    BigDecimal score;
    Boolean selected;
    Object output;
    Instant createdAt;
}
