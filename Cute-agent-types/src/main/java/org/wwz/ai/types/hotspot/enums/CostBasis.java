package org.wwz.ai.types.hotspot.enums;

public enum CostBasis implements HotspotWireEnum {
    ACTUAL("actual"), ESTIMATED("estimated");
    private final String value;
    CostBasis(String value) { this.value = value; }
    public String value() { return value; }
}
