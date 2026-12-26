package org.wwz.ai.domain.hotspot.operations;

import java.util.List;
import java.util.Map;

/**
 * 英文版文案缓存：中文文案哈希 → 英文译文。
 */
public interface HotspotEnglishCopyRepository {

    Map<String, String> findEnglish(List<String> zhTexts);

    void save(String zh, String en, String kind);

    void recordFailure(String zh, String kind);

    List<Untranslated> listUntranslatedPublicTexts(int limit);

    record Untranslated(String zh, String kind) {
    }
}
