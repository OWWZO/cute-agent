package org.wwz.ai.types.hotspot.enums;

public enum SelectBenchGold implements HotspotWireEnum {
    SELECT("select"), REJECT("reject"), EITHER("either");
    private final String value;
    SelectBenchGold(String value) { this.value = value; }
    public String value() { return value; }
}
