package org.wwz.ai.types.hotspot.enums;

public enum NotifyPurpose implements HotspotWireEnum {
    CONTENT("content"), ALERT("alert"), FEEDBACK("feedback");
    private final String value;
    NotifyPurpose(String value) { this.value = value; }
    public String value() { return value; }
}
