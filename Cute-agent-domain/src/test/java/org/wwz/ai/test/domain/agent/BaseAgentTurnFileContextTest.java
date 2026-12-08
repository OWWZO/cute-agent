package org.wwz.ai.test.domain.agent;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.agent.BaseAgent;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;

import java.util.List;

/**
 * 附件清单必须位于本轮用户 query 之前，并保持 model-only 分类。
 */
public class BaseAgentTurnFileContextTest {

    @Test
    public void injectsFileContextBeforeUserQuery() {
        AgentContext context = AgentContext.builder()
                .requestId("req-file-context")
                .sessionId("session-file-context")
                .turnFileContext("<system-reminder>file context</system-reminder>")
                .build();
        TestAgent agent = new TestAgent(context);
        agent.setMaxSteps(0);

        agent.run("看看这两个文件");

        List<Message> messages = agent.getMemory().getMessages();
        Assert.assertEquals(2, messages.size());
        Assert.assertEquals(RoleType.USER, messages.get(0).getRole());
        Assert.assertTrue(Boolean.TRUE.equals(messages.get(0).getModelOnly()));
        Assert.assertEquals(Message.MODEL_ONLY_KIND_FILE_CONTEXT,
                messages.get(0).getModelOnlyKind());
        Assert.assertTrue(messages.get(0).getContent().contains("file context"));
        Assert.assertEquals("看看这两个文件", messages.get(1).getContent());
        Assert.assertFalse(Boolean.TRUE.equals(messages.get(1).getModelOnly()));
    }

    @Test
    public void injectsAfterHydratedWorkingMemory() {
        Message previous = Message.userMessage("上一轮问题", null);
        AgentContext context = AgentContext.builder()
                .requestId("req-file-context-history")
                .sessionId("session-file-context-history")
                .workingMemoryMessages(List.of(previous))
                .turnFileContext("<system-reminder>file context</system-reminder>")
                .build();
        TestAgent agent = new TestAgent(context);
        agent.setMaxSteps(0);

        agent.run("继续看附件");

        List<Message> messages = agent.getMemory().getMessages();
        Assert.assertEquals(3, messages.size());
        Assert.assertEquals("上一轮问题", messages.get(0).getContent());
        Assert.assertEquals(Message.MODEL_ONLY_KIND_FILE_CONTEXT,
                messages.get(1).getModelOnlyKind());
        Assert.assertEquals("继续看附件", messages.get(2).getContent());
    }

    @Test
    public void doesNotInjectWhenNoFilesWereUploaded() {
        AgentContext context = AgentContext.builder()
                .requestId("req-no-file-context")
                .sessionId("session-no-file-context")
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
