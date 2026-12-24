package org.wwz.ai.types.hotspot.enums;

public enum ReportKind implements HotspotWireEnum {
    DAILY("daily"), WEEKLY("weekly"), MONTHLY("monthly");
    private final String value;
    ReportKind(String value) { this.value = value; }
    public String value() { return value; }
}
