package org.wwz.ai.types.hotspot.enums;

public enum FetchRunStatus implements HotspotWireEnum {
    RUNNING("running"), OK("ok"), FAILED("failed"), SKIPPED("skipped");
    private final String value;
    FetchRunStatus(String value) { this.value = value; }
    public String value() { return value; }
}
