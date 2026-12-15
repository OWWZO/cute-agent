package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.domain.agent.ledger.model.DialogueSessionUpsertRecord;
import org.wwz.ai.domain.agent.ledger.model.DialogueSessionView;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.SessionKind;
import org.wwz.ai.domain.agent.adapter.port.SubAgentSessionIdentity;
import org.wwz.ai.infrastructure.adapter.port.SubAgentSessionPortAdapter;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 子会话身份落库适配器测试：写入隐藏会话行、幂等、不进侧栏列表。
 */
public class SubAgentSessionPortAdapterTest {

    @Test
    public void shouldCreateHiddenSubAgentSession() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx =
                ExecutionLedgerFixtureFactory.newLedgerTestContext();
        SubAgentSessionPortAdapter adapter = new SubAgentSessionPortAdapter(ctx.writeRepository);

        adapter.ensureChildSession(SubAgentSessionIdentity.builder()
                .childSessionId("sub_agent-1").parentSessionId("parent-1")
                .userId("user-1").title("探索前端").subAgentType("code-executor").build());

        DialogueSession row = ctx.readRepository.querySessionEntity("sub_agent-1");
        Assert.assertNotNull(row);
        Assert.assertEquals(SessionKind.SUBAGENT.code(), row.getSessionKind());
        Assert.assertEquals("parent-1", row.getParentSessionId());
        Assert.assertEquals("user-1", row.getUserId());
        Assert.assertEquals("探索前端", row.getTitle());
        Assert.assertEquals("delegated", row.getTitleSource());
        Assert.assertEquals("code-executor", row.getSubAgentType());
    }

    @Test
    public void shouldFallBackToDefaultSourceWhenTaskDescriptionMissing() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx =
                ExecutionLedgerFixtureFactory.newLedgerTestContext();
        SubAgentSessionPortAdapter adapter = new SubAgentSessionPortAdapter(ctx.writeRepository);

        adapter.ensureChildSession(SubAgentSessionIdentity.builder()
                .childSessionId("sub_agent-blank").parentSessionId("parent-1")
                .userId("user-1").title(null).subAgentType("general-purpose").build());

        DialogueSession row = ctx.readRepository.querySessionEntity("sub_agent-blank");
        Assert.assertEquals("子智能体任务", row.getTitle());
        Assert.assertEquals("default", row.getTitleSource());
    }

    @Test
    public void shouldBeIdempotentAndNotResetRunCount() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx =
                ExecutionLedgerFixtureFactory.newLedgerTestContext();
        SubAgentSessionPortAdapter adapter = new SubAgentSessionPortAdapter(ctx.writeRepository);

        adapter.ensureChildSession(SubAgentSessionIdentity.builder()
                .childSessionId("sub_agent-2").parentSessionId("parent-1")
                .userId("user-1").title("首次").subAgentType("general-purpose").build());
        // 模拟子 run 启动：run_count 原子 +1
        LocalDateTime now = LocalDateTime.now();
        ctx.writeRepository.upsertSessionOnRunStart(DialogueSessionUpsertRecord.builder()
                .sessionId("sub_agent-2")
                .userId("user-1")
                .title("首次")
                .status(ExecutionLedgerConstants.STATUS_RUNNING)
                .startedAt(now)
                .lastActiveAt(now)
                .build());
        Assert.assertEquals(Integer.valueOf(1),
                ctx.readRepository.querySessionEntity("sub_agent-2").getRunCount());

        // 续跑再次确保身份：必须 no-op，不得重置计数或改写身份列
        adapter.ensureChildSession(SubAgentSessionIdentity.builder()
                .childSessionId("sub_agent-2").parentSessionId("parent-1")
                .userId("user-1").title("改名尝试").subAgentType("deep-search").build());

        DialogueSession row = ctx.readRepository.querySessionEntity("sub_agent-2");
        Assert.assertEquals(Integer.valueOf(1), row.getRunCount());
        Assert.assertEquals("首次", row.getTitle());
        Assert.assertEquals(SessionKind.SUBAGENT.code(), row.getSessionKind());
        Assert.assertEquals("parent-1", row.getParentSessionId());
        // 身份列不可被续跑覆盖：类型仍是首次落库的那个
        Assert.assertEquals("general-purpose", row.getSubAgentType());
    }

    @Test
    public void subAgentSessionShouldNotAppearInSidebarList() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx =
                ExecutionLedgerFixtureFactory.newLedgerTestContext();
        SubAgentSessionPortAdapter adapter = new SubAgentSessionPortAdapter(ctx.writeRepository);

        // 一个普通用户会话 + 一个子会话
        LocalDateTime now = LocalDateTime.now();
        ctx.writeRepository.upsertSession(DialogueSessionUpsertRecord.builder()
                .sessionId("session-user-1")
                .userId("user-1")
                .sessionKind(SessionKind.CONVERSATION.code())
                .title("用户会话")
                .status(ExecutionLedgerConstants.STATUS_RUNNING)
                .startedAt(now)
                .lastActiveAt(now)
                .build());
        adapter.ensureChildSession(SubAgentSessionIdentity.builder()
                .childSessionId("sub_agent-3").parentSessionId("session-user-1")
                .userId("user-1").title("子任务").subAgentType(null).build());

        List<DialogueSessionView> listed = ctx.readRepository.queryRecentSessions("user-1", 10);

        Assert.assertEquals(1, listed.size());
        Assert.assertEquals("session-user-1", listed.get(0).getSessionId());
        // 侧栏据此决定是否显示展开箭头：没有子会话时不显示。
        Assert.assertEquals(Integer.valueOf(1), listed.get(0).getSubSessionCount());
    }

    @Test
    public void shouldResolveUserIdFromPersistedSession() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx =
                ExecutionLedgerFixtureFactory.newLedgerTestContext();
        SubAgentSessionPortAdapter adapter = new SubAgentSessionPortAdapter(ctx.writeRepository);

        adapter.ensureChildSession(SubAgentSessionIdentity.builder()
                .childSessionId("sub_agent-owner").parentSessionId("parent-owner")
                .userId("user-owner").title("owner").subAgentType("general-purpose").build());

        Assert.assertEquals("user-owner", adapter.findSessionUserId("sub_agent-owner"));
        Assert.assertNull(adapter.findSessionUserId("missing-session"));
    }
}
