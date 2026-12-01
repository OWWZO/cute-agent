package org.wwz.ai.domain.agent.ledger.model;

/**
 * 会话树节点需要的最新 run 展示信息。
 * <p>状态、错误码和失败阶段必须来自同一次 latest-run 查询，避免同一请求内
 * 多次读取导致快照不一致，也避免重复 SQL。</p>
 */
public record LatestRunSnapshot(Integer status, String errorCode, String failureStage) {
}
