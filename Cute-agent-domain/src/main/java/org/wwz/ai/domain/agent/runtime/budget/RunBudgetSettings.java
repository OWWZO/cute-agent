package org.wwz.ai.domain.agent.runtime.budget;

import lombok.Builder;
import lombok.Value;

/**
 * run 预算的装配参数。domain 侧只认这个不可变值对象，不依赖 Spring 配置类。
 *
 * <p>默认不启用；启用但所有上限都为 0 时同样不挂载预算，
 * 避免产生一个"什么都不限制"的空预算对象掩盖配置错误。</p>
 */
@Value
@Builder
public class RunBudgetSettings {

    boolean enabled;
    int maxTotalTokens;
    int maxToolCalls;
    int maxWallSeconds;
    double softRatio;
    int spawnReservationTokens;

    public static RunBudgetSettings disabled() {
        return RunBudgetSettings.builder().enabled(false).build();
    }

    /** 只有显式启用且至少配置了一项上限时才创建预算。 */
    public RunBudget toRunBudget() {
        if (!enabled) {
            return null;
        }
        if (maxTotalTokens <= 0 && maxToolCalls <= 0 && maxWallSeconds <= 0) {
            return null;
        }
        return RunBudget.create(
                maxTotalTokens,
                maxWallSeconds <= 0 ? null : maxWallSeconds * 1000,
                maxToolCalls,
                null,
                softRatio,
                spawnReservationTokens);
    }
}
