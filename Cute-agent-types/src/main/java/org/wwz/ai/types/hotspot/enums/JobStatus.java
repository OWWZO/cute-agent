package org.wwz.ai.types.hotspot.enums;

public enum JobStatus implements HotspotWireEnum {
    PENDING("pending"), RUNNING("running"), SUCCEEDED("succeeded"), FAILED("failed"), DEAD("dead");
    private final String value;
    JobStatus(String value) { this.value = value; }
    public String value() { return value; }
}
