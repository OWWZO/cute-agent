package org.wwz.ai.types.hotspot.enums;

public enum FeedbackStatus implements HotspotWireEnum {
    NEW("new"), TRIAGED("triaged"), REPLIED("replied"), RESOLVED("resolved"), SPAM("spam");
    private final String value;
    FeedbackStatus(String value) { this.value = value; }
    public String value() { return value; }
}
