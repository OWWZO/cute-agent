package org.wwz.ai.types.hotspot.enums;

public enum ReceiptAttemptOrigin implements HotspotWireEnum {
    LIVE("live"), REPLAY("replay"), IMPORTED("imported");
    private final String value;
    ReceiptAttemptOrigin(String value) { this.value = value; }
    public String value() { return value; }
}
