package org.wwz.ai.application.hotspot.provider;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.domain.hotspot.model.Receipt;
import org.wwz.ai.domain.hotspot.model.ReceiptAttempt;
import org.wwz.ai.domain.hotspot.receipt.port.HotspotReceiptPort;
import org.wwz.ai.types.hotspot.enums.ReceiptAttemptStatus;
import org.wwz.ai.types.hotspot.enums.ReceiptStatus;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class HotspotReceiptServiceTest {

    private HotspotReceiptPort receiptPort;
    private HotspotBudgetService budgetService;
    private HotspotReceiptService service;

    @Before
    public void setUp() {
        receiptPort = mock(HotspotReceiptPort.class);
        budgetService = mock(HotspotBudgetService.class);
        service = new HotspotReceiptService(receiptPort, budgetService, null);
    }

    @Test
    public void completedReceiptIsReplayedWithoutNewAttempt() {
        Receipt completed = Receipt.builder()
                .id(10L)
                .logicalKey("logical-1")
                .service("llm")
                .status(ReceiptStatus.COMPLETED)
                .response(Map.of("ok", true))
                .attempts(2)
                .build();
        when(receiptPort.findByLogicalKeyForUpdate("logical-1")).thenReturn(Optional.of(completed));

        HotspotReceiptService.AttemptHandle handle = service.begin(request());

        Assert.assertTrue(handle.isReplayed());
        Assert.assertNull(handle.getAttempt());
        verify(budgetService, never()).checkAvailable(anyString());
        verify(receiptPort, never()).insertReceipt(any());
        verify(receiptPort, never()).insertAttempt(any());
    }

    @Test
    public void firstAttemptIsWrittenBeforePaidCall() {
        when(receiptPort.findByLogicalKeyForUpdate("logical-1")).thenReturn(Optional.empty());
        when(receiptPort.insertReceipt(any(Receipt.class))).thenAnswer(invocation -> {
            Receipt pending = invocation.getArgument(0);
            return Receipt.builder()
                    .id(7L)
                    .logicalKey(pending.getLogicalKey())
                    .service(pending.getService())
                    .model(pending.getModel())
                    .purpose(pending.getPurpose())
                    .subject(pending.getSubject())
                    .status(pending.getStatus())
                    .request(pending.getRequest())
                    .attempts(0)
                    .createdAt(pending.getCreatedAt())
                    .updatedAt(pending.getUpdatedAt())
                    .build();
        });
        when(receiptPort.insertAttempt(any(ReceiptAttempt.class))).thenAnswer(invocation -> {
            ReceiptAttempt attempt = invocation.getArgument(0);
            return ReceiptAttempt.builder()
                    .id(8L)
                    .receiptId(attempt.getReceiptId())
                    .attempt(attempt.getAttempt())
                    .service(attempt.getService())
                    .model(attempt.getModel())
                    .origin(attempt.getOrigin())
                    .status(attempt.getStatus())
                    .startedAt(attempt.getStartedAt())
                    .autoReleased(attempt.isAutoReleased())
                    .build();
        });

        HotspotReceiptService.AttemptHandle handle = service.begin(request());

        Assert.assertFalse(handle.isReplayed());
        Assert.assertEquals(Long.valueOf(7L), handle.getReceipt().getId());
        Assert.assertEquals(1, handle.getReceipt().getAttempts());
        Assert.assertEquals(ReceiptStatus.PENDING, handle.getReceipt().getStatus());
        Assert.assertEquals(ReceiptAttemptStatus.PENDING, handle.getAttempt().getStatus());
        verify(budgetService).checkAvailable("llm");

        ArgumentCaptor<Receipt> receiptCaptor = ArgumentCaptor.forClass(Receipt.class);
        verify(receiptPort).updateReceipt(receiptCaptor.capture());
        Assert.assertEquals(1, receiptCaptor.getValue().getAttempts());
        verify(receiptPort).insertAttempt(any(ReceiptAttempt.class));
    }

    @Test
    public void failureUpdatesAttemptAndReceipt() {
        HotspotReceiptService.AttemptHandle handle = handle();

        service.fail(handle, "timeout");

        ArgumentCaptor<ReceiptAttempt> attemptCaptor = ArgumentCaptor.forClass(ReceiptAttempt.class);
        verify(receiptPort).updateAttempt(attemptCaptor.capture());
        Assert.assertEquals(ReceiptAttemptStatus.FAILED, attemptCaptor.getValue().getStatus());
        Assert.assertEquals("timeout", attemptCaptor.getValue().getError());

        ArgumentCaptor<Receipt> receiptCaptor = ArgumentCaptor.forClass(Receipt.class);
        verify(receiptPort).updateReceipt(receiptCaptor.capture());
        Assert.assertEquals(ReceiptStatus.FAILED, receiptCaptor.getValue().getStatus());
        Assert.assertEquals("timeout", receiptCaptor.getValue().getError());
    }

    @Test
    public void receivedAttemptRecordsUsageAndReceiptResponse() {
        HotspotReceiptService.AttemptHandle handle = handle();

        Receipt receipt = service.markReceived(handle, Map.of("answer", "ok"), Map.of("tokens", 10),
                null, null, null);

        Assert.assertEquals(ReceiptStatus.RECEIVED, receipt.getStatus());
        ArgumentCaptor<ReceiptAttempt> attemptCaptor = ArgumentCaptor.forClass(ReceiptAttempt.class);
        verify(receiptPort).updateAttempt(attemptCaptor.capture());
        Assert.assertEquals(ReceiptAttemptStatus.RECEIVED, attemptCaptor.getValue().getStatus());
        Assert.assertEquals(Map.of("tokens", 10), attemptCaptor.getValue().getUsage());
        verify(receiptPort).updateReceipt(any(Receipt.class));
    }

    @Test
    public void unknownAttemptsAreAutoReleasedAfterGracePeriod() {
        ReceiptAttempt unknown = ReceiptAttempt.builder()
                .id(5L)
                .receiptId(7L)
                .attempt(1)
                .service("llm")
                .status(ReceiptAttemptStatus.UNKNOWN)
                .startedAt(Instant.now().minusSeconds(3600))
                .build();
        when(receiptPort.findUnknownBefore(any(Instant.class), eq(200))).thenReturn(List.of(unknown));
        when(receiptPort.autoReleaseAttempt(5L, HotspotReceiptService.AUTO_RELEASE_ERROR)).thenReturn(1);

        Assert.assertEquals(1, service.autoReleaseUnknown());

        verify(receiptPort).autoReleaseAttempt(5L, HotspotReceiptService.AUTO_RELEASE_ERROR);
    }

    private static HotspotReceiptService.ReceiptRequest request() {
        return HotspotReceiptService.ReceiptRequest.builder()
                .logicalKey("logical-1")
                .service("llm")
                .model("model-1")
                .purpose("score")
                .subject("article-1")
                .request(Map.of("prompt", "hello"))
                .build();
    }

    private static HotspotReceiptService.AttemptHandle handle() {
        Receipt receipt = Receipt.builder()
                .id(7L)
                .logicalKey("logical-1")
                .service("llm")
                .model("model-1")
                .purpose("score")
                .subject("article-1")
                .status(ReceiptStatus.PENDING)
                .attempts(1)
                .createdAt(Instant.now().minusSeconds(10))
                .updatedAt(Instant.now().minusSeconds(10))
                .build();
        ReceiptAttempt attempt = ReceiptAttempt.builder()
                .id(8L)
                .receiptId(7L)
                .attempt(1)
                .service("llm")
                .model("model-1")
                .status(ReceiptAttemptStatus.PENDING)
                .startedAt(Instant.now().minusSeconds(10))
                .build();
        return new HotspotReceiptService.AttemptHandle(receipt, attempt, false);
    }
}
