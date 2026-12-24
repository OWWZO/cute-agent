package org.wwz.ai.types.hotspot.enums;

public enum BodyMode implements HotspotWireEnum {
    FULL("full"), SUMMARY("summary");
    private final String value;
    BodyMode(String value) { this.value = value; }
    public String value() { return value; }
}
