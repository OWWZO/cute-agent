package org.wwz.ai.types.hotspot.enums;

public enum TranslationOutcome implements HotspotWireEnum {
    TRANSLATED("translated"), PARTIAL("partial"), SKIPPED("skipped"), FAILED("failed");
    private final String value;
    TranslationOutcome(String value) { this.value = value; }
    public String value() { return value; }
}
