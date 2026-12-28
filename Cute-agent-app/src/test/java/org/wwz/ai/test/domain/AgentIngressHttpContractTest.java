package org.wwz.ai.test.domain;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.agent.ingress.AgentIngressCommand;
import org.wwz.ai.application.agent.ingress.AgentIngressMode;
import org.wwz.ai.application.agent.ingress.AgentIngressResult;
import org.wwz.ai.application.agent.ingress.AgentIngressStatus;
import org.wwz.ai.application.agent.ingress.IAgentIngressApplicationService;
import org.wwz.ai.trigger.http.AiAgentController;
import org.wwz.ai.trigger.http.agent.AgentSessionQueryController;
import org.wwz.ai.trigger.http.agent.mapper.AgentIngressHttpMapper;
import org.wwz.ai.trigger.http.agent.mapper.GptQueryRequestMapper;
import org.wwz.ai.trigger.http.agent.vo.AgentCommandAckRespVO;
import org.wwz.ai.trigger.http.agent.vo.AgentSessionQueryReqVO;
import org.wwz.ai.trigger.http.agent.vo.GptQueryRequestVO;
import org.wwz.ai.types.agent.exception.AgentConcurrentRunException;
import org.wwz.ai.types.enums.ResponseCode;


public class AgentIngressHttpContractTest {

    private IAgentIngressApplicationService ingressService;
    private AiAgentController mainController;
    private AgentSessionQueryController sessionController;

    @Before
    public void setUp() {
        ingressService = Mockito.mock(IAgentIngressApplicationService.class);
        mainController = new AiAgentController();
        ReflectionTestUtils.setField(mainController, "agentIngressApplicationService", ingressService);
        ReflectionTestUtils.setField(mainController, "gptQueryRequestMapper", new GptQueryRequestMapper());
        ReflectionTestUtils.setField(mainController, "agentIngressHttpMapper", new AgentIngressHttpMapper());

        sessionController = new AgentSessionQueryController();
        ReflectionTestUtils.setField(sessionController, "agentIngressApplicationService", ingressService);
        ReflectionTestUtils.setField(sessionController, "agentIngressHttpMapper", new AgentIngressHttpMapper());
    }

    @Test
    public void legacyMainChatKeepsOriginalFieldsWithoutMode() {
        Mockito.when(ingressService.submit(Mockito.any(AgentIngressCommand.class)))
                .thenReturn(newRunResult());

        ResponseEntity<Response<AgentCommandAckRespVO>> response =
                mainController.queryAgentStreamIncr(request(), null);

        Assert.assertEquals(HttpStatus.OK, response.getStatusCode());
        Assert.assertEquals(Boolean.TRUE, response.getBody().getData().getAccepted());
        Assert.assertNull("旧协议不下发 mode", response.getBody().getData().getMode());
    }

    @Test
    public void newMainChatReceivesGuidanceMode() {
        Mockito.when(ingressService.submit(Mockito.any(AgentIngressCommand.class)))
                .thenReturn(AgentIngressResult.builder()
                        .status(AgentIngressStatus.QUEUED)
                        .mode(AgentIngressMode.QUEUED)
                        .sessionId("sess-1")
                        .requestId("req-1")
                        .activeRequestId("active-1")
                        .accepted(true)
                        .queued(true)
                        .build());

        ResponseEntity<Response<AgentCommandAckRespVO>> response =
                mainController.queryAgentStreamIncr(request(), "1");

        Assert.assertEquals(HttpStatus.OK, response.getStatusCode());
        Assert.assertEquals("queued", response.getBody().getData().getMode());
        Assert.assertEquals("active-1", response.getBody().getData().getActiveRequestId());
    }

