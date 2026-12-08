package org.wwz.ai.domain.agent.runtime.settlement;

/**
 * run 终态结算：由独立执行器写，不依赖 worker 线程是否退出。
 * <p>所有步骤幂等，正常收尾 / 停止结算 / 看门狗可以重复调用。</p>
 */
public interface RunSettlementService {

    /** 提交异步结算；调用方立即返回。 */
    void settle(SettlementRequest request);

    /** 同步结算；供看门狗与需要立即生效的场景使用。 */
    void settleNow(SettlementRequest request);
}
