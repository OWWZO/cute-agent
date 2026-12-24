package org.wwz.ai.types.hotspot.enums;

public enum ReceiptStatus implements HotspotWireEnum {
    PENDING("pending"), RECEIVED("received"), COMPLETED("completed"), FAILED("failed"), UNKNOWN("unknown");
    private final String value;
    ReceiptStatus(String value) { this.value = value; }
    public String value() { return value; }
}
