package org.wwz.ai.types.hotspot.enums;

public enum LedgerOp implements HotspotWireEnum {
    UPSERT("upsert"), REMOVE("remove");
    private final String value;
    LedgerOp(String value) { this.value = value; }
    public String value() { return value; }
}
