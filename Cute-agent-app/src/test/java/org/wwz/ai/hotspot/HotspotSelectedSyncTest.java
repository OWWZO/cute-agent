package org.wwz.ai.hotspot;

import com.alibaba.fastjson.JSON;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.application.hotspot.job.HotspotQueues;
import org.wwz.ai.application.hotspot.publication.HotspotSelectedSyncService;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.SelectedStateRow;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class HotspotSelectedSyncTest {

    @Test
    public void futureReleasedSelectionIsTrackedBeforeItBecomesVisible() {
        Fixture f = new Fixture();
        f.item = item().visibleAfter(Instant.now().plusSeconds(3600)).build();
        when(f.repository.appendSelectedLedger(eq("a-1"), eq("upsert"), anyString(), any()))
                .thenReturn(7L);

        f.service.sync("a-1");

        verify(f.repository).upsertSelectedState(eq("a-1"), eq(true), anyString(), eq(7L));
        verify(f.queue).enqueue(eq(HotspotQueues.NOTIFY_SELECTED), anyString(), any(),
                eq(2), eq(3), any());
    }

    @Test
    public void selectedReportWithoutSeatStillTracksItsSelection() {
        Fixture f = new Fixture();
        f.item = item().selected(true).seat(false).build();
        when(f.repository.appendSelectedLedger(eq("a-1"), eq("upsert"), anyString(), any()))
                .thenReturn(8L);

        f.service.sync("a-1");

        verify(f.repository).upsertSelectedState(eq("a-1"), eq(true), anyString(), eq(8L));
        verify(f.queue).enqueue(eq(HotspotQueues.NOTIFY_SELECTED), anyString(), any(),
                eq(2), eq(3), any());
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        verify(f.repository).appendSelectedLedger(eq("a-1"), eq("upsert"),
                payload.capture(), any());
        Map<?, ?> saved = JSON.parseObject(payload.getValue());
        org.junit.Assert.assertEquals(Boolean.TRUE, saved.get("selected"));
    }

    @Test
    public void backfillSelectionIsTrackedButNeverPushed() {
        Fixture f = new Fixture();
        f.item = item().backfill(true).build();
        when(f.repository.appendSelectedLedger(eq("a-1"), eq("upsert"), anyString(), any()))
                .thenReturn(9L);

        f.service.sync("a-1");

        verify(f.repository).upsertSelectedState(eq("a-1"), eq(true), anyString(), eq(9L));
        verify(f.queue, never()).enqueue(anyString(), anyString(), any(), anyInt(), anyInt(), any());
    }

    @Test
    public void unselectedItemIsRemovedFromLedger() {
        Fixture f = new Fixture();
        f.item = item().selected(false).build();
        when(f.repository.findSelectedState("a-1"))
                .thenReturn(Optional.of(new SelectedStateRow("a-1", true, "old", 4L)));
        when(f.repository.appendSelectedLedger(eq("a-1"), eq("remove"), isNull(), any()))
                .thenReturn(10L);

        f.service.sync("a-1");

        verify(f.repository).upsertSelectedState("a-1", false, null, 10L);
    }

    private static PublicItem.PublicItemBuilder item() {
        return PublicItem.builder()
                .articleId("a-1")
                .title("OpenAI 发布 GPT-5.4")
                .summary("摘要")
                .category("ai-models")
                .score(new BigDecimal("86.3"))
                .sourceId("s-1")
                .sourceName("来源")
                .url("https://source.test/a-1")
                .visibility("public")
                .selected(true)
                .seat(true)
                .backfill(false)
                .publishedAt(Instant.now().minusSeconds(600))
                .discoveredAt(Instant.now().minusSeconds(300))
                .visibleAfter(Instant.now().minusSeconds(60));
    }

    private static final class Fixture {
        private final HotspotPublicQueryRepository repository = mock(HotspotPublicQueryRepository.class);
        private final HotspotJobQueuePort queue = mock(HotspotJobQueuePort.class);
        private final HotspotSelectedSyncService service =
                new HotspotSelectedSyncService(repository, new HotspotProperties(), queue);
        private PublicItem item;

        private Fixture() {
            when(repository.findSelectedState(anyString())).thenReturn(Optional.empty());
            when(repository.findItem(anyString())).thenAnswer(inv -> Optional.ofNullable(item));
        }
    }
}
