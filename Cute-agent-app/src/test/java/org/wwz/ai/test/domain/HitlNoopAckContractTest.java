package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.agent.askuser.AskUserQuestionApplicationService;
import org.wwz.ai.trigger.http.agent.AgentAskUserController;
import org.wwz.ai.trigger.http.agent.vo.AskUserAnswerReqVO;
import org.wwz.ai.types.enums.ResponseCode;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * HITL 晚到答复的 HTTP 层契约：noop 不是错误，控制器回成功码 +
 * ackStatus=noop / reasonCode=already_resolved，前端据此收起 dock。
 */
public class HitlNoopAckContractTest {

    @Test
    public void lateAnswerReturnsSuccessWithNoopAck() {
        AskUserQuestionApplicationService service =
                Mockito.mock(AskUserQuestionApplicationService.class);
        Map<String, Object> noop = new LinkedHashMap<>();
        noop.put("questionId", "q-1");
        noop.put("accepted", true);
        noop.put("idempotent", true);
        noop.put("ackStatus", "noop");
        noop.put("reasonCode", "already_resolved");
        Mockito.when(service.answer(Mockito.eq("q-1"), Mockito.anyMap())).thenReturn(noop);

        AgentAskUserController controller = new AgentAskUserController();
        ReflectionTestUtils.setField(controller, "askUserQuestionApplicationService", service);

        AskUserAnswerReqVO req = new AskUserAnswerReqVO();
        req.setQuestionId("q-1");
        req.setAnswers(Map.of("a", "1"));
        Response<Map<String, Object>> response = controller.answer(req);

        Assert.assertEquals(ResponseCode.SUCCESS.getCode(), response.getCode());
        Assert.assertEquals("noop", response.getData().get("ackStatus"));
        Assert.assertEquals("already_resolved", response.getData().get("reasonCode"));
    }
}
