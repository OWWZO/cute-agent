package org.wwz.ai.domain.hotspot.operations;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

/**
 * 保留策略清理仓储：按 data-model.md 第 6 节的周期清理历史数据与派生文件。
 */
public interface HotspotRetentionRepository {

    int deleteJobRuns(Instant normalBefore, Instant failedBefore);

    int deleteFetchRuns(Instant before);

    int deleteIngestEvents(Instant before);

    int deleteStoryHeat(Instant before);

    int deleteGroupingDecisions(Instant before);

    int deleteEmbeddings(Instant before);

    int compactDeliveryPayloads(Instant before);

    int deleteExpiredDeliveryLeases(Instant now);

    int deleteExpiredFeedbackBans(Instant now);

    int deleteExpiredFeedbackSubmissionStates(Instant now);

    int deleteExpiredMediaRevocations(Instant now);

    int compactReceiptResponses(Instant before, Instant collectionBefore);

    int pruneDerivedCache(List<Path> dirs, Instant before, long maxBytes);

    int pruneFeedbackScreenshots(Instant before, Path dir);
}
