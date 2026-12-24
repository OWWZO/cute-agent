package org.wwz.ai.types.hotspot.enums;

public enum PublicationChannel implements HotspotWireEnum {
    NEWS("news"), X("x");
    private final String value;
    PublicationChannel(String value) { this.value = value; }
    public String value() { return value; }
}
