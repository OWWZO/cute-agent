package org.wwz.ai.types.hotspot.enums;

public enum EmbeddingKind implements HotspotWireEnum {
    ARTICLE("article"), FACT("fact"), STORY("story");
    private final String value;
    EmbeddingKind(String value) { this.value = value; }
    public String value() { return value; }
}
