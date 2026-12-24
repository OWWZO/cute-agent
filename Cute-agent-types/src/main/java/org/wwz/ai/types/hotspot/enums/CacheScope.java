package org.wwz.ai.types.hotspot.enums;

public enum CacheScope implements HotspotWireEnum {
    ALL("all"), LISTS("lists"), STORIES("stories"), REPORTS("reports"), SOURCES("sources"), SETTINGS("settings");
    private final String value;
    CacheScope(String value) { this.value = value; }
    public String value() { return value; }
}
