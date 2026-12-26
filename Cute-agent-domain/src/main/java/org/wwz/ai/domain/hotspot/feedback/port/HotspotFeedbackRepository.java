package org.wwz.ai.domain.hotspot.feedback.port;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 读者反馈持久化端口：提交限流状态、封禁与反馈记录。
 */
public interface HotspotFeedbackRepository {

    void ensureState(String sourceHash, Instant expiresAt);

    Optional<SubmissionState> lockState(String sourceHash);

    Optional<Ban> activeBan(List<String> keys, Instant now);

    void deleteExpiredBans(List<String> keys, Instant now);

    void insertAutoBan(String sourceHash, String reason, String createdBy, Instant expiresAt);

    void saveState(SubmissionState state);

    long insert(NewFeedback feedback);

    List<PendingFeedback> listPendingForward(Instant createdBefore, Instant createdAfter, int limit);

    Optional<PendingFeedback> findPendingForward(long id);

    void markForwarded(long id, Instant now);

    void markForwardError(long id, String error);

    record SubmissionState(String sourceHash, List<Instant> attempts, List<Submission> submissions,
                           Instant expiresAt) {
    }

    record Submission(long id, Instant at, String fingerprint) {
    }

    record Ban(String sourceHash, Instant expiresAt, String reason) {
    }

    record NewFeedback(String content, String email, String pageUrl, String surfaceId,
                       String kind, String screenshotKey, String sourceHash, String status) {
    }

    record PendingFeedback(long id, String content, String email, String pageUrl,
                           String surfaceId, String kind, String note,
                           String screenshotKey, Instant createdAt) {
    }
}
