package org.wwz.ai.types.hotspot.enums;

public enum StoryRelation implements HotspotWireEnum {
    STORYLINE("storyline"), RELATED("related");
    private final String value;
    StoryRelation(String value) { this.value = value; }
    public String value() { return value; }
}
