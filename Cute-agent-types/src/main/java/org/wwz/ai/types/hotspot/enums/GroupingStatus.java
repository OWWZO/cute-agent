package org.wwz.ai.types.hotspot.enums;

public enum GroupingStatus implements HotspotWireEnum {
    PENDING("pending"), COMPLETE("complete"), FAILED("failed");
    private final String value;
    GroupingStatus(String value) { this.value = value; }
    public String value() { return value; }
}
