package org.wwz.ai.test.domain.tasklist;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.cancel.PendingInjectMessage;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionAgentMailboxHub;
import org.wwz.ai.domain.agent.runtime.tool.common.planmode.TaskToolNames;

import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * SessionAgentMailboxHub 纯单元测试（避免 domain 侧 AgentContext/Slf4j 与 logback 冲突）。
 */
public class SendMessageMailboxTest {

    @After
    public void cleanup() {
        SessionAgentMailboxHub.clearAll();
    }

    @Test
    public void offerAndDrainQueue() {
        String session = "sess-mail";
        String agentId = "agent-1";
        SessionAgentMailboxHub.markActive(session, agentId, true);
        Assert.assertTrue(SessionAgentMailboxHub.isActive(session, agentId));

        int n = SessionAgentMailboxHub.offer(session, agentId, PendingInjectMessage.builder()
                .text("先只列目录")
                .source(PendingInjectMessage.SOURCE_COORDINATOR)
                .createdAtMs(System.currentTimeMillis())
                .build());
        Assert.assertEquals(1, n);

        ConcurrentLinkedQueue<PendingInjectMessage> q = SessionAgentMailboxHub.queue(session, agentId);
        Assert.assertEquals(1, q.size());
        Assert.assertEquals("先只列目录", q.poll().getText());
        Assert.assertEquals(PendingInjectMessage.SOURCE_COORDINATOR,
                PendingInjectMessage.builder()
                        .text("x")
                        .source(PendingInjectMessage.SOURCE_COORDINATOR)
                        .build()
                        .getSource());

        SessionAgentMailboxHub.markActive(session, agentId, false);
        Assert.assertFalse(SessionAgentMailboxHub.isActive(session, agentId));
    }

    @Test
    public void tryMarkActiveClaimsOnlyOnce() {
        String session = "sess-claim";
        String agentId = "agent-claim";

        Assert.assertTrue(SessionAgentMailboxHub.tryMarkActive(session, agentId));
        Assert.assertFalse("第二个并发启动必须被占位挡住",
                SessionAgentMailboxHub.tryMarkActive(session, agentId));
        Assert.assertTrue(SessionAgentMailboxHub.isActive(session, agentId));

        SessionAgentMailboxHub.markActive(session, agentId, false);
        Assert.assertTrue("上一次运行收尾后必须可以重新占位",
                SessionAgentMailboxHub.tryMarkActive(session, agentId));
    }

    @Test
    public void inactiveAfterMarkFalse() {
        SessionAgentMailboxHub.markActive("s", "a", true);
        SessionAgentMailboxHub.offer("s", "a", PendingInjectMessage.builder()
                .text("hi")
                .source(PendingInjectMessage.SOURCE_COORDINATOR)
                .createdAtMs(1L)
                .build());
        SessionAgentMailboxHub.markActive("s", "a", false);
        Assert.assertFalse(SessionAgentMailboxHub.isActive("s", "a"));
        Assert.assertEquals(0, SessionAgentMailboxHub.queue("s", "a").size());
    }

    @Test
    public void offerIsBounded() {
        for (int i = 0; i < 256; i++) {
            SessionAgentMailboxHub.offer("bounded", "a", PendingInjectMessage.builder()
                    .text("message-" + i)
                    .source(PendingInjectMessage.SOURCE_COORDINATOR)
                    .createdAtMs(System.currentTimeMillis())
                    .build());
        }

        Assert.assertEquals(-1, SessionAgentMailboxHub.offer("bounded", "a",
                PendingInjectMessage.builder()
                        .text("overflow")
                        .source(PendingInjectMessage.SOURCE_COORDINATOR)
                        .createdAtMs(System.currentTimeMillis())
                        .build()));
        Assert.assertEquals(256, SessionAgentMailboxHub.queue("bounded", "a").size());
    }

    @Test
    public void offerIsRejectedAfterMailboxClosed() {
        SessionAgentMailboxHub.markActive("closed", "a", true);
        SessionAgentMailboxHub.markActive("closed", "a", false);

        int result = SessionAgentMailboxHub.offer("closed", "a", PendingInjectMessage.builder()
                .text("late guidance")
                .source(PendingInjectMessage.SOURCE_COORDINATOR)
                .createdAtMs(System.currentTimeMillis())
                .build());

        // 关闭后必须拒收，不能在 createIfAbsent 出来的新队列里留下永远没人消费的消息。
        Assert.assertEquals(SessionAgentMailboxHub.MAILBOX_CLOSED, result);
        Assert.assertEquals(0, SessionAgentMailboxHub.queue("closed", "a").size());
    }

    @Test
    public void markActiveTrueReopensClosedMailbox() {
        SessionAgentMailboxHub.markActive("reopen", "a", true);
        SessionAgentMailboxHub.markActive("reopen", "a", false);
        SessionAgentMailboxHub.markActive("reopen", "a", true);

        int result = SessionAgentMailboxHub.offer("reopen", "a", PendingInjectMessage.builder()
                .text("resume guidance")
                .source(PendingInjectMessage.SOURCE_COORDINATOR)
                .createdAtMs(System.currentTimeMillis())
                .build());

        Assert.assertEquals(1, result);
    }

    @Test
    public void toolNameConstant() {
        Assert.assertEquals("send_message", TaskToolNames.SEND_MESSAGE);
    }
}
