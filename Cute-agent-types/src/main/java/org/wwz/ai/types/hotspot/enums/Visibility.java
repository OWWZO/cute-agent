package org.wwz.ai.types.hotspot.enums;

public enum Visibility implements HotspotWireEnum {
    PUBLIC("public"), SUMMARY_ONLY("summary-only"), WITHDRAWN("withdrawn");
    private final String value;
    Visibility(String value) { this.value = value; }
    public String value() { return value; }
}
