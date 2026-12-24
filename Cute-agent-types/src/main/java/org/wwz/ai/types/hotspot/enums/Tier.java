package org.wwz.ai.types.hotspot.enums;

public enum Tier implements HotspotWireEnum {
    T1("T1"), T1_5("T1_5"), T2("T2"), EXCLUDE_MP("EXCLUDE_MP");
    private final String value;
    Tier(String value) { this.value = value; }
    public String value() { return value; }
}
