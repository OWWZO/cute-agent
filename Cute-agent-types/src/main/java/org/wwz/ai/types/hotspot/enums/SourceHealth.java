package org.wwz.ai.types.hotspot.enums;

public enum SourceHealth implements HotspotWireEnum {
    OK("ok"), DEGRADED("degraded"), FAILING("failing"), PAUSED("paused"), UNKNOWN("unknown");
    private final String value;
    SourceHealth(String value) { this.value = value; }
    public String value() { return value; }
}
