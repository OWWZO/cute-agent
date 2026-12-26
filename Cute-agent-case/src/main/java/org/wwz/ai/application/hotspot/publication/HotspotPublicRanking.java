package org.wwz.ai.application.hotspot.publication;

import com.alibaba.fastjson.JSONObject;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.HotRankingEvidence;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.HotRankingRecord;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * AIHOT latestHotRanking 语义：发布过的最新热点榜，只保留仍是公开展示证据的代表报道。
 */
public final class HotspotPublicRanking {

    private HotspotPublicRanking() {
    }

    public static HotRankingRecord current(HotspotPublicQueryRepository repository, Instant now) {
        HotRankingRecord ranking = repository.findLatestHotRanking().orElse(null);
        if (ranking == null) {
            return null;
        }
        List<String> storyIds = new ArrayList<>();
        List<String> representativeIds = new ArrayList<>();
        for (Object raw : HotspotSiteMapper.rankingEntries(ranking)) {
            if (!(raw instanceof JSONObject entry)) {
                continue;
            }
            String storyId = entry.getString("storyPublicId");
            String representativeId = entry.getString("representativeItemId");
            if (storyId != null && !storyId.isBlank()
                    && representativeId != null && !representativeId.isBlank()) {
                storyIds.add(storyId);
                representativeIds.add(representativeId);
            }
        }
        List<HotRankingEvidence> evidence = repository.listHotRankingEvidence(
                storyIds.stream().distinct().toList(),
                representativeIds.stream().distinct().toList(), now);
        return HotspotSiteMapper.currentRanking(ranking, evidence);
    }
}
