package org.wwz.ai.types.hotspot.enums;

public enum AnalysisOrigin implements HotspotWireEnum {
    MODEL("model"), REPLAY("replay"), RULE("rule");
    private final String value;
    AnalysisOrigin(String value) { this.value = value; }
    public String value() { return value; }
}
