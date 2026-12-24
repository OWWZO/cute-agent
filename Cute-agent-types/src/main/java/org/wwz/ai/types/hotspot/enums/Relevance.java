package org.wwz.ai.types.hotspot.enums;

public enum Relevance implements HotspotWireEnum {
    PASS("pass"), BLOCK("block"), UNKNOWN("unknown");
    private final String value;
    Relevance(String value) { this.value = value; }
    public String value() { return value; }
}
