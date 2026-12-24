package org.wwz.ai.types.hotspot.enums;

public enum ReceiptAttemptStatus implements HotspotWireEnum {
    PENDING("pending"), RECEIVED("received"), FAILED("failed"), UNKNOWN("unknown");
    private final String value;
    ReceiptAttemptStatus(String value) { this.value = value; }
    public String value() { return value; }
}
