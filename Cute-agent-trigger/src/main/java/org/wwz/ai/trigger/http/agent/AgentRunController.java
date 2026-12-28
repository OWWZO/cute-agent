package org.wwz.ai.trigger.http.agent;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.application.agent.authorization.SessionOwnershipDeniedException;
import org.wwz.ai.application.agent.ingress.AgentIngressCommand;
import org.wwz.ai.application.agent.ingress.AgentIngressOrigin;
import org.wwz.ai.application.agent.ingress.AgentIngressProtocol;
import org.wwz.ai.application.agent.ingress.AgentIngressResult;
import org.wwz.ai.application.agent.ingress.AgentIngressSource;
import org.wwz.ai.application.agent.ingress.AgentIngressType;
import org.wwz.ai.application.agent.ingress.IAgentIngressApplicationService;
import org.wwz.ai.application.agent.run.AgentRunStopApplicationService;
import org.wwz.ai.trigger.http.agent.mapper.AgentIngressHttpMapper;
import org.wwz.ai.trigger.http.agent.vo.AgentCommandAckRespVO;
import org.wwz.ai.trigger.http.agent.vo.AgentRunInjectReqVO;
import org.wwz.ai.trigger.http.agent.vo.AgentRunStopReqVO;
import org.wwz.ai.types.agent.user.UserRequestContext;
import org.wwz.ai.types.enums.ResponseCode;

import jakarta.annotation.Resource;
import java.util.Map;

/**
 * Agent 运行控制入口：stop / inject。观察流见 GET /api/agent/session/{sessionId}/stream。
 */
@Slf4j
@RestController
@RequestMapping("/api/agent/run")
public class AgentRunController {

    @Resource
    private AgentRunStopApplicationService agentRunStopApplicationService;

    @Resource
    private ConversationSessionAuthorizationService conversationSessionAuthorizationService;

    @Resource
    private IAgentIngressApplicationService agentIngressApplicationService;

    @Resource
    private AgentIngressHttpMapper agentIngressHttpMapper;

    @PostMapping("/stop")
    public Response<Map<String, Object>> stop(@RequestBody AgentRunStopReqVO req) {
        try {
            if (req == null || StringUtils.isBlank(req.getRequestId())) {
                return Response.<Map<String, Object>>builder()
                        .code(ResponseCode.ILLEGAL_PARAMETER.getCode())
                        .info("requestId 不能为空")
                        .build();
            }
            if (StringUtils.isBlank(req.getSessionId())) {
                return Response.<Map<String, Object>>builder()
                        .code(ResponseCode.ILLEGAL_PARAMETER.getCode())
                        .info("sessionId 不能为空")
                        .build();
            }
            // 放开 owner 续写后，必须阻止「拿到 requestId 就能停别人会话」。
            conversationSessionAuthorizationService.ensureExistingSessionAccessible(
                    UserRequestContext.requireUserId(),
                    req.getSessionId()
            );
            Map<String, Object> data = agentRunStopApplicationService.stop(
                    req.getSessionId(), req.getRequestId(),
                    req.getExpectedForegroundRequestId());
            return Response.<Map<String, Object>>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(data)
                    .build();
        } catch (SessionOwnershipDeniedException e) {
            return Response.<Map<String, Object>>builder()
                    .code(ResponseCode.FORBIDDEN.getCode())
                    .info(e.getMessage())
                    .build();
        } catch (Exception e) {
            return Response.<Map<String, Object>>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(e.getMessage())
                    .build();
        }
    }

