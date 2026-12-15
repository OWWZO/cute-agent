package org.wwz.ai.test.domain;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.application.agent.authorization.SessionOwnershipDeniedException;
import org.wwz.ai.application.agent.conversation.ConversationRewindApplicationService;
import org.wwz.ai.trigger.http.agent.AgentSessionInboxController;
import org.wwz.ai.types.agent.user.UserRequestContext;
import org.wwz.ai.types.enums.ResponseCode;

import java.util.Map;

/**
 * 会话 Inbox / 撤销接口的错误码与空字段处理。
 */
public class AgentSessionInboxControllerTest {

    @Before
    public void bindUser() {
        UserRequestContext.bind("user-test");
    }

    @After
    public void clearUser() {
        UserRequestContext.clear();
    }

    @Test
    public void missingRequestIdIsPassedAsNullInsteadOfLiteralNull() {
        AgentSessionInboxController controller = new AgentSessionInboxController();
        ConversationSessionAuthorizationService authorization =
                Mockito.mock(ConversationSessionAuthorizationService.class);
        ConversationRewindApplicationService rewindService =
                Mockito.mock(ConversationRewindApplicationService.class);
        Mockito.when(rewindService.rewindLastTurn("s1", null))
                .thenThrow(new IllegalArgumentException("sessionId 和 requestId 不能为空"));
        ReflectionTestUtils.setField(controller, "conversationSessionAuthorizationService", authorization);
        ReflectionTestUtils.setField(controller, "conversationRewindApplicationService", rewindService);

        Response<Map<String, Object>> response = controller.rewind("s1", Map.of());

        Assert.assertEquals(ResponseCode.UN_ERROR.getCode(), response.getCode());
        Assert.assertEquals("sessionId 和 requestId 不能为空", response.getInfo());
        Mockito.verify(rewindService).rewindLastTurn("s1", null);
    }

    @Test
    public void nullRequestBodyIsAcceptedAsMissingRequestId() {
        AgentSessionInboxController controller = new AgentSessionInboxController();
        ConversationSessionAuthorizationService authorization =
                Mockito.mock(ConversationSessionAuthorizationService.class);
        ConversationRewindApplicationService rewindService =
                Mockito.mock(ConversationRewindApplicationService.class);
        Mockito.when(rewindService.rewindLastTurn("s1", null))
                .thenThrow(new IllegalArgumentException("sessionId 和 requestId 不能为空"));
        ReflectionTestUtils.setField(controller, "conversationSessionAuthorizationService", authorization);
        ReflectionTestUtils.setField(controller, "conversationRewindApplicationService", rewindService);

        Response<Map<String, Object>> response = controller.rewind("s1", null);

        Assert.assertEquals(ResponseCode.UN_ERROR.getCode(), response.getCode());
        Mockito.verify(rewindService).rewindLastTurn("s1", null);
    }

    @Test
    public void nonOwnerRewindReturnsForbidden() {
        AgentSessionInboxController controller = new AgentSessionInboxController();
        ConversationSessionAuthorizationService authorization =
                Mockito.mock(ConversationSessionAuthorizationService.class);
        Mockito.doThrow(new SessionOwnershipDeniedException("无权访问该会话"))
                .when(authorization)
                .ensureExistingSessionAccessible("user-test", "s1");
        ReflectionTestUtils.setField(controller, "conversationSessionAuthorizationService", authorization);

        Response<Map<String, Object>> response = controller.rewind("s1", Map.of("requestId", "req-1"));

        Assert.assertEquals(ResponseCode.FORBIDDEN.getCode(), response.getCode());
        Assert.assertEquals("无权访问该会话", response.getInfo());
    }
}
