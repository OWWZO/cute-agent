package org.wwz.ai.types.hotspot.enums;

public enum StoryOrigin implements HotspotWireEnum {
    MODEL("model"), REPLAY("replay"), MANUAL("manual");
    private final String value;
    StoryOrigin(String value) { this.value = value; }
    public String value() { return value; }
}
