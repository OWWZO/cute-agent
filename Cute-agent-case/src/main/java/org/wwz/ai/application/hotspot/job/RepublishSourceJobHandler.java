package org.wwz.ai.application.hotspot.job;

import org.springframework.stereotype.Component;
import org.wwz.ai.application.hotspot.publication.HotspotPublicationService;
import org.wwz.ai.domain.hotspot.model.Job;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;

@Component
public class RepublishSourceJobHandler implements HotspotJobHandler {

    private final HotspotPublicationRepository publications;
    private final HotspotPublicationService publicationService;

    public RepublishSourceJobHandler(HotspotPublicationRepository publications,
                                     HotspotPublicationService publicationService) {
        this.publications = publications;
        this.publicationService = publicationService;
    }

    @Override
    public String queue() {
        return HotspotQueues.PUBLICATION_REPUBLISH_SOURCE;
    }

    @Override
    public void handle(Job job) {
        String sourceId = HotspotJobPayload.string(job, "sourceId");
        if (sourceId == null || sourceId.isBlank()) {
            throw new IllegalArgumentException("sourceId missing");
        }
        for (String articleId : publications.listArticleIdsBySource(sourceId)) {
            publicationService.rebuild(articleId);
        }
    }
}
