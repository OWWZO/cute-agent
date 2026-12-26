package org.wwz.ai.application.hotspot.support;

import java.text.Normalizer;
import java.util.Locale;

/**
 * 事实内代表报道的权威优先级：T1，其次经核实的发布方（组织优先于个人）。
 */
public final class HotspotRepresentative {

    private HotspotRepresentative() {
    }

    public static int priority(String sourceTier, String publisherRole, String ownerEntityId,
                               String factSubject) {
        if ("T1".equalsIgnoreCase(sourceTier)) {
            return 0;
        }
        String owner = normalizeEntity(ownerEntityId);
        if (owner == null || factSubject == null || factSubject.isBlank()) {
            return 3;
        }
        boolean anyBlank = false;
        boolean containsOwner = false;
        for (String subject : factSubject.split("[,，、;；+＋&＆/]")) {
            String identity = normalizeEntity(subject);
            if (identity == null) {
                anyBlank = true;
            } else if (identity.equals(owner)) {
                containsOwner = true;
            }
        }
        if (anyBlank || !containsOwner) {
            return 3;
        }
        if ("organization".equalsIgnoreCase(publisherRole)) {
            return 1;
        }
        if ("person".equalsIgnoreCase(publisherRole)) {
            return 2;
        }
        return 3;
    }

    public static String normalizeEntity(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return Normalizer.normalize(value, Normalizer.Form.NFKC)
                .trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
    }
}
