package org.wwz.ai.application.hotspot.publication;

import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos;
import org.wwz.ai.application.hotspot.support.HotspotTime;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;

public final class HotspotV1Mapper {

    private HotspotV1Mapper() {
    }

    public static HotspotV1Dtos.Item item(PublicItem p, String siteUrl, String siteName) {
        String aihot = siteUrl + "/hotspot/items/" + p.getArticleId();
        boolean selected = p.isSelected() && p.isSeat();
        Integer score = p.getScore() == null ? null : Math.round(p.getScore().floatValue());
        return new HotspotV1Dtos.Item(
                p.getArticleId(),
                p.getTitle(),
                p.getOriginalTitle(),
                p.getSummary(),
                new HotspotV1Dtos.SourceName(p.getSourceName()),
                new HotspotV1Dtos.ItemLinks(aihot, p.getUrl()),
                HotspotTime.format(p.getPublishedAt()),
                HotspotTime.format(p.getDiscoveredAt()),
                p.getCategory(),
                score,
                selected,
                selected ? p.getReason() : null,
                new HotspotV1Dtos.Attribution(siteName, aihot));
    }

    public static HotspotV1Dtos.SelectedItem selectedItem(PublicItem p, boolean minimal,
                                                          String siteUrl, String siteName) {
        String aihot = siteUrl + "/hotspot/items/" + p.getArticleId();
        boolean selected = p.isSelected() && p.isSeat();
        Integer score = p.getScore() == null ? null : Math.round(p.getScore().floatValue());
        if (minimal) {
            return new HotspotV1Dtos.SelectedItem(
                    p.getArticleId(), p.getTitle(), null, null,
                    new HotspotV1Dtos.SourceName(p.getSourceName()),
                    new HotspotV1Dtos.SelectedLinks(aihot, null),
                    HotspotTime.format(p.getPublishedAt()),
                    HotspotTime.format(p.getDiscoveredAt()),
                    p.getCategory(), score, selected, null, null);
        }
        return new HotspotV1Dtos.SelectedItem(
                p.getArticleId(),
                p.getTitle(),
                p.getOriginalTitle(),
                p.getSummary(),
                new HotspotV1Dtos.SourceName(p.getSourceName()),
                new HotspotV1Dtos.SelectedLinks(aihot, p.getUrl()),
                HotspotTime.format(p.getPublishedAt()),
                HotspotTime.format(p.getDiscoveredAt()),
                p.getCategory(),
                score,
                selected,
                selected ? p.getReason() : null,
                new HotspotV1Dtos.Attribution(siteName, aihot));
    }
}
