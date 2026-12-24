package org.wwz.ai.types.hotspot.enums;

public enum ParticipationMode implements HotspotWireEnum {
    EDITORIAL("editorial"), HOT_SIGNAL("hot_signal"), ISOLATED("isolated");
    private final String value;
    ParticipationMode(String value) { this.value = value; }
    public String value() { return value; }
}
