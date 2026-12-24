package org.wwz.ai.types.hotspot.enums;

public enum SourceKind implements HotspotWireEnum {
    RSS("rss"), WEB_LIST("web_list"), JSON_LIST("json_list"),
    X_SEARCH("x_search"), MP_ACCOUNT("mp_account"), EXTERNAL("external");
    private final String value;
    SourceKind(String value) { this.value = value; }
    public String value() { return value; }
}
