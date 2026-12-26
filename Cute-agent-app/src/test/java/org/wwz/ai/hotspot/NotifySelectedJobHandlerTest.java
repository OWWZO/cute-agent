package org.wwz.ai.hotspot;

import com.alibaba.fastjson.JSONObject;
import org.junit.Test;
import org.wwz.ai.application.hotspot.job.NotifySelectedJobHandler;
import org.wwz.ai.application.hotspot.notify.HotspotDeliveryService;
import org.wwz.ai.domain.hotspot.model.EditorialOverride;
import org.wwz.ai.domain.hotspot.model.Job;
import org.wwz.ai.domain.hotspot.model.Publication;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;
import org.wwz.ai.types.hotspot.enums.Tier;
import org.wwz.ai.types.hotspot.enums.Visibility;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class NotifySelectedJobHandlerTest {

    @Test
    public void liveFirstPartySelectionIsDelivered() {
        Fixture f = new Fixture();
        f.handler.handle(f.job);

        verify(f.delivery).deliver(eq("content"), eq("selected"), eq("a-1"), anyString(), any());
    }

    @Test
    public void silentOverrideSuppressesDelivery() {
        Fixture f = new Fixture();
        JSONObject fields = new JSONObject();
        fields.put("silent", true);
        f.override = Optional.of(EditorialOverride.builder()
                .articleId("a-1").fields(fields).build());

        f.handler.handle(f.job);

        verify(f.delivery, never()).deliver(anyString(), anyString(), anyString(), anyString(), any());
    }

    @Test
    public void backfillSelectionIsNotPushed() {
        Fixture f = new Fixture();
        f.publication = f.publication.toBuilder().backfill(true).build();

        f.handler.handle(f.job);

        verify(f.delivery, never()).deliver(anyString(), anyString(), anyString(), anyString(), any());
    }

    @Test
    public void staleOrNonFirstPartySelectionIsNotPushed() {
        Fixture f = new Fixture();
        f.publication = f.publication.toBuilder()
                .timelineAt(Instant.now().minusSeconds(13 * 3600)).build();
        f.handler.handle(f.job);
        verify(f.delivery, never()).deliver(anyString(), anyString(), anyString(), anyString(), any());

        Fixture second = new Fixture();
        second.source = Source.builder()
                .id("s-1")
                .name("来源")
                .tier(Tier.T2)
                .build();
        second.handler.handle(second.job);
        verify(second.delivery, never()).deliver(anyString(), anyString(), anyString(), anyString(), any());
    }

    @Test
    public void linkOnlyCopyIsNotPushed() {
        Fixture f = new Fixture();
        f.publication = f.publication.toBuilder()
                .title("https://source.test/a-1").summary(null).build();

        f.handler.handle(f.job);

        verify(f.delivery, never()).deliver(anyString(), anyString(), anyString(), anyString(), any());
    }

    private static final class Fixture {
        private final HotspotPublicationRepository repository =
                mock(HotspotPublicationRepository.class);
        private final HotspotDeliveryService delivery = mock(HotspotDeliveryService.class);
        private final NotifySelectedJobHandler handler =
                new NotifySelectedJobHandler(repository, delivery);
        private final Job job = Job.builder()
                .queue("notify.selected")
                .payload(Map.of("articleId", "a-1"))
                .build();
        private Publication publication = Publication.builder()
                .articleId("a-1")
                .title("OpenAI 发布 GPT-5.4")
                .summary("摘要")
                .sourceId("s-1")
                .visibility(Visibility.PUBLIC)
                .selected(true)
                .backfill(false)
                .publishedAt(Instant.now().minusSeconds(7200))
                .timelineAt(Instant.now().minusSeconds(3600))
                .revision(1)
                .build();
        private Source source = Source.builder()
                .id("s-1")
                .name("来源")
                .tier(Tier.T1)
                .build();
        private Optional<EditorialOverride> override = Optional.empty();

        private Fixture() {
            when(repository.findPublication("a-1")).thenAnswer(inv -> Optional.of(publication));
            when(repository.findSource("s-1")).thenAnswer(inv -> Optional.of(source));
            when(repository.findOverride("a-1")).thenAnswer(inv -> override);
        }
    }
}
