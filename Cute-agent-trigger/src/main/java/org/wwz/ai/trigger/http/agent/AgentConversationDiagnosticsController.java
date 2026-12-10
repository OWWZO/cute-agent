package org.wwz.ai.trigger.http.agent;

import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.application.agent.authorization.SessionOwnershipDeniedException;
import org.wwz.ai.application.agent.conversation.SessionProjectionService;
import org.wwz.ai.application.auth.JwtTokenService;
import org.wwz.ai.trigger.http.auth.AuthenticationFilter;
import org.wwz.ai.types.agent.user.UserRequestContext;
import org.wwz.ai.types.enums.ResponseCode;

import java.util.Map;

/**
 * 会话投影诊断：连接状态、队列计数、live/cold 差异。
 * 只返回 id、状态、计数、哈希与耗时，不返回正文。
 */
@Slf4j
@RestController
@RequestMapping("/api/agent/diagnostics/sessions")
public class AgentConversationDiagnosticsController {

    @Resource
    private ConversationSessionAuthorizationService conversationSessionAuthorizationService;

    @Resource
    private SessionProjectionService sessionProjectionService;

    @Resource
    private Environment environment;

    @GetMapping("/{sessionId}")
    public Response<Map<String, Object>> diagnostics(
            @PathVariable("sessionId") String sessionId) {
        try {
            conversationSessionAuthorizationService.ensureExistingSessionAccessible(
                    UserRequestContext.requireUserId(), sessionId);
            return success(sessionProjectionService.diagnostics(sessionId));
        } catch (SessionOwnershipDeniedException e) {
            return forbidden(e.getMessage());
        } catch (Exception e) {
            return error(e.getMessage());
        }
    }

    @GetMapping("/{sessionId}/diff")
    public Response<Map<String, Object>> diff(
            @PathVariable("sessionId") String sessionId,
            @RequestParam(name = "tailRuns", required = false) Integer tailRuns,
            HttpServletRequest request) {
        if (!isDiagnosticsAllowed(request)) {
            return forbidden("仅管理员或开发环境可查看 live/cold 差异");
        }
        try {
            conversationSessionAuthorizationService.ensureExistingSessionAccessible(
                    UserRequestContext.requireUserId(), sessionId);
            return success(sessionProjectionService.diff(sessionId, tailRuns));
        } catch (SessionOwnershipDeniedException e) {
            return forbidden(e.getMessage());
        } catch (Exception e) {
            return error(e.getMessage());
        }
    }

    private boolean isDiagnosticsAllowed(HttpServletRequest request) {
        if (environment.matchesProfiles("dev", "local", "test")) {
            return true;
        }
        Object principal = request.getAttribute(AuthenticationFilter.AUTHENTICATION_ATTRIBUTE);
        return principal instanceof JwtTokenService.AuthenticatedAccount account
                && "ADMIN".equalsIgnoreCase(account.role());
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
