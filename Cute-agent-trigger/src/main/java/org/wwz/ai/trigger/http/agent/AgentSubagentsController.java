package org.wwz.ai.trigger.http.agent;

import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.application.agent.authorization.SessionOwnershipDeniedException;
import org.wwz.ai.application.agent.subagent.SubagentQueryApplicationService;
import org.wwz.ai.types.agent.user.UserRequestContext;
import org.wwz.ai.types.enums.ResponseCode;

import java.util.Map;

/**
 * spec 034 第 3 批：子 Agent spawn 轮次/进度查询与指导排队。
 * 唤醒沿用上一轮审批；并发指导排队合并为一轮，不重复弹审批卡。
 */
@Slf4j
@RestController
@RequestMapping("/api/agent/sessions")
public class AgentSubagentsController {

    @Resource
    private ConversationSessionAuthorizationService conversationSessionAuthorizationService;

    @Resource
    private SubagentQueryApplicationService subagentQueryApplicationService;

    @GetMapping("/{sessionId}/subagents")
    public Response<Map<String, Object>> subagents(@PathVariable("sessionId") String sessionId) {
        try {
            String owner = UserRequestContext.requireUserId();
            conversationSessionAuthorizationService.ensureExistingSessionAccessible(owner, sessionId);
            return success(subagentQueryApplicationService.listSubagents(owner, sessionId));
        } catch (SessionOwnershipDeniedException e) {
            return forbidden(e.getMessage());
        } catch (Exception e) {
            log.warn("subagents query failed sessionId={}", sessionId, e);
            return error(e.getMessage());
        }
    }

    @GetMapping("/{sessionId}/subagents/{agentId}/reports")
    public Response<Map<String, Object>> reports(@PathVariable("sessionId") String sessionId,
                                                 @PathVariable("agentId") String agentId) {
        try {
            String owner = UserRequestContext.requireUserId();
            conversationSessionAuthorizationService.ensureExistingSessionAccessible(owner, sessionId);
            return success(subagentQueryApplicationService.listReports(owner, agentId));
        } catch (SessionOwnershipDeniedException e) {
            return forbidden(e.getMessage());
        } catch (Exception e) {
            log.warn("subagents reports failed sessionId={} agentId={}", sessionId, agentId, e);
            return error(e.getMessage());
        }
    }

    @PostMapping("/{sessionId}/subagents/guidance")
    public Response<Map<String, Object>> guidance(@PathVariable("sessionId") String sessionId,
                                                  @RequestBody(required = false) Map<String, Object> body) {
        try {
            String owner = UserRequestContext.requireUserId();
            conversationSessionAuthorizationService.ensureExistingSessionAccessible(owner, sessionId);
            String agentId = body == null || body.get("agentId") == null ? null : String.valueOf(body.get("agentId"));
            String text = body == null || body.get("guidance") == null ? null : String.valueOf(body.get("guidance"));
            if (text == null || text.isBlank()) {
                return error("guidance 不能为空");
            }
            return success(subagentQueryApplicationService.queueGuidance(owner, sessionId, agentId, text));
        } catch (SessionOwnershipDeniedException e) {
            return forbidden(e.getMessage());
        } catch (Exception e) {
            log.warn("subagents guidance failed sessionId={}", sessionId, e);
            return error(e.getMessage());
        }
    }

    private static Response<Map<String, Object>> success(Map<String, Object> data) {
        return Response.<Map<String, Object>>builder()
                .code(ResponseCode.SUCCESS.getCode())
                .info(ResponseCode.SUCCESS.getInfo())
                .data(data)
                .build();
    }

    private static Response<Map<String, Object>> forbidden(String message) {
        return Response.<Map<String, Object>>builder()
                .code(ResponseCode.FORBIDDEN.getCode())
                .info(message)
                .build();
    }

    private static Response<Map<String, Object>> error(String message) {
        return Response.<Map<String, Object>>builder()
                .code(ResponseCode.UN_ERROR.getCode())
                .info(message)
                .build();
    }
}
