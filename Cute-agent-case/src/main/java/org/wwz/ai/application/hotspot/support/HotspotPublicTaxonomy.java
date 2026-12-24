package org.wwz.ai.application.hotspot.support;

import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 公开出口共用的分类 key 与展示名。
 */
public final class HotspotPublicTaxonomy {

    public static final List<String> DEFAULT_KEYS = List.of(
            "ai-models", "ai-products", "industry", "paper", "tip", "opinion");

    private HotspotPublicTaxonomy() {
    }

    public static Set<String> keys(HotspotIndustryPack industry) {
        Set<String> keys = new LinkedHashSet<>();
        if (industry != null && industry.getCategories() != null) {
            for (HotspotIndustryPack.Category category : industry.getCategories()) {
                if (category.getKey() != null && !category.getKey().isBlank()) {
                    keys.add(category.getKey());
                }
            }
        }
        if (keys.isEmpty()) {
            keys.addAll(DEFAULT_KEYS);
        }
        return Set.copyOf(keys);
    }

    public static String label(HotspotIndustryPack industry, String key) {
        if (key == null) {
            return null;
        }
        if (industry != null) {
            HotspotIndustryPack.Category category = industry.category(key);
            if (category != null) {
                if (category.getLabel() != null && !category.getLabel().isBlank()) {
                    return category.getLabel();
                }
                return key;
            }
        }
        return key;
    }
}
