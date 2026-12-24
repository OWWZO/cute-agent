package org.wwz.ai.domain.hotspot.site;

import lombok.Builder;
import lombok.Value;

import java.util.List;

/**
 * 站点自有文案与更新日志；品牌、Logo 和线上专属素材不随开源仓库迁移。
 */
@Value
@Builder
public class HotspotSiteContent {
    String changelogVersion;
    @Builder.Default
    List<ChangelogRelease> releases = List.of();

    @Value
    @Builder
    public static class ChangelogRelease {
        String id;
        String date;
        String time;
        String kind;
        String title;
        List<String> body;
        boolean urgent;
    }
}
