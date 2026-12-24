package org.wwz.ai.application.hotspot.provider;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.domain.hotspot.model.Budget;
import org.wwz.ai.domain.hotspot.receipt.port.HotspotReceiptPort;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * 按滚动窗口统计付费尝试次数，0 表示停用该服务。
 */
@Service
public class HotspotBudgetService {

    private final HotspotReceiptPort receiptPort;
    private final HotspotProperties properties;

    public HotspotBudgetService(HotspotReceiptPort receiptPort, HotspotProperties properties) {
        this.receiptPort = receiptPort;
        this.properties = properties;
    }

    public Budget currentBudget(String service) {
        return receiptPort.findBudget(service).orElseGet(() -> Budget.builder()
                .service(service)
                .perMinute(properties.getBudget().getPerMinute())
                .perHour(properties.getBudget().getPerHour())
                .perDay(properties.getBudget().getPerDay())
                .build());
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public void checkAvailable(String service) {
        receiptPort.lockBudget(Budget.builder()
                .service(service)
                .perMinute(properties.getBudget().getPerMinute())
                .perHour(properties.getBudget().getPerHour())
                .perDay(properties.getBudget().getPerDay())
                .build());
        Budget budget = currentBudget(service);
        if (budget.getPerMinute() == 0 || budget.getPerHour() == 0 || budget.getPerDay() == 0) {
            throw new HotspotException(HotspotErrorCode.BUDGET_EXHAUSTED, "service budget is disabled: " + service);
        }
        Instant now = Instant.now();
        if (receiptPort.countAttemptsSince(service, now.minus(Duration.ofMinutes(1))) >= budget.getPerMinute()) {
            throw new HotspotException(HotspotErrorCode.BUDGET_EXHAUSTED, "per-minute budget exhausted: " + service);
        }
        if (receiptPort.countAttemptsSince(service, now.minus(Duration.ofHours(1))) >= budget.getPerHour()) {
            throw new HotspotException(HotspotErrorCode.BUDGET_EXHAUSTED, "per-hour budget exhausted: " + service);
        }
        if (receiptPort.countAttemptsSince(service, now.minus(Duration.ofDays(1))) >= budget.getPerDay()) {
            throw new HotspotException(HotspotErrorCode.BUDGET_EXHAUSTED, "per-day budget exhausted: " + service);
        }
    }

    public void save(Budget budget, String updatedBy) {
        receiptPort.upsertBudget(budget);
    }

    public Optional<Budget> find(String service) {
        return receiptPort.findBudget(service);
    }
}
