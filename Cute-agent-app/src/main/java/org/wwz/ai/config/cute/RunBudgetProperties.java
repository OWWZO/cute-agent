package org.wwz.ai.config.cute;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * run 级预算配置（{@code autobots.autoagent.run-budget.*}）。
 *
 * <p>默认关闭：挂载预算会改变长任务的收尾时机，必须先由部署方显式开启。
 * 所有上限为 0 表示不限，但仍会记录用量快照。</p>
 */
@Data
@ConfigurationProperties(prefix = "autobots.autoagent.run-budget")
public class RunBudgetProperties {

    private boolean enabled = false;

    /** 单个 run（含全部子 Agent）允许的 LLM token 总量。 */
    private int maxTotalTokens;

    /** 单个 run 允许的工具调用次数。 */
    private int maxToolCalls;

    /** 单个 run 的墙钟上限，单位秒。 */
    private int maxWallSeconds;

    /** 达到该比例后进入收尾轮：停止探索，只产出最终答案。 */
    private double softRatio = 0.8;

    /** 每次派发子 Agent 预扣的 token 数，用于串行 spawn 的费用闸门。 */
    private int spawnReservationTokens = 20_000;
}
