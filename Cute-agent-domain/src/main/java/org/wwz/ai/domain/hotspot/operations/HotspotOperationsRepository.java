package org.wwz.ai.domain.hotspot.operations;

import java.time.Instant;
import java.util.List;

/**
 * 运营任务数据：信源周报统计、信源变更审计、X 账号改名检查候选。
 */
public interface HotspotOperationsRepository {

    SourceHealthSummary sourceHealthSummary(Instant weekSince);

    ArticleWeekSummary articleWeekSummary(Instant weekSince, Instant prevSince);

    List<SourceChange> sourceChangesSince(Instant since);

    List<XRenameCandidate> listXRenameCandidates(Instant quietBefore);

    void applyXRename(String sourceId, String query, String name, String xUserId,
                      String oldHandle);

    void pinXUserId(String sourceId, String xUserId);

    record SourceHealthSummary(long enabled, long failing, long degraded, long added,
                               List<ModuleSource> moduleSources) {
    }

    record ModuleSource(List<String> uses, boolean failing) {
    }

    record ArticleWeekSummary(long week, long prev, long selected) {
    }

    record SourceChange(String sourceId, String name, boolean enabled, boolean moduleOnly,
                        List<String> uses, String actor, String reason, Instant at,
                        String beforeJson, String afterJson) {
    }

    record XRenameCandidate(String sourceId, String name, String query, String xUserId,
                            List<String> tweetIds) {
    }
}
