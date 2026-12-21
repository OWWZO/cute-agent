package org.wwz.ai.test.domain.budget;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.budget.RunBudget;
import org.wwz.ai.domain.agent.runtime.budget.RunBudgetSettings;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentContextFactory;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;

/**
 * 预算必须真的挂到 run 上：装配参数 -> 主上下文 -> 子 Agent 共享同一实例。
 *
 * <p>这组测试锁住的是「配置生效」而不是「RunBudget 自身算得对」，
 * 后者已由 {@code RunBudgetFinalizationTest} 覆盖。</p>
 */
public class RunBudgetWiringTest {

    @Test
    public void settingsCreateBudgetOnlyWhenEnabledWithAtLeastOneLimit() {
        Assert.assertNull(RunBudgetSettings.builder().enabled(false).maxTotalTokens(1_000).build()
                .toRunBudget());
        Assert.assertNull(RunBudgetSettings.builder().enabled(true).build().toRunBudget());

        RunBudget budget = RunBudgetSettings.builder()
                .enabled(true)
                .maxTotalTokens(100_000)
                .maxToolCalls(40)
                .maxWallSeconds(600)
                .spawnReservationTokens(20_000)
                .build()
                .toRunBudget();

        Assert.assertNotNull(budget);
        Assert.assertEquals(20_000, budget.getSpawnReservationTokens());
    }

    @Test
    public void wallSecondsAreConvertedToMillis() {
        RunBudget budget = RunBudgetSettings.builder()
                .enabled(true)
                .maxWallSeconds(60)
                .build()
                .toRunBudget();

        // 快照暴露的是软上限（默认 80%），硬上限只在内部判定使用。
        Assert.assertEquals(48_000L, budget.snapshot().get("softWallMs"));
    }

    @Test
    public void subAgentSharesParentBudgetInstance() {
        RunBudget budget = RunBudget.create(100_000, 600_000, 40, 20, 0.8, 20_000);
        AgentContext parent = AgentContext.builder()
                .requestId("req-budget-wiring")
                .sessionId("session-budget-wiring")
                .rootSessionId("session-budget-wiring")
                .userId("user-budget")
                .build();
        parent.setRunBudget(budget);
        parent.setToolCollection(new ToolCollection());

        AgentContext child = SubAgentContextFactory.create(
                parent,
                "child prompt",
                "child description",
                new ToolCollection(),
                "child-agent",
                "general-purpose");

        Assert.assertSame(budget, child.getRunBudget());
    }

    @Test
    public void reservationRejectsOverSellAndReturnsOnRelease() {
        RunBudget budget = RunBudget.create(50_000, null, null, null, 0.8, 20_000);

        Assert.assertTrue(budget.tryReserveTokens(20_000));
        Assert.assertTrue(budget.tryReserveTokens(20_000));
        Assert.assertFalse("第三次派发必须被剩余额度拒绝", budget.tryReserveTokens(20_000));

        budget.releaseReservation(20_000);
        Assert.assertTrue("归还预扣后应重新放行", budget.tryReserveTokens(20_000));
    }

    @Test
    public void reservationCountsRealUsageAgainstRemainingBudget() {
        RunBudget budget = RunBudget.create(50_000, null, null, null, 0.8, 20_000);
        budget.recordTokens(35_000);

        Assert.assertFalse("已用 3.5 万时不应再预扣 2 万", budget.tryReserveTokens(20_000));
        Assert.assertEquals(0, budget.getReservedTokens());
    }

    @Test
    public void reservationIsNoopWithoutTokenLimit() {
        RunBudget budget = RunBudget.create(null, null, 10, null);

        Assert.assertTrue(budget.tryReserveTokens(1_000_000));
        Assert.assertEquals(0, budget.getReservedTokens());
    }
}
