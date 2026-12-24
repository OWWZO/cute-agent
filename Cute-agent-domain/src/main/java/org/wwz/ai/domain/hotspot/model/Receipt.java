package org.wwz.ai.domain.hotspot.model;

import lombok.Builder;
import lombok.Value;
import org.wwz.ai.types.hotspot.enums.CostBasis;
import org.wwz.ai.types.hotspot.enums.ReceiptStatus;

import java.math.BigDecimal;
import java.time.Instant;

@Value
@Builder
public class Receipt {
    Long id;
    String logicalKey;
    String service;
    String model;
    String purpose;
    String subject;
    ReceiptStatus status;
    Object request;
    Object response;
    String requestId;
    Object usage;
    BigDecimal cost;
    String currency;
    CostBasis costBasis;
    String error;
    int attempts;
    Instant createdAt;
    Instant receivedAt;
    Instant completedAt;
    Instant updatedAt;
}
