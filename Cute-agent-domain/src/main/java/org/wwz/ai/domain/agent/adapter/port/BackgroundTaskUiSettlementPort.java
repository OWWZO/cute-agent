package org.wwz.ai.domain.agent.adapter.port;

/**
 * 后台任务终态的 UI 投递端口。
 * <p>只负责实时更新父工具卡，不生成结果、不改变主 run 状态。</p>
 */
public interface BackgroundTaskUiSettlementPort {

    void publishSettled(BackgroundTaskUiSettlementEvent event);
}
