package org.wwz.ai.test.domain.subagent;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentReadyGate;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentResult;

import java.util.concurrent.TimeUnit;

/**
 * 后台子 Agent 就绪闸门：ACK 只能发生在子会话身份落库与绑定完成之后。
 */
public class SubAgentReadyGateTest {

    @Test
    public void markReadyUnblocksAwait() throws Exception {
        SubAgentReadyGate gate = new SubAgentReadyGate();
        Assert.assertFalse(gate.isReady());

        gate.markReady();

        Assert.assertTrue(gate.isReady());
        gate.await(50, TimeUnit.MILLISECONDS);
    }

    @Test
    public void failurePreservesStructuredChildResult() {
        SubAgentReadyGate gate = new SubAgentReadyGate();
        SubAgentResult failure = SubAgentResult.builder()
                .status(SubAgentResult.STATUS_FAILED)
                .errorCode("CHILD_SESSION_PERSIST_FAILED")
                .errorMsg("子会话身份落库失败")
                .build();

        gate.fail(new SubAgentReadyGate.SubAgentStartFailure(failure));

        Assert.assertFalse(gate.isReady());
        try {
            gate.await(50, TimeUnit.MILLISECONDS);
            Assert.fail("失败后的 gate 不允许继续放行 ACK");
        } catch (SubAgentReadyGate.SubAgentStartFailure e) {
            Assert.assertEquals("CHILD_SESSION_PERSIST_FAILED", e.errorCode());
            Assert.assertTrue(e.getMessage().contains("落库失败"));
            Assert.assertSame(failure, e.result());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            Assert.fail("不应以中断结束：" + e.getMessage());
        }
    }

    @Test
    public void awaitTimesOutWithoutHangingParentTurn() {
        SubAgentReadyGate gate = new SubAgentReadyGate();

        try {
            gate.await(10, TimeUnit.MILLISECONDS);
            Assert.fail("未就绪的子 Agent 不能在超时后返回成功");
        } catch (SubAgentReadyGate.SubAgentStartFailure e) {
            Assert.assertEquals("READY_TIMEOUT", e.errorCode());
            Assert.assertTrue(e.getMessage().contains("超时"));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            Assert.fail("不应以中断结束：" + e.getMessage());
        }
    }

    @Test
    public void rejectIfUnresolvedFailsOnlyIncompleteResults() {
        SubAgentReadyGate gate = new SubAgentReadyGate();
        SubAgentResult failed = SubAgentResult.builder()
                .status(SubAgentResult.STATUS_FAILED)
                .errorCode("INVALID_PROMPT")
                .errorMsg("prompt 不能为空")
                .build();

        gate.rejectIfUnresolved(failed);
        Assert.assertFalse(gate.isReady());

        SubAgentReadyGate readyGate = new SubAgentReadyGate();
        readyGate.markReady();
        readyGate.rejectIfUnresolved(failed);
        Assert.assertTrue(readyGate.isReady());
    }
}
