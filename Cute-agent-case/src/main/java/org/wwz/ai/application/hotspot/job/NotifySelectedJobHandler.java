package org.wwz.ai.application.hotspot.job;

import com.alibaba.fastjson.JSONObject;
import org.springframework.stereotype.Component;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.application.hotspot.notify.HotspotDeliveryService;
import org.wwz.ai.domain.hotspot.model.EditorialOverride;
import org.wwz.ai.domain.hotspot.model.Job;
import org.wwz.ai.domain.hotspot.model.Publication;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;
import org.wwz.ai.types.hotspot.enums.Tier;
import org.wwz.ai.types.hotspot.enums.Visibility;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

@Component
public class NotifySelectedJobHandler implements HotspotJobHandler {

    private static final Set<Tier> PUSH_TIERS = Set.of(Tier.T1, Tier.T1_5);
    private static final Duration MAX_AGE = Duration.ofHours(12);
    private static final Pattern URL = Pattern.compile(
            "(?i)https?://[^\\s<>\"“”‘’、。，；：！？（）【】《》…—–]+");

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
        if (silent(publications.findOverride(articleId).orElse(null))) {
            return;
        }
        if (publication.getPublishedAt() == null) {
            return;
        }
        Source source = publications.findSource(publication.getSourceId()).orElse(null);
        if (source == null || !PUSH_TIERS.contains(source.getTier())) {
            return;
        }
        if (publication.isBackfill() || publication.getTimelineAt() == null
                || Duration.between(publication.getTimelineAt(), Instant.now()).compareTo(MAX_AGE) > 0) {
            return;
        }
        String words = URL.matcher((publication.getTitle() == null ? "" : publication.getTitle())
                + "\n" + (publication.getSummary() == null ? "" : publication.getSummary()))
                .replaceAll(" ");
        if (!hasText(words)) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("articleId", articleId);
        payload.put("title", publication.getTitle());
        payload.put("summary", publication.getSummary());
        payload.put("url", publication.getUrl());
        payload.put("sourceId", publication.getSourceId());
        deliveryService.deliver("content", "selected", articleId,
                "selected:" + articleId + ":" + publication.getRevision(), payload);
    }

    private static boolean silent(EditorialOverride override) {
        JSONObject fields = override == null ? null : HotspotJson.object(override.getFields());
        return fields != null && fields.getBooleanValue("silent");
    }

    private static boolean hasText(String value) {
        return value.codePoints().anyMatch(codePoint -> Character.isLetter(codePoint)
                || switch (Character.getType(codePoint)) {
                    case Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER,
                            Character.OTHER_NUMBER -> true;
                    default -> false;
                });
    }
}
