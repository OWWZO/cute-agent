package org.wwz.ai.types.hotspot.enums;

public enum FeedbackKind implements HotspotWireEnum {
    BUG("bug"), SUGGESTION("suggestion"), QUESTION("question"), OTHER("other");
    private final String value;
    FeedbackKind(String value) { this.value = value; }
    public String value() { return value; }
}
