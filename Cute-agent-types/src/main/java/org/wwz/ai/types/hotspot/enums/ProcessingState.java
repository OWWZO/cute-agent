package org.wwz.ai.types.hotspot.enums;

public enum ProcessingState implements HotspotWireEnum {
    NEW("new"), ANALYZED("analyzed"), SKIPPED("skipped"), FAILED("failed"), BLOCKED("blocked");
    private final String value;
    ProcessingState(String value) { this.value = value; }
    public String value() { return value; }
}
