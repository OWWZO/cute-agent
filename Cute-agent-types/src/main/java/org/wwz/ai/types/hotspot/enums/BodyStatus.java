package org.wwz.ai.types.hotspot.enums;

public enum BodyStatus implements HotspotWireEnum {
    PENDING("pending"), OK("ok"), UNCONFIRMED("unconfirmed"), NONE("none");
    private final String value;
    BodyStatus(String value) { this.value = value; }
    public String value() { return value; }
}
