package org.wwz.ai.types.hotspot.enums;

public enum FactRole implements HotspotWireEnum {
    PRIMARY("primary"), REPORT("report"), MENTION("mention");
    private final String value;
    FactRole(String value) { this.value = value; }
    public String value() { return value; }
}
