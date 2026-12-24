package org.wwz.ai.types.hotspot.enums;

public enum DeliveryStatus implements HotspotWireEnum {
    PENDING("pending"), SENDING("sending"), SENT("sent"),
    FAILED("failed"), UNKNOWN("unknown"), SKIPPED("skipped");
    private final String value;
    DeliveryStatus(String value) { this.value = value; }
    public String value() { return value; }
}