    /**
     * 单独停止一个子 Agent（不连带父 run）。归属在服务层按树根校验，
     * 这里先校验调用方对父会话的访问权，与 /stop 同口径。
     */
    @PostMapping("/stop-child")
    public Response<Map<String, Object>> stopChild(@RequestBody AgentRunStopReqVO req) {
        try {
            if (req == null || StringUtils.isBlank(req.getSessionId())) {
                return Response.<Map<String, Object>>builder()
                        .code(ResponseCode.ILLEGAL_PARAMETER.getCode())
                        .info("sessionId 不能为空")
                        .build();
            }
            if (StringUtils.isBlank(req.getChildSessionId())
                    && StringUtils.isBlank(req.getChildRequestId())
                    && StringUtils.isBlank(req.getAgentId())) {
                return Response.<Map<String, Object>>builder()
                        .code(ResponseCode.ILLEGAL_PARAMETER.getCode())
                        .info("子 Agent 标识不能为空")
                        .build();
            }
            conversationSessionAuthorizationService.ensureExistingSessionAccessible(
                    UserRequestContext.requireUserId(),
                    req.getSessionId()
            );
            Map<String, Object> data = agentRunStopApplicationService.stopChild(
                    req.getSessionId(),
                    req.getChildSessionId(),
                    req.getChildRequestId(),
                    req.getAgentId(),
                    req.getExpectedChildRequestId());
            return Response.<Map<String, Object>>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(data)
                    .build();
        } catch (SessionOwnershipDeniedException e) {
            return Response.<Map<String, Object>>builder()
                    .code(ResponseCode.FORBIDDEN.getCode())
                    .info(e.getMessage())
                    .build();
        } catch (Exception e) {
            return Response.<Map<String, Object>>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(e.getMessage())
                    .build();
        }
    }

    @PostMapping("/inject")
    public Response<AgentCommandAckRespVO> inject(
            @RequestBody AgentRunInjectReqVO req,
            @RequestHeader(value = AgentIngressProtocol.HEADER, required = false) String ingressVersion) {
        try {
            if (req == null || StringUtils.isBlank(req.getRequestId())) {
                return Response.<AgentCommandAckRespVO>builder()
                        .code(ResponseCode.ILLEGAL_PARAMETER.getCode())
                        .info("requestId 不能为空")
                        .build();
            }
            if (StringUtils.isBlank(req.getText())) {
                return Response.<AgentCommandAckRespVO>builder()
                        .code(ResponseCode.ILLEGAL_PARAMETER.getCode())
                        .info("text 不能为空")
                        .build();
            }
            if (StringUtils.isBlank(req.getSessionId())) {
                return Response.<AgentCommandAckRespVO>builder()
                        .code(ResponseCode.ILLEGAL_PARAMETER.getCode())
                        .info("sessionId 不能为空")
                        .build();
            }
            Integer protocolVersion = agentIngressHttpMapper.protocolVersion(ingressVersion);
            AgentIngressResult result = agentIngressApplicationService.submit(AgentIngressCommand.builder()
                    .source(AgentIngressSource.WEB)
                    .type(AgentIngressType.USER_GUIDANCE)
                    .commandOrigin(AgentIngressOrigin.RUN_INJECT)
                    .protocolVersion(protocolVersion)
                    .userId(UserRequestContext.requireUserId())
                    .sessionId(req.getSessionId())
                    .requestId(req.getRequestId())
                    .clientMessageId(req.getClientMessageId())
                    .idempotencyKey(req.getClientMessageId())
                    .query(req.getText())
                    .build());
            AgentCommandAckRespVO data = agentIngressHttpMapper.injectData(result);
            boolean accepted = Boolean.TRUE.equals(data.getAccepted());
            boolean newRun = "new_run".equals(data.getMode());
            return Response.<AgentCommandAckRespVO>builder()
                    .code(accepted || newRun ? ResponseCode.SUCCESS.getCode() : ResponseCode.UN_ERROR.getCode())
                    .info(accepted || newRun ? ResponseCode.SUCCESS.getInfo() : String.valueOf(data.getMessage()))
                    .data(data)
                    .build();
        } catch (SessionOwnershipDeniedException e) {
            return Response.<AgentCommandAckRespVO>builder()
                    .code(ResponseCode.FORBIDDEN.getCode())
                    .info(e.getMessage())
                    .build();
        } catch (Exception e) {
            return Response.<AgentCommandAckRespVO>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(e.getMessage())
                    .build();
        }
    }

    static long resolveLastEventSeq(Long lastEventSeq, String lastEventIdHeader) {
        if (StringUtils.isNotBlank(lastEventIdHeader)) {
            try {
                return Long.parseLong(lastEventIdHeader.trim());
            } catch (NumberFormatException ignored) {
                // 回退 query
            }
        }
        return lastEventSeq == null ? 0L : lastEventSeq;
    }
}
