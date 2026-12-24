package org.wwz.ai.application.hotspot.provider;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.wwz.ai.domain.hotspot.model.Budget;
import org.wwz.ai.domain.hotspot.receipt.port.HotspotReceiptPort;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import java.time.Instant;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class HotspotBudgetServiceTest {

    private HotspotReceiptPort receiptPort;
    private HotspotBudgetService service;

    @Before
    public void setUp() {
        receiptPort = mock(HotspotReceiptPort.class);
        service = new HotspotBudgetService(receiptPort, new HotspotProperties());
    }

    @Test
    public void fallsBackToConfiguredBudget() {
        when(receiptPort.findBudget("llm")).thenReturn(Optional.empty());

        Budget budget = service.currentBudget("llm");

        Assert.assertEquals(60, budget.getPerMinute());
        Assert.assertEquals(600, budget.getPerHour());
        Assert.assertEquals(5000, budget.getPerDay());
    }

    @Test
    public void zeroBudgetDisablesServiceWithoutCountingAttempts() {
        when(receiptPort.findBudget("llm")).thenReturn(Optional.of(budget(0, 10, 10)));

        HotspotException exception = expectExhausted("llm");

        Assert.assertEquals(HotspotErrorCode.BUDGET_EXHAUSTED, exception.getErrorCode());
        verify(receiptPort, never()).countAttemptsSince(anyString(), any(Instant.class));
    }

    @Test
    public void minuteBudgetStopsBeforeNextAttempt() {
        when(receiptPort.findBudget("llm")).thenReturn(Optional.of(budget(2, 100, 100)));
        when(receiptPort.countAttemptsSince(eq("llm"), any(Instant.class))).thenReturn(2);

        expectExhausted("llm");

        verify(receiptPort, times(1)).countAttemptsSince(eq("llm"), any(Instant.class));
    }

    @Test
    public void allowedAttemptChecksAllThreeWindows() {
        when(receiptPort.findBudget("llm")).thenReturn(Optional.of(budget(10, 100, 1000)));
        when(receiptPort.countAttemptsSince(eq("llm"), any(Instant.class))).thenReturn(0);

        service.checkAvailable("llm");

        verify(receiptPort, times(3)).countAttemptsSince(eq("llm"), any(Instant.class));
    }

    @Test
    public void saveDelegatesToRepository() {
        Budget budget = budget(3, 30, 300);
        service.save(budget, "admin");
        verify(receiptPort).upsertBudget(budget);
    }

    private HotspotException expectExhausted(String serviceName) {
        try {
            service.checkAvailable(serviceName);
            Assert.fail("expected exhausted budget");
            return null;
        } catch (HotspotException expected) {
            return expected;
        }
    }

    private static Budget budget(int perMinute, int perHour, int perDay) {
        return Budget.builder()
                .service("llm")
                .perMinute(perMinute)
                .perHour(perHour)
                .perDay(perDay)
                .build();
    }
}
