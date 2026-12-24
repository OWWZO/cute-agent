package org.wwz.ai.types.hotspot.enums;

public enum NotifyKind implements HotspotWireEnum {
    FEISHU_WEBHOOK("feishu_webhook"), FEISHU_CHAT("feishu_chat"),
    LOG("log"), DINGTALK_WEBHOOK("dingtalk_webhook");
    private final String value;
    NotifyKind(String value) { this.value = value; }
    public String value() { return value; }
}