    @Test
    public void newMainChatInjectFailureReturns503() {
        Mockito.when(ingressService.submit(Mockito.any(AgentIngressCommand.class)))
                .thenReturn(injectFailure("active-1"));

        ResponseEntity<Response<AgentCommandAckRespVO>> response =
                mainController.queryAgentStreamIncr(request(), "1");

        Assert.assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode());
        Assert.assertEquals(ResponseCode.UN_ERROR.getCode(), response.getBody().getCode());
        Assert.assertEquals("队列不可用", response.getBody().getInfo());
        Assert.assertEquals(injectFailedData("active-1"), response.getBody().getData());
    }

    @Test
    public void legacyMainChatInjectFailureUsesSameFourFieldContract() {
        Mockito.when(ingressService.submit(Mockito.any(AgentIngressCommand.class)))
                .thenReturn(injectFailure(null));

        ResponseEntity<Response<AgentCommandAckRespVO>> response =
                mainController.queryAgentStreamIncr(request(), null);

        Assert.assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode());
        Assert.assertEquals(ResponseCode.UN_ERROR.getCode(), response.getBody().getCode());
        Assert.assertEquals(injectFailedData(null), response.getBody().getData());
        Assert.assertNull("activeRequestId 为 null 时省略下发",
                response.getBody().getData().getActiveRequestId());
    }

    @Test
    public void sessionQueryInjectFailureReturnsProtocolV1Contract() {
        Mockito.when(ingressService.submit(Mockito.any(AgentIngressCommand.class)))
                .thenReturn(injectFailure("active-1"));
        AgentSessionQueryReqVO body = AgentSessionQueryReqVO.builder()
                .query("继续")
                .requestId("req-1")
                .commandId("cmd-1")
                .build();

        ResponseEntity<Response<AgentCommandAckRespVO>> response =
                sessionController.query("sess-1", body, "1");

        Assert.assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode());
        Assert.assertEquals("队列不可用", response.getBody().getInfo());
        Assert.assertEquals(injectFailedData("active-1"), response.getBody().getData());
    }

    @Test
    public void legacySessionQueryInjectFailureUsesSameFourFieldContract() {
        Mockito.when(ingressService.submit(Mockito.any(AgentIngressCommand.class)))
                .thenReturn(injectFailure("active-1"));
        AgentSessionQueryReqVO body = AgentSessionQueryReqVO.builder()
                .query("继续")
                .requestId("req-1")
                .commandId("cmd-1")
                .build();

        ResponseEntity<Response<AgentCommandAckRespVO>> response =
                sessionController.query("sess-1", body, null);

        Assert.assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode());
        Assert.assertEquals(injectFailedData("active-1"), response.getBody().getData());
    }

    @Test
    public void sessionQueryUsesClientRequestIdAndReturnsMode() {
        Mockito.when(ingressService.submit(Mockito.any(AgentIngressCommand.class)))
                .thenReturn(AgentIngressResult.builder()
                        .status(AgentIngressStatus.NEW_RUN_ACCEPTED)
                        .mode(AgentIngressMode.NEW_RUN)
                        .sessionId("sub-1")
                        .requestId("req-1")
                        .accepted(true)
                        .build());
        AgentSessionQueryReqVO body = AgentSessionQueryReqVO.builder()
                .query("继续")
                .requestId("req-1")
                .build();

        ResponseEntity<Response<AgentCommandAckRespVO>> response =
                sessionController.query("sub-1", body, "1");

        Assert.assertEquals(HttpStatus.OK, response.getStatusCode());
        Assert.assertEquals("req-1", response.getBody().getData().getRequestId());
        Assert.assertEquals("new_run", response.getBody().getData().getMode());
    }

    @Test
    public void sessionQueryConflictIncludesActiveSessionId() {
        Mockito.when(ingressService.submit(Mockito.any(AgentIngressCommand.class)))
                .thenThrow(new AgentConcurrentRunException("busy", "active-1", "sub-1"));
        AgentSessionQueryReqVO body = AgentSessionQueryReqVO.builder()
                .query("继续")
                .requestId("req-1")
                .build();

        ResponseEntity<Response<AgentCommandAckRespVO>> response =
                sessionController.query("sub-1", body, "1");

        Assert.assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
        Assert.assertEquals("active-1", response.getBody().getData().getActiveRequestId());
        Assert.assertEquals("sub-1", response.getBody().getData().getActiveSessionId());
        Assert.assertEquals(Boolean.FALSE, response.getBody().getData().getAccepted());
        Assert.assertEquals("rejected", response.getBody().getData().getStatus());
        Assert.assertEquals("concurrent_run", response.getBody().getData().getReasonCode());
    }


    @Test
    public void duplicateCommandMapsToDuplicateAckStatus() {
        Mockito.when(ingressService.submit(Mockito.any(AgentIngressCommand.class)))
                .thenReturn(AgentIngressResult.builder()
                        .status(AgentIngressStatus.DUPLICATE)
                        .mode(AgentIngressMode.NEW_RUN)
                        .sessionId("sess-1")
                        .requestId("req-1")
                        .accepted(true)
                        .duplicate(true)
                        .build());

        ResponseEntity<Response<AgentCommandAckRespVO>> response =
                mainController.queryAgentStreamIncr(request(), "1");

        Assert.assertEquals(HttpStatus.OK, response.getStatusCode());
        Assert.assertEquals("new_run", response.getBody().getData().getMode());
        Assert.assertEquals("duplicate", response.getBody().getData().getStatus());
        Assert.assertEquals("duplicate_command", response.getBody().getData().getReasonCode());
    }

    @Test
    public void acceptedModesMapToAcceptedAckStatus() {
        Mockito.when(ingressService.submit(Mockito.any(AgentIngressCommand.class)))
                .thenReturn(AgentIngressResult.builder()
                        .status(AgentIngressStatus.QUEUED)
                        .mode(AgentIngressMode.QUEUED)
                        .sessionId("sess-1")
                        .requestId("req-1")
                        .accepted(true)
                        .queued(true)
                        .build());

        ResponseEntity<Response<AgentCommandAckRespVO>> response =
                mainController.queryAgentStreamIncr(request(), "1");

        Assert.assertEquals("queued", response.getBody().getData().getMode());
        Assert.assertEquals("accepted", response.getBody().getData().getStatus());
        Assert.assertNull(response.getBody().getData().getReasonCode());
    }

    @Test
    public void ackDtoOmitsNullFieldsOnWire() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        JsonNode legacy = mapper.valueToTree(AgentCommandAckRespVO.builder()
                .accepted(true)
                .sessionId("sess-1")
                .requestId("req-1")
                .build());
        Assert.assertTrue(legacy.get("accepted").asBoolean());
        Assert.assertFalse("旧协议 ACK 不带 mode 键", legacy.has("mode"));
        Assert.assertFalse(legacy.has("activeRequestId"));
        Assert.assertFalse("旧协议 ACK 不下发统一 status", legacy.has("status"));

        JsonNode failed = mapper.valueToTree(injectFailedData(null));
        Assert.assertEquals("inject_failed", failed.get("mode").asText());
        Assert.assertTrue(failed.get("retryable").asBoolean());
        Assert.assertFalse("activeRequestId 为 null 时省略", failed.has("activeRequestId"));
    }

    private static GptQueryRequestVO request() {
        return GptQueryRequestVO.builder()
                .sessionId("sess-1")
                .requestId("req-1")
                .query("hello")
                .build();
    }

    private static AgentIngressResult newRunResult() {
        return AgentIngressResult.builder()
                .status(AgentIngressStatus.NEW_RUN_ACCEPTED)
                .mode(AgentIngressMode.NEW_RUN)
                .sessionId("sess-1")
                .requestId("req-1")
                .accepted(true)
                .build();
    }

    private static AgentCommandAckRespVO injectFailedData(String activeRequestId) {
        return AgentCommandAckRespVO.builder()
                .accepted(false)
                .mode("inject_failed")
                .status("failed")
                .reasonCode("inject_failed")
                .activeRequestId(activeRequestId)
                .retryable(true)
                .build();
    }

    private static AgentIngressResult injectFailure(String activeRequestId) {
        return AgentIngressResult.builder()
                .status(AgentIngressStatus.INJECT_FAILED)
                .mode(AgentIngressMode.INJECT_FAILED)
                .sessionId("sess-1")
                .requestId("req-1")
                .commandId("cmd-1")
                .activeRequestId(activeRequestId)
                .accepted(false)
                .retryable(true)
                .message("队列不可用")
                .build();
    }
}
