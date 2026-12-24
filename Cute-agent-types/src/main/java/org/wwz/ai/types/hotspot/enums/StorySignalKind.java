package org.wwz.ai.types.hotspot.enums;

public enum StorySignalKind implements HotspotWireEnum {
    EDITORIAL("editorial"), SIGNAL("signal");
    private final String value;
    StorySignalKind(String value) { this.value = value; }
    public String value() { return value; }
}
