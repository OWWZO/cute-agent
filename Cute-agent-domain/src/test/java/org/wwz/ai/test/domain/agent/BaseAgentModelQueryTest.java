package org.wwz.ai.test.domain.agent;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.agent.BaseAgent;
import org.wwz.ai.domain.agent.runtime.dto.Message;

import java.util.List;

/**
 * 模型可见 query 必须原位使用 asset token，不能再额外注入平行附件清单。
 */
public class BaseAgentModelQueryTest {

    @Test
    public void usesExpandedModelQueryAsUserMessage() {
        AgentContext context = AgentContext.builder()
                .requestId("req-model-query")
                .sessionId("session-model-query")
                .query("首页 [Image #1] 改成苹果风")
                .modelQuery("首页 [asset:1 kind=image name=\"home.png\""
                        + " path=\"attachments/a/home.png\" mime=\"image/png\" size=12] 改成苹果风")
                .build();
        TestAgent agent = new TestAgent(context);
        agent.setMaxSteps(0);

        agent.run("首页 [Image #1] 改成苹果风");

        List<Message> messages = agent.getMemory().getMessages();
        Assert.assertEquals(1, messages.size());
        Assert.assertFalse(Boolean.TRUE.equals(messages.get(0).getModelOnly()));
        Assert.assertTrue(messages.get(0).getContent().contains(
                "[asset:1 kind=image name=\"home.png\""));
    }

    @Test
    public void keepsExpandedWorkingMemoryOrderWithoutLegacyFileContextMessage() {
        Message previous = Message.userMessage("上一轮问题", null);
        AgentContext context = AgentContext.builder()
                .requestId("req-model-query-history")
                .sessionId("session-model-query-history")
                .workingMemoryMessages(List.of(previous))
                .query("继续看 [File #2]")
                .modelQuery("继续看 [asset:2 kind=file name=\"a.pdf\""
                        + " path=\"attachments/b/a.pdf\" mime=\"application/pdf\" size=10]")
                .build();
        TestAgent agent = new TestAgent(context);
        agent.setMaxSteps(0);

        agent.run("继续看 [File #2]");

        List<Message> messages = agent.getMemory().getMessages();
        Assert.assertEquals(2, messages.size());
        Assert.assertEquals("上一轮问题", messages.get(0).getContent());
        Assert.assertTrue(messages.get(1).getContent().startsWith("继续看 [asset:2"));
    }

    @Test
    public void usesRawQueryWhenNoAttachmentWasUploaded() {
        AgentContext context = AgentContext.builder()
                .requestId("req-model-query-plain")
                .sessionId("session-model-query-plain")
                .query("普通问题")
                .modelQuery("普通问题")
                .build();
        TestAgent agent = new TestAgent(context);
        agent.setMaxSteps(0);

        agent.run("普通问题");

        List<Message> messages = agent.getMemory().getMessages();
        Assert.assertEquals(1, messages.size());
        Assert.assertEquals("普通问题", messages.get(0).getContent());
    }

    private static final class TestAgent extends BaseAgent {

        private TestAgent(AgentContext context) {
            setContext(context);
        }

        @Override
        public String step() {
            return "noop";
        }
    }
}
