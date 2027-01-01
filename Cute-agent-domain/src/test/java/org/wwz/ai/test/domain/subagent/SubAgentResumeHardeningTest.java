package org.wwz.ai.test.domain.subagent;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.memory.SessionContextChainService;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentContextFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 不加载 @Slf4j Agent 运行时类的纯逻辑校验（短 requestId / 上下文链追加契约）。
 */
public class SubAgentResumeHardeningTest {

    @Test
    public void childRequestIdShouldStayWithinColumnLimit() {
        String longAgentId = "abcdefghijklmnop";
        for (int i = 0; i < 20; i++) {
            String id = SubAgentContextFactory.newChildRequestId(longAgentId);
            Assert.assertTrue(id.length() <= 64);
            Assert.assertTrue(id.startsWith("sub:" + longAgentId + ":"));
        }
    }

    @Test
    public void appendedSnapshotLoadsBackByChildSession() {
        InMemoryContextChain chain = new InMemoryContextChain();
        List<Message> full = List.of(
                Message.userMessage("u1", null),
                Message.assistantMessage("a1", null));
        String sessionId = "sess-snap";
        String snapId = SubAgentContextFactory.newChildRequestId("agentsnap000001");
        Assert.assertTrue(chain.appendTurnMessages(sessionId, snapId, 1L, "sub_agent", full));

        List<Message> loaded = chain.loadReadyMessages(sessionId, "other-req");
        Assert.assertEquals(2, loaded.size());
        Assert.assertEquals("u1", loaded.get(0).getContent());
    }

    private static final class InMemoryContextChain implements SessionContextChainService {
        private final Map<String, List<Message>> store = new ConcurrentHashMap<>();

        @Override
        public List<Message> loadReadyMessages(String sessionId, String currentRequestId) {
            List<Message> msgs = store.get(sessionId);
            return msgs == null ? List.of() : new ArrayList<>(msgs);
        }

        @Override
        public boolean appendTurnMessages(String sessionId, String requestId, Long runId,
                                          String entryAgent, List<Message> messages) {
            store.compute(sessionId, (k, old) -> {
                List<Message> next = old == null ? new ArrayList<>() : new ArrayList<>(old);
                if (messages != null) {
                    next.addAll(messages);
                }
                return next;
            });
            return true;
        }

        @Override
        public String applyCompaction(String sessionId, String triggerRequestId, String compactRequestId,
                                      List<Message> original, List<Message> result, String strategy,
                                      int tokensBefore, int tokensAfter, int thresholdTokens,
                                      String modelName, String errorMessage) {
            store.put(sessionId, result == null ? new ArrayList<>() : new ArrayList<>(result));
            return compactRequestId;
        }
    }
}
