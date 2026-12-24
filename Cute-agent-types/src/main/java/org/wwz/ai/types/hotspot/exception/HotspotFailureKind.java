package org.wwz.ai.types.hotspot.exception;

/**
 * 付费调用与任务失败分类，取值与 AIHOT receipt 失败口径一致。
 */
public enum HotspotFailureKind {
    OFF,
    BUDGET,
    BUSY,
    OUTAGE,
    UNKNOWN,
    REFUSED,
    UNUSABLE,
    OTHER
}
