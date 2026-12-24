package org.wwz.ai.domain.hotspot.provider;

import lombok.Builder;
import lombok.Value;

import java.util.function.Supplier;

public interface HotspotPaidCallPort {

    PaidCallResult execute(PaidCallRequest request, Supplier<String> call);

    @Value
    @Builder
    class PaidCallRequest {
        String logicalKey;
        String service;
        String model;
        String purpose;
        String subject;
        Object request;
    }

    @Value
    @Builder
    class PaidCallResult {
        String content;
        Long receiptId;
        boolean replayed;
    }
}
