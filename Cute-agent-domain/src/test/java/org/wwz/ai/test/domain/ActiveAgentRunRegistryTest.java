package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.adapter.port.AgentMessageStream;
import org.wwz.ai.domain.agent.runtime.cancel.ActiveAgentRunRegistry;
import org.wwz.ai.domain.agent.runtime.cancel.RunCancellation;
import org.wwz.ai.types.agent.exception.AgentConcurrentRunException;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * 活跃 Agent run 与观察流绑定关系的回归测试。
 */
public class ActiveAgentRunRegistryTest {

    @Test
    public void onAbortMustBeImplementedExplicitly() throws Exception {
        Method onAbort = AgentMessageStream.class.getMethod("onAbort", Runnable.class);
        Assert.assertTrue("onAbort 不得再有静默空默认实现，否则漏实现会永久挂住已断开的流",
                Modifier.isAbstract(onAbort.getModifiers()));
    }

    @Test
    public void shouldDetachStreamWithoutCancellingRunWhenClientDisconnects() {
        ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
        registry.begin("req-disconnect", "session-1", "user-1");
        AbortableStream stream = new AbortableStream();

        registry.bindStream("req-disconnect", stream);
        stream.abort();

        ActiveAgentRunRegistry.ActiveRun run = registry.find("req-disconnect").orElseThrow();
        Assert.assertFalse("客户端断开不应取消后台 run", run.getCancellation().isCancelled());
        Assert.assertNull("客户端断开后应解绑观察流", run.getStream());
    }

    @Test
    public void shouldNotLetOldStreamAbortDetachNewStream() {
        ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
        registry.begin("req-rebind", "session-1", "user-1");
        AbortableStream oldStream = new AbortableStream();
        AbortableStream newStream = new AbortableStream();

        registry.bindStream("req-rebind", oldStream);
        registry.bindStream("req-rebind", newStream);
        oldStream.abort();

        Assert.assertSame("旧连接断开不应清理新连接", newStream,
                registry.find("req-rebind").orElseThrow().getStream());
    }

    @Test
    public void shouldCancelRunWhenUserExplicitlyStops() {
        ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
        registry.begin("req-stop", "session-1", "user-1");

        Assert.assertTrue(registry.cancel("req-stop", RunCancellation.REASON_USER_STOP));
        Assert.assertTrue("显式停止仍应取消后台 run", registry.isCancelled("req-stop"));
    }

    @Test
    public void shouldAllowConcurrentRunsForSameUserAcrossSessions() {
        ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
        registry.begin("req-a", "session-a", "user-1");
        registry.begin("req-b", "session-b", "user-1");

        Assert.assertEquals("req-a", registry.findBySessionId("session-a").orElseThrow().getRequestId());
        Assert.assertEquals("req-b", registry.findBySessionId("session-b").orElseThrow().getRequestId());
        Assert.assertFalse(registry.find("req-a").orElseThrow().getCancellation().isCancelled());
        Assert.assertFalse(registry.find("req-b").orElseThrow().getCancellation().isCancelled());
    }

    @Test
    public void shouldRejectSecondRunForSameSession() {
        ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
        registry.begin("req-a", "session-a", "user-1");

        try {
            registry.begin("req-b", "session-a", "user-1");
            Assert.fail("同一 session 第二路 run 应被拒绝");
        } catch (AgentConcurrentRunException e) {
            Assert.assertEquals("req-a", e.getActiveRequestId());
            Assert.assertEquals("session-a", e.getActiveSessionId());
            Assert.assertTrue(e.getMessage().contains("已有任务"));
        }

        Assert.assertTrue(registry.find("req-a").isPresent());
        Assert.assertFalse(registry.find("req-b").isPresent());
        Assert.assertEquals("req-a", registry.findBySessionId("session-a").orElseThrow().getRequestId());
    }

    @Test
    public void shouldAllowAnotherUserConcurrently() {
        ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
        registry.begin("req-a", "session-a", "user-1");
        registry.begin("req-b", "session-b", "user-2");

        Assert.assertTrue(registry.find("req-a").isPresent());
        Assert.assertTrue(registry.find("req-b").isPresent());
    }

    @Test
    public void shouldAllowNewRunAfterEnd() {
        ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
        registry.begin("req-a", "session-a", "user-1");
        registry.end("req-a");
        registry.begin("req-b", "session-a", "user-1");

        Assert.assertFalse(registry.find("req-a").isPresent());
        Assert.assertEquals("req-b", registry.find("req-b").orElseThrow().getRequestId());
        Assert.assertEquals("req-b", registry.findBySessionId("session-a").orElseThrow().getRequestId());
    }

    @Test
    public void compactionClaimBlocksNewRunAndSecondCompaction() {
        ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
        Assert.assertTrue(registry.tryBeginCompaction("session-a", "compact-1"));
        // 双击第二次压缩占不到位
        Assert.assertFalse(registry.tryBeginCompaction("session-a", "compact-2"));
        // 占位期间新 run 被拒（ingress 据此排队），且压缩不伪装成活跃 run
        Assert.assertThrows(AgentConcurrentRunException.class,
                () -> registry.begin("req-new", "session-a", "user-1"));
        Assert.assertFalse(registry.findBySessionId("session-a").isPresent());
        Assert.assertTrue(registry.isCompacting("session-a"));
        registry.endCompaction("session-a", "compact-1");
        Assert.assertFalse(registry.isCompacting("session-a"));
        registry.begin("req-new", "session-a", "user-1");
    }

    @Test
    public void compactionClaimRejectedWhileRunActive() {
        ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
        registry.begin("req-a", "session-a", "user-1");
        Assert.assertFalse(registry.tryBeginCompaction("session-a", "compact-1"));
        registry.end("req-a");
        Assert.assertTrue(registry.tryBeginCompaction("session-a", "compact-1"));
        // 迟到释放不误删后一轮占位
        registry.endCompaction("session-a", "compact-other");
        Assert.assertTrue(registry.isCompacting("session-a"));
        registry.endCompaction("session-a", "compact-1");
    }

    private static class AbortableStream implements AgentMessageStream {

        private Runnable abortHandler;

        @Override
        public void send(Object payload) {
        }

        @Override
        public void complete() {
        }

        @Override
        public void completeWithError(Throwable throwable) {
        }

        @Override
        public void onAbort(Runnable abortHandler) {
            this.abortHandler = abortHandler;
        }

        private void abort() {
            if (abortHandler != null) {
                abortHandler.run();
            }
        }
    }
}
