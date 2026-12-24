package org.wwz.ai.types.hotspot.enums;

public enum TranslationOrigin implements HotspotWireEnum {
    MODEL("model"), REPLAY("replay"), SOURCE("source");
    private final String value;
    TranslationOrigin(String value) { this.value = value; }
    public String value() { return value; }
}
