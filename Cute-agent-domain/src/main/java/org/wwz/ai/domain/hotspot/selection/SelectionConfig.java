package org.wwz.ai.domain.hotspot.selection;

import lombok.Builder;
import lombok.Value;
import org.wwz.ai.types.hotspot.enums.Tier;

import java.util.Map;

@Value
@Builder
public class SelectionConfig {
    @Builder.Default
    Map<Tier, Integer> tierThresholds = Map.of(Tier.T1, 60, Tier.T1_5, 65, Tier.T2, 76);
    @Builder.Default
    Map<String, Integer> classThresholds = Map.of("ecosystem", 70, "leaderboard", 76);
    @Builder.Default
    int understandFloor = 50;
    @Builder.Default
    int browseFloor = 40;

    public Integer threshold(Tier tier, String selectionClass) {
        if (tier == null || tier == Tier.EXCLUDE_MP) {
            return null;
        }
        int base = tierThresholds.getOrDefault(tier, 76);
        int raised = selectionClass == null ? 0 : classThresholds.getOrDefault(selectionClass, 0);
        return Math.max(base, raised);
    }
}
