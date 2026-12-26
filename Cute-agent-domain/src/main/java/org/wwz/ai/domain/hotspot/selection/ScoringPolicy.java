package org.wwz.ai.domain.hotspot.selection;

import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.types.hotspot.enums.Relevance;

/**
 * 双评分门槛：仅第一次分数落在门槛 ±12 时执行第二次独立评分；页面显示平均分向下取整。
 */
public final class ScoringPolicy {

    public static final int CRITICAL_BAND = 12;
    public static final int SCORE_CALLS = 2;

    private ScoringPolicy() {
    }

    public static Integer threshold(Source source, SelectionConfig config) {
        if (source == null || config == null) {
            return null;
        }
        return config.threshold(source.getTier(), source.getSelectionClass());
    }

    public static boolean needsSecondVote(int firstScore, int threshold) {
        return Math.abs(firstScore - threshold) <= CRITICAL_BAND;
    }

    public static boolean selected(Integer firstScore, Integer secondScore, Integer threshold,
                                   Relevance relevance) {
        if (threshold == null || firstScore == null || relevance == Relevance.BLOCK) {
            return false;
        }
        if (secondScore != null) {
            return firstScore + secondScore >= 2 * threshold;
        }
        return firstScore >= threshold;
    }

    public static int displayScore(int firstScore, Integer secondScore) {
        if (secondScore == null) {
            return firstScore;
        }
        return Math.floorDiv(firstScore + secondScore, 2);
    }
}
