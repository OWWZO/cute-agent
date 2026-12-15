package org.wwz.ai.trigger.http.agent;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.application.agent.conversation.ConversationTurnReplay;
import org.wwz.ai.application.agent.conversation.ConversationTurnReplayApplicationService;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.types.agent.user.UserRequestContext;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicInteger;

public class AgentConversationProjectionControllerReplayTest {

    private AgentConversationProjectionController controller;
    private ConversationTurnReplayApplicationService replayService;
    private ConversationTurnReplay replay;
    private final AtomicInteger queryCount = new AtomicInteger();

    @Before
    public void setUp() throws Exception {
        controller = new AgentConversationProjectionController();
        replayService = new ConversationTurnReplayApplicationService(null, null) {
            @Override
            public ConversationTurnReplay query(String sessionId, String turnId) {
                queryCount.incrementAndGet();
                return replay;
            }
        };
        ConversationSessionAuthorizationService authorizationService =
                new ConversationSessionAuthorizationService(null, null, null) {
                    @Override
                    public DialogueSession ensureExistingSessionAccessible(
                            String userId, String sessionId) {
                        return null;
                    }
                };
        inject("conversationSessionAuthorizationService",
                authorizationService);
        inject("conversationTurnReplayApplicationService", replayService);
        inject("eventPublisher", (ApplicationEventPublisher) event -> { });
        UserRequestContext.bind("user-1");
    }

    @After
    public void tearDown() {
        UserRequestContext.clear();
    }

    @Test
    public void returnsReplayTreeForAuthorizedSession() {
        replay = ConversationTurnReplay.builder()
                .protocolVersion("3.0")
                .sessionId("session-1")
                .turnId("turn-1")
                .requestId("request-1")
                .build();

        Response<ConversationTurnReplay> response =
                controller.turnReplay("session-1", "turn-1", "3.0");

        Assert.assertEquals("0000", response.getCode());
        Assert.assertSame(replay, response.getData());
        Assert.assertEquals(1, queryCount.get());
    }

    @Test
    public void reportsMissingTurnWithoutLeakingException() {
        replay = null;

        Response<ConversationTurnReplay> response =
                controller.turnReplay("session-1", "missing-turn", "3.0");

        Assert.assertEquals("0001", response.getCode());
        Assert.assertEquals("该轮执行轨迹不存在", response.getInfo());
    }

    @Test
    public void rejectsIncompatibleProtocolBeforeQueryingLedger() {
        Response<ConversationTurnReplay> response =
                controller.turnReplay("session-1", "turn-1", "2.0");

        Assert.assertEquals("0001", response.getCode());
        Assert.assertTrue(response.getInfo().contains("协议版本不兼容"));
        Assert.assertEquals(0, queryCount.get());
    }

    private void inject(String fieldName, Object value) throws Exception {
        Field field = AgentConversationProjectionController.class
                .getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(controller, value);
    }
}
