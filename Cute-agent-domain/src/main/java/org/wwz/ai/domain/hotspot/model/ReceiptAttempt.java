package org.wwz.ai.domain.hotspot.model;

import lombok.Builder;
import lombok.Value;
import org.wwz.ai.types.hotspot.enums.CostBasis;
import org.wwz.ai.types.hotspot.enums.ReceiptAttemptOrigin;
import org.wwz.ai.types.hotspot.enums.ReceiptAttemptStatus;

import java.math.BigDecimal;
import java.time.Instant;

@Value
@Builder
public class ReceiptAttempt {
    Long id;
    Long receiptId;
    int attempt;
    String service;
    String model;
    ReceiptAttemptOrigin origin;
    ReceiptAttemptStatus status;
    String requestId;
    Object usage;
    BigDecimal cost;
    String currency;
    CostBasis costBasis;
    Integer latencyMs;
    String error;
    Instant startedAt;
    Instant finishedAt;
    boolean autoReleased;
}
