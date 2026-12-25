package org.wwz.ai.application.hotspot.job;

import org.springframework.stereotype.Component;
import org.wwz.ai.application.hotspot.notify.HotspotDeliveryService;
import org.wwz.ai.domain.hotspot.model.Job;
import org.wwz.ai.domain.hotspot.model.Publication;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;
import org.wwz.ai.types.hotspot.enums.Visibility;

import java.util.LinkedHashMap;
import java.util.Map;

@Component
public class NotifySelectedJobHandler implements HotspotJobHandler {

    private final HotspotPublicationRepository publications;
    private final HotspotDeliveryService deliveryService;

    public NotifySelectedJobHandler(HotspotPublicationRepository publications,
                                    HotspotDeliveryService deliveryService) {
        this.publications = publications;
        this.deliveryService = deliveryService;
    }

    @Override
    public String queue() {
        return HotspotQueues.NOTIFY_SELECTED;
    }

    @Override
    public void handle(Job job) {
        String articleId = HotspotJobPayload.string(job, "articleId");
        if (articleId == null || articleId.isBlank()) {
            throw new IllegalArgumentException("articleId missing");
        }
        Publication publication = publications.findPublication(articleId).orElse(null);
        if (publication == null || !publication.isSelected()
                || publication.getVisibility() != Visibility.PUBLIC) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("articleId", articleId);
        payload.put("title", publication.getTitle());
        payload.put("summary", publication.getSummary());
        payload.put("url", publication.getUrl());
        payload.put("sourceId", publication.getSourceId());
        deliveryService.deliver("selected", "article", articleId,
                "selected:" + articleId + ":" + publication.getRevision(), payload);
    }
}
